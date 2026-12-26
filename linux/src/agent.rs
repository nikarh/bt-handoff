//! What a host does with frames and with its own devices: see "Behaviour" in `docs/protocol.md`.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use serde::Serialize;
use tokio::sync::{broadcast, watch};

use crate::bluez::{Bluez, Device};
use crate::config::{BleScan, Config, State, hex};
use crate::net::{Lan, Relay};
use crate::protocol::{self, DeviceId, Frame, Kind, NO_DEVICE, SenderId};

/// How long a device given away stays refused here, unless another host says it has it sooner.
const REFUSE: Duration = Duration::from_secs(60);
/// How long to wait for a known holder to let go before connecting anyway.
const RELEASE_WAIT: Duration = Duration::from_secs(3);
/// The same when no host is known to hold it: one that wasn't heard from may still answer.
const RELEASE_WAIT_UNKNOWN: Duration = Duration::from_secs(1);
/// Connecting is tried again while the holder may still be letting go.
const CONNECT_TRIES: u32 = 4;
const CONNECT_TRIES_UNKNOWN: u32 = 2;
const CONNECT_GAP: Duration = Duration::from_secs(2);
const ADVERT_SECS: u64 = 3;
/// How long a host's word that it holds a device is believed without being repeated.
const HELD_FRESH: Duration = Duration::from_hours(6);
const HELLO_EVERY: Duration = Duration::from_secs(60);
const WHERE_WAIT: Duration = Duration::from_millis(1500);
/// How often the hosts to send to directly are looked for again (Tailscale, names in `peers`).
const PEERS_EVERY: Duration = Duration::from_secs(60);
/// How long an address a host was heard from is remembered.
const REMEMBER_PEER_SECS: u64 = 30 * 24 * 3600;
/// A host heard over BLE or the network within this long is taken to be reachable without the relay.
const HEARD_LOCALLY: Duration = Duration::from_mins(10);
/// How long a claim waits for an answer before it goes through the relay too.
const ESCALATE: Duration = Duration::from_millis(700);

/// What a frame turned out to be.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Heard {
    /// Not the household's (or ours): dropped.
    Nothing,
    /// The household's, seen before through another transport.
    Again,
    /// The household's, first seen now.
    New,
}

/// How a frame came.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Via {
    Ble,
    Lan,
    Relay,
}

pub struct Agent {
    cfg: Config,
    me: SenderId,
    bluez: Bluez,
    adapter: String,
    lan: Option<Arc<Lan>>,
    relay: Option<Relay>,
    frames: broadcast::Sender<Frame>,
    /// Bumped whenever what `list` shows may have changed.
    changed: watch::Sender<u64>,
    state_path: PathBuf,
    inner: Mutex<Inner>,
}

struct Inner {
    seq: u8,
    state: State,
    dedupe: protocol::Dedupe,
    /// Which host said it holds a device, and when.
    holders: HashMap<DeviceId, (SenderId, Instant)>,
    /// Devices given away, by path: refused until then.
    given_away: HashMap<String, Instant>,
    hello_sent: HashMap<SenderId, Instant>,
    /// Names coming over BLE in parts.
    names: protocol::Names,
    scan_until: Option<Instant>,
    scanning: bool,
    peers_at: Option<Instant>,
    /// When each host was last heard other than through the relay.
    heard_locally: HashMap<SenderId, Instant>,
}

#[derive(Debug, Serialize)]
pub struct ListedDevice {
    pub mac: String,
    pub name: String,
    pub icon: String,
    pub here: bool,
    /// The host that holds it, when another one does.
    pub holder: Option<String>,
}

impl Agent {
    pub fn new(
        cfg: Config,
        state: State,
        state_path: PathBuf,
        bluez: Bluez,
        adapter: String,
        lan: Option<Arc<Lan>>,
        relay: Option<Relay>,
    ) -> Arc<Self> {
        let mut state = state;
        let me = state.sender();
        let (frames, _) = broadcast::channel(64);
        let (changed, _) = watch::channel(0);
        Arc::new(Self {
            cfg,
            me,
            bluez,
            adapter,
            lan,
            relay,
            frames,
            changed,
            state_path,
            inner: Mutex::new(Inner {
                seq: 0,
                state,
                dedupe: protocol::Dedupe::default(),
                holders: HashMap::new(),
                given_away: HashMap::new(),
                hello_sent: HashMap::new(),
                names: protocol::Names::default(),
                scan_until: None,
                scanning: false,
                peers_at: None,
                heard_locally: HashMap::new(),
            }),
        })
    }

    fn lock(&self) -> MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    pub fn adapter(&self) -> &str {
        &self.adapter
    }

    pub fn name(&self) -> &str {
        &self.cfg.name
    }

    pub fn subscribe(&self) -> watch::Receiver<u64> {
        self.changed.subscribe()
    }

    fn bump(&self) {
        self.changed.send_modify(|n| *n = n.wrapping_add(1));
    }

    /// Asks the other hosts which devices they hold; their answers come in as they arrive.
    pub async fn ask(&self) {
        self.scan_for(Duration::from_secs(10)).await;
        self.send(Kind::Where, NO_DEVICE).await;
    }

    fn save(&self) {
        let r = self.lock().state.save(&self.state_path);
        if let Err(e) = r {
            tracing::warn!("{e}");
        }
    }

    async fn paired(&self) -> Vec<Device> {
        self.bluez.devices().await.unwrap_or_else(|e| {
            tracing::warn!("listing devices: {e}");
            Vec::new()
        })
    }

    fn moves(&self, d: &Device) -> bool {
        d.movable() && !self.cfg.ignore.contains(&d.mac)
    }

    async fn movable(&self) -> Vec<Device> {
        self.paired().await.into_iter().filter(|d| self.moves(d)).collect()
    }

    fn name_of(&self, sender: SenderId) -> String {
        let key = hex(&sender);
        self.lock().state.names.get(&key).cloned().unwrap_or_else(|| format!("host {key}"))
    }

    fn frame(&self, kind: Kind, time: u32, device: DeviceId, payload: Vec<u8>) -> Vec<u8> {
        let seq = {
            let mut inner = self.lock();
            inner.seq = inner.seq.wrapping_add(1);
            inner.seq
        };
        self.cfg.keys.encode(&Frame { kind, sender: self.me, time, seq, device, payload })
    }

    /// Whether a frame needs the relay: it is the last resort, for when some host of the household wasn't heard over
    /// BLE or the network lately (or none is known yet).
    fn needs_relay(&self) -> bool {
        if self.cfg.relay_always {
            return true;
        }
        let inner = self.lock();
        let mut others: Vec<SenderId> = inner.state.names.keys().filter_map(|s| crate::config::unhex4(s)).collect();
        others.extend(inner.holders.values().map(|(s, _)| *s));
        others.is_empty()
            || others.iter().any(|s| inner.heard_locally.get(s).is_none_or(|t| t.elapsed() >= HEARD_LOCALLY))
    }

    /// Sends a frame through the relay only: a claim nobody answered otherwise.
    fn send_relay(&self, kind: Kind, device: DeviceId) {
        if let Some(relay) = &self.relay {
            tracing::debug!("send {kind:?} {} through the relay", hex(&device));
            let time = u32::try_from(protocol::now_secs()).unwrap_or(u32::MAX);
            relay.send(&self.frame(kind, time, device, vec![]));
        }
    }

    /// Sends a frame on every transport (the relay only when needed): says whether it went through the relay. HELLO
    /// goes over BLE as NAME parts, as it doesn't fit one advertisement.
    async fn send(&self, kind: Kind, device: DeviceId) -> bool {
        tracing::debug!("send {kind:?} {}", hex(&device));
        let time = u32::try_from(protocol::now_secs()).unwrap_or(u32::MAX);
        let payload =
            if kind == Kind::Hello { protocol::short_name(&self.cfg.name).as_bytes().to_vec() } else { vec![] };
        let bytes = self.frame(kind, time, device, payload);
        if let Some(lan) = &self.lan {
            lan.send(&bytes).await;
        }
        let relayed = match &self.relay {
            Some(relay) if self.needs_relay() => {
                relay.send(&bytes);
                true
            }
            _ => false,
        };
        let adverts = if kind == Kind::Hello {
            protocol::name_parts(&self.cfg.name)
                .into_iter()
                .map(|(device, payload)| self.frame(Kind::Name, time, device, payload))
                .collect()
        } else {
            vec![bytes]
        };
        for bytes in adverts {
            let bluez = self.bluez.clone();
            let adapter = self.adapter.clone();
            tokio::spawn(async move {
                if let Err(e) = bluez.advertise(&adapter, bytes, ADVERT_SECS).await {
                    tracing::debug!("advertising: {e}");
                }
            });
        }
        relayed
    }

    /// A host told its name: remembered, and answered with ours (at most once a minute), as it may not know it.
    async fn learn(&self, sender: SenderId, name: String) {
        let changed = {
            let mut inner = self.lock();
            let old = inner.state.names.insert(hex(&sender), name.clone());
            old.as_deref() != Some(name.as_str())
        };
        if changed {
            tracing::info!("host {} is {name}", hex(&sender));
            self.save();
        }
        self.hello_to(sender).await;
    }

    /// Says hello to a host, at most once a minute.
    async fn hello_to(&self, sender: SenderId) {
        let due = {
            let mut inner = self.lock();
            let due = inner.hello_sent.get(&sender).is_none_or(|t| t.elapsed() >= HELLO_EVERY);
            if due {
                inner.hello_sent.insert(sender, Instant::now());
            }
            due
        };
        if due {
            self.send(Kind::Hello, NO_DEVICE).await;
        }
    }

    pub async fn startup(&self) {
        // Devices this host blocked before it stopped are let go of.
        let blocked = std::mem::take(&mut self.lock().state.blocked);
        for path in &blocked {
            let _ = self.bluez.set_blocked(path, false).await;
        }
        self.save();
        self.refresh_peers().await;
        self.send(Kind::Hello, NO_DEVICE).await;
        for d in self.movable().await.into_iter().filter(|d| d.connected) {
            self.send(Kind::Held, self.cfg.keys.device_id(&d.mac)).await;
        }
        self.update_scan().await;
    }

    pub async fn shutdown(&self) {
        let given: Vec<String> = self.lock().given_away.drain().map(|(p, _)| p).collect();
        for path in given {
            let _ = self.bluez.set_blocked(&path, false).await;
        }
        self.lock().state.blocked.clear();
        self.save();
        if self.lock().scanning {
            let _ = self.bluez.discovery(&self.adapter, false).await;
        }
    }

    pub async fn tick(&self) {
        let expired: Vec<String> = {
            let mut inner = self.lock();
            let now = Instant::now();
            let expired: Vec<String> =
                inner.given_away.iter().filter(|(_, until)| **until <= now).map(|(p, _)| p.clone()).collect();
            for p in &expired {
                inner.given_away.remove(p);
            }
            expired
        };
        for path in expired {
            self.unrefuse(&path).await;
        }
        if let Some(lan) = &self.lan {
            lan.join();
        }
        if self.lock().peers_at.is_none_or(|t| t.elapsed() >= PEERS_EVERY) {
            self.refresh_peers().await;
        }
        self.update_scan().await;
    }

    async fn unrefuse(&self, path: &str) {
        if let Err(e) = self.bluez.set_blocked(path, false).await {
            tracing::warn!("unblocking {path}: {e}");
        }
        self.lock().state.blocked.retain(|p| p != path);
        self.save();
    }

    /// BLE scanning costs power and can disturb audio, so by default it runs only while it matters: a device is
    /// connected here (someone may claim it), or this host just took or looked for one. It also keeps LE input devices
    /// from reconnecting, so the first of these gives way to them.
    async fn update_scan(&self) {
        let want = match self.cfg.ble_scan {
            BleScan::Always => true,
            BleScan::Never => false,
            BleScan::Auto => {
                let soon = self.lock().scan_until.is_some_and(|t| t > Instant::now());
                soon || {
                    let paired = self.paired().await;
                    paired.iter().any(|d| d.connected && self.moves(d)) && !paired.iter().any(Device::awaited)
                }
            }
        };
        if want == self.lock().scanning {
            return;
        }
        match self.bluez.discovery(&self.adapter, want).await {
            // BlueZ already has it so for this client: what was wanted
            Err(e) if want && e.to_string().contains("InProgress") => self.lock().scanning = true,
            Err(e) if !want && e.to_string().contains("No discovery started") => self.lock().scanning = false,
            Ok(()) => {
                tracing::debug!("BLE scan {}", if want { "on" } else { "off" });
                self.lock().scanning = want;
            }
            Err(e) => tracing::warn!("BLE scan {}: {e}", if want { "on" } else { "off" }),
        }
    }

    async fn scan_for(&self, d: Duration) {
        self.lock().scan_until = Some(Instant::now() + d);
        self.update_scan().await;
    }

    /// A frame from the local network: its sender is sent to directly from now on, when it is one of ours.
    pub async fn on_lan_frame(&self, bytes: &[u8], from: std::net::Ipv4Addr) {
        self.on_frame_from(bytes, Via::Lan, Some(from)).await;
    }

    /// The sender of a new frame from the local network is sent to directly from now on: recorded before the frame is
    /// answered, so that the answer goes there too. Only a frame first seen now: a copy replayed from a forged address
    /// must not make this host send there.
    async fn heard_at(&self, from: std::net::Ipv4Addr) {
        if crate::net::is_local(from)
            && let Some(lan) = &self.lan
        {
            lan.heard(from);
            let now = protocol::now_secs();
            let save = {
                let mut inner = self.lock();
                let last = inner.state.peers.insert(from.to_string(), now);
                while inner.state.peers.len() > crate::net::MAX_PEERS {
                    let Some(oldest) = inner.state.peers.iter().min_by_key(|(_, t)| **t).map(|(ip, _)| ip.clone())
                    else {
                        break;
                    };
                    inner.state.peers.remove(&oldest);
                }
                last.is_none_or(|t| now.saturating_sub(t) > 3600)
            };
            if save {
                self.save();
                self.refresh_peers().await;
            }
        }
    }

    /// Where to send directly besides multicast: the configured peers, the tailnet, and addresses heard lately.
    async fn refresh_peers(&self) {
        let Some(lan) = &self.lan else { return };
        self.lock().peers_at = Some(Instant::now());
        let tailscale = self.cfg.tailscale;
        let (mut peers, me) =
            tokio::task::spawn_blocking(
                move || if tailscale { crate::net::tailscale_peers() } else { (vec![], vec![]) },
            )
            .await
            .unwrap_or_default();
        for host in &self.cfg.peers {
            match tokio::net::lookup_host((host.as_str(), crate::net::PORT)).await {
                Ok(addrs) => peers.extend(addrs.filter_map(|a| match a.ip() {
                    std::net::IpAddr::V4(ip) => Some(ip),
                    std::net::IpAddr::V6(_) => None,
                })),
                Err(e) => tracing::debug!("peer {host}: {e}"),
            }
        }
        let now = protocol::now_secs();
        {
            let mut inner = self.lock();
            inner.state.peers.retain(|_, t| now.saturating_sub(*t) < REMEMBER_PEER_SECS);
            peers.extend(
                inner
                    .state
                    .peers
                    .keys()
                    .filter_map(|ip| ip.parse::<std::net::Ipv4Addr>().ok())
                    .filter(|ip| crate::net::is_local(*ip)),
            );
        }
        peers.retain(|ip| !me.contains(ip));
        peers.sort_unstable();
        peers.dedup();
        tracing::debug!("sending directly to {peers:?}");
        lan.set_known(peers);
    }

    /// Says whether the frame was one of the household's, from another host, and whether it was new.
    pub async fn on_frame(&self, bytes: &[u8], via: Via) -> Heard {
        self.on_frame_from(bytes, via, None).await
    }

    async fn on_frame_from(&self, bytes: &[u8], via: Via, from: Option<std::net::Ipv4Addr>) -> Heard {
        let frame = match self.cfg.keys.decode(bytes) {
            Ok(f) => f,
            Err(e) => {
                tracing::debug!("dropped a frame: {e}");
                return Heard::Nothing;
            }
        };
        if frame.sender == self.me {
            return Heard::Nothing;
        }
        if via != Via::Relay {
            self.lock().heard_locally.insert(frame.sender, Instant::now());
        }
        if !self.lock().dedupe.fresh(&frame, protocol::now_secs()) {
            return Heard::Again;
        }
        if let Some(from) = from {
            self.heard_at(from).await;
        }
        tracing::debug!("received {:?} {} from {}", frame.kind, hex(&frame.device), hex(&frame.sender));
        let known = self.lock().state.names.contains_key(&hex(&frame.sender));
        match frame.kind {
            Kind::Hello => {
                let name = String::from_utf8_lossy(&frame.payload).trim().to_owned();
                self.learn(frame.sender, name).await;
            }
            Kind::Name => {
                let name = self.lock().names.add(&frame);
                if let Some(name) = name {
                    self.learn(frame.sender, name).await;
                }
            }
            Kind::Held => self.on_held(&frame).await,
            Kind::Released => {
                let mut inner = self.lock();
                if inner.holders.get(&frame.device).is_some_and(|(s, _)| *s == frame.sender) {
                    inner.holders.remove(&frame.device);
                }
            }
            Kind::Where => {
                for d in self.movable().await.into_iter().filter(|d| d.connected) {
                    let id = self.cfg.keys.device_id(&d.mac);
                    if frame.device == NO_DEVICE || frame.device == id {
                        self.send(Kind::Held, id).await;
                    }
                }
            }
            Kind::Claim => self.on_claim(&frame).await,
        }
        if !known && !matches!(frame.kind, Kind::Hello | Kind::Name) {
            self.hello_to(frame.sender).await;
        }
        let _ = self.frames.send(frame);
        self.bump();
        Heard::New
    }

    async fn on_held(&self, frame: &Frame) {
        self.lock().holders.insert(frame.device, (frame.sender, Instant::now()));
        // The device is with another host now: it won't come back by itself, so stop refusing it.
        let devices = self.movable().await;
        for d in devices.iter().filter(|d| self.cfg.keys.device_id(&d.mac) == frame.device) {
            if self.lock().given_away.remove(&d.path).is_some() {
                self.unrefuse(&d.path).await;
            }
        }
    }

    async fn on_claim(&self, frame: &Frame) {
        self.lock().holders.insert(frame.device, (frame.sender, Instant::now()));
        let devices = self.movable().await;
        let Some(d) = devices.into_iter().find(|d| d.connected && self.cfg.keys.device_id(&d.mac) == frame.device)
        else {
            return;
        };
        let to = self.name_of(frame.sender);
        tracing::info!("{} moves to {to}", d.name);
        {
            let mut inner = self.lock();
            inner.given_away.insert(d.path.clone(), Instant::now() + REFUSE);
            if !inner.state.blocked.contains(&d.path) {
                inner.state.blocked.push(d.path.clone());
            }
        }
        self.save();
        if let Err(e) = self.bluez.disconnect(&d.path).await {
            tracing::warn!("disconnecting {}: {e}", d.name);
        }
        // Blocking also refuses the device's own attempts to come back here.
        if let Err(e) = self.bluez.set_blocked(&d.path, true).await {
            tracing::warn!("blocking {}: {e}", d.name);
        }
        self.send(Kind::Released, frame.device).await;
        notify(&d, &format!("Moved to {to}"));
        self.bump();
    }

    pub async fn on_connected(&self, path: &str, connected: bool) {
        let Some(d) = self.movable().await.into_iter().find(|d| d.path == path) else {
            // Not ours to move, but the scan depends on it
            self.update_scan().await;
            return;
        };
        let id = self.cfg.keys.device_id(&d.mac);
        if connected {
            tracing::info!("{} connected here", d.name);
            self.send(Kind::Held, id).await;
        } else if !self.lock().given_away.contains_key(path) {
            tracing::info!("{} disconnected", d.name);
            self.send(Kind::Released, id).await;
        }
        self.bump();
        self.update_scan().await;
    }

    pub async fn list(&self, ask: bool) -> Vec<ListedDevice> {
        if ask {
            self.scan_for(Duration::from_secs(10)).await;
            self.send(Kind::Where, NO_DEVICE).await;
            tokio::time::sleep(WHERE_WAIT).await;
        }
        let devices = self.movable().await;
        devices
            .into_iter()
            .map(|d| {
                let id = self.cfg.keys.device_id(&d.mac);
                let holder = if d.connected {
                    None
                } else {
                    let h = self.lock().holders.get(&id).filter(|(_, t)| t.elapsed() < HELD_FRESH).map(|(s, _)| *s);
                    // A host not named yet is still somewhere else: its id means nothing to the user
                    h.map(|s| {
                        self.lock().state.names.get(&hex(&s)).cloned().unwrap_or_else(|| "another device".to_owned())
                    })
                };
                ListedDevice { mac: d.mac, name: d.name, icon: d.icon, here: d.connected, holder }
            })
            .collect()
    }

    /// Takes a device to this host: claims it, waits for its holder to let go, connects.
    pub async fn take(&self, target: &str) -> Result<String, String> {
        let devices = self.movable().await;
        let d = resolve(&devices, target)?;
        if d.connected {
            return Ok(format!("{} is already here", d.name));
        }
        if self.lock().given_away.remove(&d.path).is_some() || d.blocked {
            self.unrefuse(&d.path).await;
        }
        self.scan_for(Duration::from_secs(30)).await;
        let id = self.cfg.keys.device_id(&d.mac);
        let holder = self.lock().holders.get(&id).filter(|(_, t)| t.elapsed() < HELD_FRESH).map(|(s, _)| *s);
        let mut frames = self.frames.subscribe();
        let relayed = self.send(Kind::Claim, id).await;
        let wait = async {
            while let Ok(f) = frames.recv().await {
                if f.kind == Kind::Released && f.device == id && holder.is_none_or(|h| h == f.sender) {
                    return Some(f.sender);
                }
            }
            None
        };
        tokio::pin!(wait);
        let limit = if holder.is_some() { RELEASE_WAIT } else { RELEASE_WAIT_UNKNOWN };
        // Nobody answered over BLE or the network: the claim goes through the relay as well
        let releaser = match tokio::time::timeout(ESCALATE, &mut wait).await {
            Ok(r) => r,
            Err(_) if !relayed && self.relay.is_some() => {
                self.send_relay(Kind::Claim, id);
                tokio::time::timeout(limit, &mut wait).await.ok().flatten()
            }
            Err(_) => tokio::time::timeout(limit.saturating_sub(ESCALATE), &mut wait).await.ok().flatten(),
        };
        // The answer is in: a scan would only keep an LE device from connecting
        self.lock().scan_until = None;
        self.update_scan().await;
        let released = releaser.is_some();
        tracing::info!(
            "taking {}: {}",
            d.name,
            if released {
                "released"
            } else if holder.is_some() {
                "no answer from its holder"
            } else {
                "no holder"
            }
        );
        let tries = if holder.is_some() || released { CONNECT_TRIES } else { CONNECT_TRIES_UNKNOWN };
        let mut last = String::new();
        for attempt in 1..=tries {
            match self.bluez.connect(&d.path).await {
                Ok(()) => {
                    let from = releaser.or(holder).map(|s| self.name_of(s));
                    notify(d, &from.map_or_else(|| "Connected".to_owned(), |h| format!("Connected · moved from {h}")));
                    return Ok(format!("{} is here", d.name));
                }
                Err(e) => {
                    last = e.to_string();
                    tracing::info!("connecting {} (try {attempt}): {last}", d.name);
                }
            }
            if attempt < tries {
                tokio::time::sleep(CONNECT_GAP).await;
            }
        }
        Err(format!("{} didn't connect: {last}", d.name))
    }
}

fn resolve<'a>(devices: &'a [Device], target: &str) -> Result<&'a Device, String> {
    let t = target.trim().to_lowercase();
    if let Some(d) = devices.iter().find(|d| d.mac.eq_ignore_ascii_case(&t) || d.name.to_lowercase() == t) {
        return Ok(d);
    }
    let matches: Vec<&Device> = devices.iter().filter(|d| d.name.to_lowercase().contains(&t)).collect();
    match matches.as_slice() {
        [d] => Ok(d),
        [] => Err(format!("no paired audio or input device matches {target:?}")),
        _ => Err(format!(
            "{target:?} matches {}",
            matches.iter().map(|d| d.name.as_str()).collect::<Vec<_>>().join(", ")
        )),
    }
}

fn notify(d: &Device, body: &str) {
    let r = std::process::Command::new("notify-send")
        .args(["-a", "bt-handoff", "-i", &d.icon, &d.name, body])
        .stdin(std::process::Stdio::null())
        .spawn();
    if let Ok(mut child) = r {
        std::thread::spawn(move || child.wait());
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn dev(name: &str, mac: &str) -> Device {
        Device {
            path: String::new(),
            mac: mac.into(),
            name: name.into(),
            icon: "audio-headset".into(),
            connected: false,
            blocked: false,
            hogp: false,
        }
    }

    #[test]
    fn keyboards_stay_where_they_are() {
        let icon = |icon: &str| Device { icon: icon.into(), ..dev("", "") }.movable();
        assert!(icon("audio-headset") && icon("input-gaming") && icon("input-mouse"));
        assert!(!icon("input-keyboard") && !icon("phone"));
    }

    #[test]
    fn a_disconnected_le_input_device_is_awaited() {
        let keyboard = Device { hogp: true, ..dev("", "") };
        assert!(keyboard.awaited());
        assert!(!Device { connected: true, ..keyboard.clone() }.awaited());
        // Given away to another host: it isn't to come back
        assert!(!Device { blocked: true, ..keyboard }.awaited());
        assert!(!dev("", "").awaited());
    }

    #[test]
    fn resolves_by_mac_name_or_part() {
        let devices = [dev("WH-1000XM4", "80:99:E7:1B:AF:A4"), dev("WF-1000XM3", "14:3F:A6:F9:61:1F")];
        assert_eq!(resolve(&devices, "80:99:e7:1b:af:a4").unwrap().name, "WH-1000XM4");
        assert_eq!(resolve(&devices, "wf-1000xm3").unwrap().name, "WF-1000XM3");
        assert_eq!(resolve(&devices, "xm4").unwrap().name, "WH-1000XM4");
        assert!(resolve(&devices, "1000").unwrap_err().contains("matches"));
        assert!(resolve(&devices, "jbl").is_err());
    }
}
