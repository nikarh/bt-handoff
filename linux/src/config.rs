//! The configuration file and the state kept between runs.

use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::protocol::{Keys, SenderId};

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("{0}: {1}")]
    Io(PathBuf, std::io::Error),
    #[error("{0}: {1}")]
    Toml(PathBuf, toml::de::Error),
    #[error("{0}: {1}")]
    Json(PathBuf, serde_json::Error),
    #[error("{0}: no configuration; create one with `bt-handoff init` (or `bt-handoff init --key <key>` to join)")]
    Missing(PathBuf),
    #[error("{0}: exactly one of `key` and `key_file` must be set")]
    KeyChoice(PathBuf),
    #[error("{0}: the key is not 32 bytes of unpadded base64url")]
    BadKey(PathBuf),
    #[error("{0:?}: a name has 1 to 32 bytes")]
    BadName(String),
}

#[derive(Debug, Clone, Copy, Default, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum BleScan {
    /// Listen while a device is connected here, and for a while after taking or looking for one.
    #[default]
    Auto,
    Always,
    Never,
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
struct File {
    name: Option<String>,
    key: Option<String>,
    key_file: Option<PathBuf>,
    relay: Option<String>,
    #[serde(default)]
    ble_scan: BleScan,
    #[serde(default)]
    ignore: Vec<String>,
    #[serde(default)]
    peers: Vec<String>,
    tailscale: Option<bool>,
    #[serde(default)]
    relay_always: bool,
}

pub struct Config {
    pub name: String,
    pub keys: Keys,
    pub relay: Option<String>,
    pub ble_scan: BleScan,
    pub ignore: Vec<String>,
    /// Hosts to send to directly, by address or name, where multicast doesn't reach (another network, a VPN).
    pub peers: Vec<String>,
    /// Sends directly to the online hosts of the tailnet too, when Tailscale is installed.
    pub tailscale: bool,
    /// The relay for every frame, not only when the other hosts weren't heard otherwise lately.
    pub relay_always: bool,
}

fn dir(var: &str, fallback: &str) -> PathBuf {
    std::env::var_os(var)
        .map(PathBuf::from)
        .filter(|p| p.is_absolute())
        .unwrap_or_else(|| PathBuf::from(std::env::var_os("HOME").unwrap_or_default()).join(fallback))
}

pub fn config_path() -> PathBuf {
    dir("XDG_CONFIG_HOME", ".config").join("bt-handoff/config.toml")
}

pub fn state_path() -> PathBuf {
    dir("XDG_STATE_HOME", ".local/state").join("bt-handoff/state.json")
}

pub fn socket_path() -> PathBuf {
    std::env::var_os("XDG_RUNTIME_DIR").map_or_else(std::env::temp_dir, PathBuf::from).join("bt-handoff.sock")
}

pub fn hostname() -> String {
    std::fs::read_to_string("/proc/sys/kernel/hostname")
        .map(|s| s.trim().to_owned())
        .ok()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "linux".to_owned())
}

impl Config {
    pub fn load(path: &Path) -> Result<Self, Error> {
        let text = match std::fs::read_to_string(path) {
            Ok(t) => t,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Err(Error::Missing(path.into())),
            Err(e) => return Err(Error::Io(path.into(), e)),
        };
        let f: File = toml::from_str(&text).map_err(|e| Error::Toml(path.into(), e))?;
        let key = match (f.key, f.key_file) {
            (Some(k), None) => k,
            (None, Some(p)) => std::fs::read_to_string(&p).map_err(|e| Error::Io(p, e))?,
            _ => return Err(Error::KeyChoice(path.into())),
        };
        let keys = Keys::parse(&key).ok_or_else(|| Error::BadKey(path.into()))?;
        Ok(Self {
            name: f.name.filter(|n| !n.trim().is_empty()).unwrap_or_else(hostname),
            keys,
            relay: f.relay.map(|r| r.trim_end_matches('/').to_owned()).filter(|r| !r.is_empty()),
            ble_scan: f.ble_scan,
            peers: f.peers,
            tailscale: f.tailscale.unwrap_or(true),
            relay_always: f.relay_always,
            ignore: f.ignore.iter().map(|m| m.to_ascii_uppercase()).collect(),
        })
    }

    /// Writes a new configuration file with the given key (or a new one) and this machine's name.
    pub fn init(path: &Path, key: Option<&str>) -> Result<String, Error> {
        let key = match key {
            Some(k) => {
                Keys::parse(k).ok_or_else(|| Error::BadKey(path.into()))?;
                k.trim().to_owned()
            }
            None => new_key(),
        };
        let text = format!(
            "# bt-handoff: the same key on every host of the household.\n\
             name = {name:?}\n\
             key = {key:?}\n\
             # An ntfy-compatible relay, for hosts nothing else reaches (frames go encrypted):\n\
             # relay = \"https://ntfy.sh\"\n\
             # Send every frame through it, not only when the other hosts weren't heard otherwise lately:\n\
             # relay_always = false\n\
             # When to listen for BLE: auto (while a device is connected here), always, never.\n\
             # ble_scan = \"auto\"\n\
             # Paired devices to leave alone, by address:\n\
             # ignore = []\n\
             # Hosts to send to directly where multicast doesn't reach, by address or name:\n\
             # peers = [\"100.101.0.2\", \"phone.example.ts.net\"]\n\
             # Send to the online hosts of the tailnet too (when Tailscale is installed):\n\
             # tailscale = true\n",
            name = hostname(),
        );
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent).map_err(|e| Error::Io(parent.into(), e))?;
        }
        write_private(path, text.as_bytes())?;
        Ok(key)
    }
}

/// Renames this host in its configuration file, keeping the rest of the file as it is.
pub fn set_name(path: &Path, name: &str) -> Result<(), Error> {
    let name = name.trim();
    if name.is_empty() || name.len() > crate::protocol::MAX_NAME {
        return Err(Error::BadName(name.to_owned()));
    }
    let text = std::fs::read_to_string(path).map_err(|e| Error::Io(path.into(), e))?;
    let line = format!("name = {}", toml::Value::String(name.to_owned()));
    let mut lines: Vec<String> = text.lines().map(str::to_owned).collect();
    let at = lines.iter().position(|l| {
        let l = l.trim_start();
        l.strip_prefix("name").is_some_and(|rest| rest.trim_start().starts_with('='))
    });
    match at {
        Some(i) => {
            if let Some(l) = lines.get_mut(i) {
                *l = line;
            }
        }
        // Before any table, where top-level keys go
        None => lines.insert(lines.iter().position(|l| l.trim_start().starts_with('[')).unwrap_or(lines.len()), line),
    }
    let mut text = lines.join("\n");
    text.push('\n');
    toml::from_str::<toml::Table>(&text).map_err(|e| Error::Toml(path.into(), e))?;
    write_private(path, text.as_bytes())
}

fn write_private(path: &Path, data: &[u8]) -> Result<(), Error> {
    use std::io::Write as _;
    use std::os::unix::fs::OpenOptionsExt as _;
    let tmp = path.with_extension("tmp");
    let mut f = std::fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .open(&tmp)
        .map_err(|e| Error::Io(tmp.clone(), e))?;
    f.write_all(data).map_err(|e| Error::Io(tmp.clone(), e))?;
    std::fs::rename(&tmp, path).map_err(|e| Error::Io(path.into(), e))
}

pub fn new_key() -> String {
    let mut key = [0u8; 32];
    if getrandom::fill(&mut key).is_err() {
        unreachable!("the kernel's random source is always there");
    }
    crate::protocol::to_text(&key)
}

/// Kept between runs: this host's sender id, the names of the other hosts, the devices it blocked.
#[derive(Debug, Default, Serialize, Deserialize)]
pub struct State {
    #[serde(default)]
    pub sender: String,
    #[serde(default)]
    pub names: BTreeMap<String, String>,
    #[serde(default)]
    pub blocked: Vec<String>,
    /// Addresses frames of the household came from on the network, and when (unix seconds).
    #[serde(default)]
    pub peers: BTreeMap<String, u64>,
}

pub fn hex(b: &[u8]) -> String {
    b.iter().fold(String::new(), |mut s, x| {
        let _ = write!(s, "{x:02x}");
        s
    })
}

pub fn unhex4(s: &str) -> Option<[u8; 4]> {
    let mut out = [0; 4];
    if s.len() != 8 {
        return None;
    }
    for (i, o) in out.iter_mut().enumerate() {
        *o = u8::from_str_radix(s.get(i * 2..i * 2 + 2)?, 16).ok()?;
    }
    Some(out)
}

impl State {
    pub fn load(path: &Path) -> Result<Self, Error> {
        match std::fs::read(path) {
            Ok(b) => serde_json::from_slice(&b).map_err(|e| Error::Json(path.into(), e)),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(Self::default()),
            Err(e) => Err(Error::Io(path.into(), e)),
        }
    }

    pub fn save(&self, path: &Path) -> Result<(), Error> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent).map_err(|e| Error::Io(parent.into(), e))?;
        }
        let data = serde_json::to_vec_pretty(self).map_err(|e| Error::Json(path.into(), e))?;
        write_private(path, &data)
    }

    /// This host's sender id, chosen once.
    pub fn sender(&mut self) -> SenderId {
        if let Some(s) = unhex4(&self.sender) {
            return s;
        }
        let mut s = [0u8; 4];
        if getrandom::fill(&mut s).is_err() {
            unreachable!("the kernel's random source is always there");
        }
        self.sender = hex(&s);
        s
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rename() {
        let dir = std::env::temp_dir().join(format!("bt-handoff-rename-{}", std::process::id()));
        let path = dir.join("config.toml");
        Config::init(&path, None).unwrap();
        set_name(&path, " Kitchen \"laptop\" ").unwrap();
        let cfg = Config::load(&path).unwrap();
        assert_eq!(cfg.name, "Kitchen \"laptop\"");
        assert!(std::fs::read_to_string(&path).unwrap().contains("# An ntfy-compatible relay"));
        assert!(set_name(&path, "").is_err());
        assert!(set_name(&path, &"x".repeat(33)).is_err());
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn init_and_load() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("c/config.toml");
        let key = Config::init(&path, None).unwrap();
        let c = Config::load(&path).unwrap();
        assert_eq!(c.keys.topic(), Keys::parse(&key).unwrap().topic());
        assert_eq!(c.ble_scan, BleScan::Auto);
        assert!(c.relay.is_none());
        assert!(matches!(Config::init(&path, Some("short")), Err(Error::BadKey(_))));
    }

    #[test]
    fn sender_is_kept() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("state.json");
        let mut s = State::load(&path).unwrap();
        let id = s.sender();
        s.save(&path).unwrap();
        assert_eq!(State::load(&path).unwrap().sender(), id);
    }
}
