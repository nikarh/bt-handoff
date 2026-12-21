//! The local network (UDP multicast) and the relay (ntfy-compatible).

use std::collections::HashMap;
use std::io::BufRead as _;
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use tokio::net::UdpSocket;
use tokio::sync::mpsc;

use crate::protocol;

pub const GROUP: Ipv4Addr = Ipv4Addr::new(239, 255, 43, 17);
pub const PORT: u16 = 47417;
/// How long a host heard on the local network is also sent to directly.
const PEER_FOR: Duration = Duration::from_mins(10);
/// Datagrams looked at per second, at most: a flood costs a bounded share of one core (each needs an HMAC), the rest
/// is dropped unread.
const RECEIVE_PER_SEC: u32 = 200;
/// Addresses sent to directly, at most.
pub const MAX_PEERS: usize = 32;

/// An address a host of the household can have: private, link-local or CGNAT (Tailscale), never a public one, so
/// that no frame can make this host send to the internet.
pub fn is_local(ip: Ipv4Addr) -> bool {
    let [a, b, ..] = ip.octets();
    ip.is_private() || ip.is_link_local() || (a == 100 && (b & 0xC0) == 64)
}

pub struct Lan {
    socket: UdpSocket,
    /// Hosts of the household heard here lately: multicast may not reach them (a phone's hotspot sends it out on
    /// mobile data), so frames go to them directly too.
    peers: Mutex<HashMap<Ipv4Addr, Instant>>,
    /// Configured, from Tailscale, or heard before: sent to directly as well.
    known: Mutex<Vec<Ipv4Addr>>,
}

impl Lan {
    pub async fn bind() -> std::io::Result<Arc<Self>> {
        let socket = UdpSocket::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, PORT)).await?;
        socket.set_multicast_loop_v4(false)?;
        let lan = Arc::new(Self { socket, peers: Mutex::new(HashMap::new()), known: Mutex::new(Vec::new()) });
        lan.join();
        Ok(lan)
    }

    /// Joins the group on the interface of the default route; again after the network changes. Joining twice fails
    /// harmlessly.
    pub fn join(&self) {
        let _ = self.socket.join_multicast_v4(GROUP, Ipv4Addr::UNSPECIFIED);
    }

    /// A frame of the household came from this address.
    pub fn heard(&self, from: Ipv4Addr) {
        if !is_local(from) {
            return;
        }
        let mut peers = self.peers.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        peers.insert(from, Instant::now());
        while peers.len() > MAX_PEERS {
            let Some(oldest) = peers.iter().min_by_key(|(_, t)| **t).map(|(ip, _)| *ip) else { break };
            peers.remove(&oldest);
        }
    }

    pub fn set_known(&self, known: Vec<Ipv4Addr>) {
        *self.known.lock().unwrap_or_else(std::sync::PoisonError::into_inner) = known;
    }

    pub async fn send(&self, frame: &[u8]) {
        let mut peers: Vec<Ipv4Addr> = {
            let mut peers = self.peers.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
            peers.retain(|_, t| t.elapsed() < PEER_FOR);
            peers.keys().copied().collect()
        };
        peers.extend(self.known.lock().unwrap_or_else(std::sync::PoisonError::into_inner).iter());
        peers.sort_unstable();
        peers.dedup();
        for to in std::iter::once(GROUP).chain(peers) {
            if let Err(e) = self.socket.send_to(frame, SocketAddrV4::new(to, PORT)).await {
                tracing::debug!("local network send to {to}: {e}");
            }
        }
    }

    pub async fn receive(self: Arc<Self>, tx: mpsc::Sender<(Vec<u8>, Ipv4Addr)>) {
        let mut buf = [0u8; 512];
        let mut second = Instant::now();
        let mut taken = 0u32;
        loop {
            match self.socket.recv_from(&mut buf).await {
                Ok(_)
                    if {
                        if second.elapsed() >= Duration::from_secs(1) {
                            second = Instant::now();
                            taken = 0;
                        }
                        taken += 1;
                        taken > RECEIVE_PER_SEC
                    } => {}
                Ok((n, SocketAddr::V4(from))) => {
                    let _ = tx.send((buf.get(..n).unwrap_or_default().to_vec(), *from.ip())).await;
                }
                Ok(_) => {}
                Err(e) => {
                    tracing::debug!("local network receive: {e}");
                    tokio::time::sleep(Duration::from_secs(1)).await;
                }
            }
        }
    }
}

/// The IPv4 addresses of the online hosts of the tailnet, and of this one; nothing without Tailscale.
pub fn tailscale_peers() -> (Vec<Ipv4Addr>, Vec<Ipv4Addr>) {
    let Ok(out) = std::process::Command::new("tailscale").args(["status", "--json"]).output() else {
        return (vec![], vec![]);
    };
    let Ok(status) = serde_json::from_slice::<serde_json::Value>(&out.stdout) else { return (vec![], vec![]) };
    let ips = |node: &serde_json::Value| -> Vec<Ipv4Addr> {
        node.get("TailscaleIPs")
            .and_then(serde_json::Value::as_array)
            .map_or_else(Vec::new, |a| a.iter().filter_map(|ip| ip.as_str()?.parse().ok()).collect())
    };
    let peers = status.get("Peer").and_then(serde_json::Value::as_object).map_or_else(Vec::new, |p| {
        p.values()
            .filter(|n| n.get("Online").and_then(serde_json::Value::as_bool) == Some(true))
            .flat_map(ips)
            .collect()
    });
    (peers, status.get("Self").map_or_else(Vec::new, ips))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_addresses_only() {
        for ip in ["192.168.1.20", "10.1.2.3", "172.16.0.1", "100.101.0.2", "169.254.1.1"] {
            assert!(is_local(ip.parse().unwrap()), "{ip}");
        }
        for ip in ["8.8.8.8", "100.128.0.1", "1.1.1.1", "239.255.43.17", "255.255.255.255"] {
            assert!(!is_local(ip.parse().unwrap()), "{ip}");
        }
    }
}

/// Sends and receives frames through an ntfy-compatible relay, on threads of its own (blocking HTTP).
pub struct Relay {
    out: std::sync::mpsc::Sender<Vec<u8>>,
}

#[derive(serde::Deserialize)]
struct Event {
    event: String,
    #[serde(default)]
    message: String,
}

impl Relay {
    /// Frames go encrypted; the server is asked neither to keep them nor to pass them to Firebase.
    pub fn start(base: &str, keys: protocol::Keys, tx: mpsc::Sender<Vec<u8>>) -> Self {
        let topic = keys.topic();
        let send_keys = keys.clone();
        let url = format!("{base}/{topic}");
        let config = ureq::Agent::config_builder().timeout_connect(Some(Duration::from_secs(10)));
        // OpenSSL's TLS, with the system's trust store.
        #[cfg(feature = "openssl")]
        let config = config.tls_config(
            ureq::tls::TlsConfig::builder()
                .provider(ureq::tls::TlsProvider::NativeTls)
                .root_certs(ureq::tls::RootCerts::PlatformVerifier)
                .build(),
        );
        let agent: ureq::Agent = config.build().into();
        let (out, rx) = std::sync::mpsc::channel::<Vec<u8>>();
        let send_agent = agent.clone();
        let send_url = url.clone();
        std::thread::spawn(move || {
            for frame in rx {
                let sent = send_agent
                    .post(&send_url)
                    .header("Cache", "no")
                    .header("Firebase", "no")
                    .send(send_keys.seal_relay(&frame));
                if let Err(e) = sent {
                    tracing::debug!("relay send: {e}");
                }
            }
        });
        std::thread::spawn(move || {
            let mut backoff = 1;
            loop {
                match agent.get(&format!("{url}/json")).call() {
                    Ok(resp) => {
                        backoff = 1;
                        tracing::info!("relay connected");
                        let reader = std::io::BufReader::new(resp.into_body().into_reader());
                        for line in reader.lines() {
                            let Ok(line) = line else { break };
                            let Ok(ev) = serde_json::from_str::<Event>(&line) else { continue };
                            if ev.event == "message"
                                && let Some(frame) = keys.open_relay(&ev.message)
                                && tx.blocking_send(frame).is_err()
                            {
                                return;
                            }
                        }
                        tracing::info!("relay disconnected");
                    }
                    Err(e) => tracing::debug!("relay: {e}"),
                }
                std::thread::sleep(Duration::from_secs(backoff));
                backoff = (backoff * 2).min(60);
            }
        });
        Self { out }
    }

    pub fn send(&self, frame: &[u8]) {
        let _ = self.out.send(frame.to_vec());
    }
}
