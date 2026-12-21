//! The local network (UDP multicast) and the relay (ntfy-compatible).

use std::io::BufRead as _;
use std::net::{Ipv4Addr, SocketAddrV4};
use std::sync::Arc;
use std::time::Duration;

use tokio::net::UdpSocket;
use tokio::sync::mpsc;

use crate::protocol;

pub const GROUP: Ipv4Addr = Ipv4Addr::new(239, 255, 43, 17);
pub const PORT: u16 = 47417;

pub struct Lan {
    socket: UdpSocket,
}

impl Lan {
    pub async fn bind() -> std::io::Result<Arc<Self>> {
        let socket = UdpSocket::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, PORT)).await?;
        socket.set_multicast_loop_v4(false)?;
        let lan = Arc::new(Self { socket });
        lan.join();
        Ok(lan)
    }

    /// Joins the group on the interface of the default route; again after the network changes. Joining twice fails
    /// harmlessly.
    pub fn join(&self) {
        let _ = self.socket.join_multicast_v4(GROUP, Ipv4Addr::UNSPECIFIED);
    }

    pub async fn send(&self, frame: &[u8]) {
        if let Err(e) = self.socket.send_to(frame, SocketAddrV4::new(GROUP, PORT)).await {
            tracing::debug!("local network send: {e}");
        }
    }

    pub async fn receive(self: Arc<Self>, tx: mpsc::Sender<Vec<u8>>) {
        let mut buf = [0u8; 512];
        loop {
            match self.socket.recv_from(&mut buf).await {
                Ok((n, _)) => {
                    let _ = tx.send(buf.get(..n).unwrap_or_default().to_vec()).await;
                }
                Err(e) => {
                    tracing::debug!("local network receive: {e}");
                    tokio::time::sleep(Duration::from_secs(1)).await;
                }
            }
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
    pub fn start(base: &str, topic: &str, tx: mpsc::Sender<Vec<u8>>) -> Self {
        let url = format!("{base}/{topic}");
        let agent: ureq::Agent =
            ureq::Agent::config_builder().timeout_connect(Some(Duration::from_secs(10))).build().into();
        let (out, rx) = std::sync::mpsc::channel::<Vec<u8>>();
        let send_agent = agent.clone();
        let send_url = url.clone();
        std::thread::spawn(move || {
            for frame in rx {
                if let Err(e) = send_agent.post(&send_url).send(protocol::to_text(&frame)) {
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
                                && let Some(frame) = protocol::from_text(&ev.message)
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
