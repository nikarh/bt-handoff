//! The daemon's socket: one JSON request per line, one JSON reply per line.

use std::os::unix::fs::PermissionsExt as _;
use std::path::Path;
use std::sync::Arc;

use serde::{Deserialize, Serialize};
use tokio::io::{AsyncBufReadExt as _, AsyncWriteExt as _, BufReader};
use tokio::net::{UnixListener, UnixStream};

use crate::agent::{Agent, ListedDevice};

#[derive(Debug, Serialize, Deserialize)]
#[serde(tag = "cmd", rename_all = "lowercase")]
pub enum Request {
    /// The movable devices and where they are; `ask` asks the other hosts first.
    List {
        #[serde(default)]
        ask: bool,
    },
    Take {
        device: String,
    },
    /// A reply now and again whenever something changes, until the client goes away.
    Watch,
}

#[derive(Debug, Default, Serialize, Deserialize)]
pub struct Reply {
    pub ok: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub message: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub devices: Option<Vec<Listed>>,
    /// This host's name.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
}

/// A device as the client sees it.
#[derive(Debug, Serialize, Deserialize)]
pub struct Listed {
    pub mac: String,
    pub name: String,
    pub icon: String,
    pub here: bool,
    pub holder: Option<String>,
}

impl From<ListedDevice> for Listed {
    fn from(d: ListedDevice) -> Self {
        Self { mac: d.mac, name: d.name, icon: d.icon, here: d.here, holder: d.holder }
    }
}

pub fn listen(path: &Path) -> std::io::Result<UnixListener> {
    let _ = std::fs::remove_file(path);
    let listener = UnixListener::bind(path)?;
    std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))?;
    Ok(listener)
}

pub async fn serve(listener: UnixListener, agent: Arc<Agent>) {
    loop {
        let Ok((stream, _)) = listener.accept().await else { continue };
        let agent = agent.clone();
        tokio::spawn(async move { client(stream, agent).await });
    }
}

async fn client(stream: UnixStream, agent: Arc<Agent>) {
    let (read, mut write) = stream.into_split();
    let mut lines = BufReader::new(read).lines();
    while let Ok(Some(line)) = lines.next_line().await {
        if let Ok(Request::Watch) = serde_json::from_str::<Request>(&line) {
            watch(&mut write, &agent).await;
            return;
        }
        let reply = match serde_json::from_str::<Request>(&line) {
            Ok(Request::List { ask }) => Reply {
                ok: true,
                devices: Some(agent.list(ask).await.into_iter().map(Listed::from).collect()),
                ..Reply::default()
            },
            Ok(Request::Take { device }) => match agent.take(&device).await {
                Ok(m) => Reply { ok: true, message: Some(m), ..Reply::default() },
                Err(e) => Reply { ok: false, error: Some(e), ..Reply::default() },
            },
            Ok(Request::Watch) => continue,
            Err(e) => Reply { ok: false, error: Some(format!("bad request: {e}")), ..Reply::default() },
        };
        let Ok(mut out) = serde_json::to_vec(&reply) else { return };
        out.push(b'\n');
        if write.write_all(&out).await.is_err() {
            return;
        }
    }
}

async fn watch(write: &mut tokio::net::unix::OwnedWriteHalf, agent: &Agent) {
    let mut changes = agent.subscribe();
    let asking = agent.ask();
    asking.await;
    loop {
        let reply = Reply {
            ok: true,
            name: Some(agent.name().to_owned()),
            devices: Some(agent.list(false).await.into_iter().map(Listed::from).collect()),
            ..Reply::default()
        };
        let Ok(mut out) = serde_json::to_vec(&reply) else { return };
        out.push(b'\n');
        if write.write_all(&out).await.is_err() {
            return;
        }
        // Settles a burst of changes into one reply; repeats now and then so a client sees the daemon is alive.
        let _ = tokio::time::timeout(std::time::Duration::from_secs(30), changes.changed()).await;
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
        changes.mark_unchanged();
    }
}

/// Sends one request to the daemon and returns its reply.
pub async fn request(path: &Path, req: &Request) -> Result<Reply, String> {
    let stream = UnixStream::connect(path)
        .await
        .map_err(|e| format!("{}: {e} (is `bt-handoff daemon` running?)", path.display()))?;
    let (read, mut write) = stream.into_split();
    let mut line = serde_json::to_vec(req).map_err(|e| e.to_string())?;
    line.push(b'\n');
    write.write_all(&line).await.map_err(|e| e.to_string())?;
    let mut lines = BufReader::new(read).lines();
    let reply = lines.next_line().await.map_err(|e| e.to_string())?.ok_or("the daemon closed the connection")?;
    serde_json::from_str(&reply).map_err(|e| e.to_string())
}
