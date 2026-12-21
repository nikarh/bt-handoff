//! bt-handoff: move Bluetooth devices between your own hosts with one command.

mod agent;
mod bluez;
mod config;
mod ipc;
mod net;
mod pairing;
mod protocol;

use std::io::Write as _;
use std::process::ExitCode;
use std::time::Duration;

use tokio::sync::mpsc;

const USAGE: &str = "\
bt-handoff: move Bluetooth devices between your own hosts

Usage:
  bt-handoff daemon              run the agent (a systemd user service)
  bt-handoff init [--key KEY]    write the configuration: a new household key, or join one
  bt-handoff key                 print the household key, to give to another host
  bt-handoff pair                show the household key as a QR code, for a phone to scan
  bt-handoff join                show a join code; a phone of the household scans it and hands the key over
  bt-handoff list                where each paired audio and input device is
  bt-handoff take DEVICE         move a device here (address, name, or part of the name)
  bt-handoff menu                pick a device to move here (rofi)
";

fn out(text: &str) {
    let _ = writeln!(std::io::stdout(), "{text}");
}

fn err(text: &str) {
    let _ = writeln!(std::io::stderr(), "{text}");
}

fn main() -> ExitCode {
    let mut args = pico_args::Arguments::from_env();
    if args.contains(["-h", "--help"]) {
        out(USAGE);
        return ExitCode::SUCCESS;
    }
    let cmd = args.subcommand().ok().flatten().unwrap_or_default();
    let rt = match tokio::runtime::Builder::new_current_thread().enable_all().build() {
        Ok(rt) => rt,
        Err(e) => {
            err(&format!("tokio: {e}"));
            return ExitCode::FAILURE;
        }
    };
    let result = match cmd.as_str() {
        "daemon" => rt.block_on(daemon()),
        "init" => init(args.opt_value_from_str::<_, String>("--key").ok().flatten().as_deref()),
        "key" => key(),
        "pair" => pair(),
        "join" => rt.block_on(join()),
        "list" => rt.block_on(list()),
        "take" => match args.free_from_str::<String>() {
            Ok(device) => rt.block_on(take(&device)),
            Err(_) => Err(USAGE.to_owned()),
        },
        "menu" => rt.block_on(menu()),
        _ => Err(USAGE.to_owned()),
    };
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            err(&e);
            ExitCode::FAILURE
        }
    }
}

fn init(key: Option<&str>) -> Result<(), String> {
    let path = config::config_path();
    if path.exists() {
        return Err(format!("{} exists already", path.display()));
    }
    config::Config::init(&path, key).map_err(|e| e.to_string())?;
    out(&format!("wrote {}", path.display()));
    Ok(())
}

fn key() -> Result<(), String> {
    out(&read_key()?);
    Ok(())
}

fn read_key() -> Result<String, String> {
    let path = config::config_path();
    let text = std::fs::read_to_string(&path).map_err(|e| format!("{}: {e}", path.display()))?;
    let value: toml::Table = toml::from_str(&text).map_err(|e| e.to_string())?;
    let key = match (value.get("key"), value.get("key_file")) {
        (Some(toml::Value::String(k)), _) => k.clone(),
        (_, Some(toml::Value::String(f))) => std::fs::read_to_string(f).map_err(|e| format!("{f}: {e}"))?,
        _ => return Err(format!("{}: no key", path.display())),
    };
    Ok(key.trim().to_owned())
}

fn pair() -> Result<(), String> {
    let key = read_key()?;
    out(&pairing::render_qr(&pairing::key_qr_text(&key))?);
    out("Scan it in BT handoff on the phone (Settings → Scan QR). It holds the household key: don't share it.");
    Ok(())
}

async fn join() -> Result<(), String> {
    let path = config::config_path();
    if path.exists() {
        return Err(format!(
            "{} exists: this host already has a household key (`bt-handoff pair` shows it)",
            path.display()
        ));
    }
    let mut secret = [0u8; 32];
    getrandom::fill(&mut secret).map_err(|e| format!("random: {e}"))?;
    out(&pairing::render_qr(&pairing::join_qr_text(&secret))?);
    out("Scan it in BT handoff on a phone of the household (Settings → Scan QR), near this computer. Waiting…");
    let key = pairing::receive_key(secret, Duration::from_secs(600)).await?;
    config::Config::init(&path, Some(&protocol::to_text(&key))).map_err(|e| e.to_string())?;
    out(&format!("Joined: wrote {}", path.display()));
    let enabled = std::process::Command::new("systemctl")
        .args(["--user", "--quiet", "is-enabled", "bt-handoff.service"])
        .status()
        .is_ok_and(|s| s.success());
    if enabled {
        let _ = std::process::Command::new("systemctl").args(["--user", "restart", "bt-handoff.service"]).status();
        out("Restarted the bt-handoff service.");
    }
    Ok(())
}

fn describe(d: &ipc::Listed) -> String {
    match (&d.here, &d.holder) {
        (true, _) => "here".to_owned(),
        (false, Some(h)) => format!("on {h}"),
        (false, None) => "not connected".to_owned(),
    }
}

async fn devices(ask: bool) -> Result<Vec<ipc::Listed>, String> {
    let reply = ipc::request(&config::socket_path(), &ipc::Request::List { ask }).await?;
    reply.devices.ok_or_else(|| reply.error.unwrap_or_default())
}

async fn list() -> Result<(), String> {
    for d in devices(true).await? {
        out(&format!("{:<17}  {:<32}  {}", d.mac, d.name, describe(&d)));
    }
    Ok(())
}

async fn take(device: &str) -> Result<(), String> {
    let reply = ipc::request(&config::socket_path(), &ipc::Request::Take { device: device.to_owned() }).await?;
    if reply.ok {
        out(&reply.message.unwrap_or_default());
        Ok(())
    } else {
        Err(reply.error.unwrap_or_default())
    }
}

async fn menu() -> Result<(), String> {
    let devices = devices(true).await?;
    let lines: Vec<String> = devices.iter().map(|d| format!("{}  —  {}", d.name, describe(d))).collect();
    let mut child = std::process::Command::new("rofi")
        .args(["-dmenu", "-i", "-p", "Move here", "-format", "i", "-no-custom"])
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .spawn()
        .map_err(|e| format!("rofi: {e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        let _ = stdin.write_all(lines.join("\n").as_bytes());
    }
    let output = child.wait_with_output().map_err(|e| format!("rofi: {e}"))?;
    let Ok(index) = String::from_utf8_lossy(&output.stdout).trim().parse::<usize>() else {
        return Ok(());
    };
    let Some(d) = devices.get(index) else { return Ok(()) };
    let result = take(&d.mac).await;
    let (summary, body) = match &result {
        Ok(()) => (d.name.clone(), "Here now".to_owned()),
        Err(e) => (d.name.clone(), e.clone()),
    };
    let _ =
        std::process::Command::new("notify-send").args(["-a", "bt-handoff", "-i", &d.icon, &summary, &body]).status();
    result
}

/// The relay's TLS uses ring: aws-lc-rs needs cmake and builds slowly. Post-quantum key exchange doesn't matter for
/// frames that are already authenticated and short-lived.
#[expect(deprecated, reason = "ring's provider has no post-quantum key exchange; not needed here")]
fn install_tls_provider() {
    let _ = rustls::crypto::ring::default_provider().install_default();
}

async fn daemon() -> Result<(), String> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("info")),
        )
        .with_writer(std::io::stderr)
        .with_ansi(std::io::IsTerminal::is_terminal(&std::io::stderr()))
        .without_time()
        .init();
    install_tls_provider();
    let cfg = config::Config::load(&config::config_path()).map_err(|e| e.to_string())?;
    let state_path = config::state_path();
    let mut state = config::State::load(&state_path).map_err(|e| e.to_string())?;
    let me = state.sender();
    state.save(&state_path).map_err(|e| e.to_string())?;
    tracing::info!("{} (sender {}), relay {}", cfg.name, config::hex(&me), cfg.relay.as_deref().unwrap_or("off"));

    let bluez = bluez::Bluez::new().await.map_err(|e| format!("D-Bus: {e}"))?;
    let adapter = bluez.adapter().await.map_err(|e| format!("BlueZ: {e}"))?.ok_or("no Bluetooth adapter")?;
    let (frames_tx, mut frames) = mpsc::channel::<Vec<u8>>(256);
    let lan = match net::Lan::bind().await {
        Ok(lan) => {
            tokio::spawn(lan.clone().receive(frames_tx.clone()));
            Some(lan)
        }
        Err(e) => {
            tracing::warn!("local network: {e}");
            None
        }
    };
    let relay = cfg.relay.clone().map(|r| net::Relay::start(&r, &cfg.keys.topic(), frames_tx.clone()));
    let (events_tx, mut events) = mpsc::channel(256);
    let watcher = bluez.clone();
    tokio::spawn(async move {
        if let Err(e) = watcher.watch(events_tx).await {
            tracing::error!("following BlueZ: {e}");
        }
    });

    let agent = agent::Agent::new(cfg, state, state_path, bluez, adapter, lan, relay);
    let listener = ipc::listen(&config::socket_path()).map_err(|e| format!("socket: {e}"))?;
    tokio::spawn(ipc::serve(listener, agent.clone()));
    agent.startup().await;

    let mut tick = tokio::time::interval(Duration::from_secs(5));
    let mut term = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        .map_err(|e| format!("signals: {e}"))?;
    loop {
        tokio::select! {
            Some(frame) = frames.recv() => agent.on_frame(&frame).await,
            Some(event) = events.recv() => match event {
                bluez::Event::Advert(frame) => agent.on_frame(&frame).await,
                bluez::Event::Connected { path, connected } => agent.on_connected(&path, connected).await,
            },
            _ = tick.tick() => agent.tick().await,
            _ = tokio::signal::ctrl_c() => break,
            _ = term.recv() => break,
        }
    }
    agent.shutdown().await;
    let _ = std::fs::remove_file(config::socket_path());
    Ok(())
}
