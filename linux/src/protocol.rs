//! Frames between hosts: see `docs/protocol.md`.

use std::collections::HashMap;
use std::fmt::Write as _;
use std::time::{Duration, Instant};

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use hmac::{Hmac, KeyInit as _, Mac as _};
use sha2::Sha256;

pub const MAGIC: u8 = 0xB7;
pub const VERSION: u8 = 1;
/// The company id of BLE manufacturer data reserved for tests, used by every frame.
pub const COMPANY: u16 = 0xFFFF;
const HEADER: usize = 15;
const TAG: usize = 8;
/// How far a frame's time may be from ours.
pub const MAX_SKEW_SECS: u64 = 60;
pub const MAX_NAME: usize = 32;

pub type DeviceId = [u8; 4];
pub type SenderId = [u8; 4];
pub const NO_DEVICE: DeviceId = [0; 4];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    Claim = 1,
    Released = 2,
    Where = 3,
    Held = 4,
    Hello = 5,
}

impl Kind {
    fn from_u8(v: u8) -> Option<Self> {
        Some(match v {
            1 => Self::Claim,
            2 => Self::Released,
            3 => Self::Where,
            4 => Self::Held,
            5 => Self::Hello,
            _ => return None,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Frame {
    pub kind: Kind,
    pub sender: SenderId,
    pub time: u32,
    pub seq: u8,
    pub device: DeviceId,
    pub payload: Vec<u8>,
}

#[derive(Debug, thiserror::Error, PartialEq, Eq)]
pub enum DecodeError {
    #[error("too short")]
    TooShort,
    #[error("not a bt-handoff frame")]
    Magic,
    #[error("version {0} not understood")]
    Version(u8),
    #[error("unknown type {0}")]
    Kind(u8),
    #[error("wrong tag (another household key?)")]
    Tag,
}

fn hmac(key: &[u8], parts: &[&[u8]]) -> [u8; 32] {
    let Ok(mut mac) = Hmac::<Sha256>::new_from_slice(key) else { unreachable!("HMAC takes keys of any length") };
    for p in parts {
        mac.update(p);
    }
    mac.finalize().into_bytes().into()
}

fn prefix<const N: usize>(b: &[u8; 32]) -> [u8; N] {
    let mut out = [0; N];
    out.copy_from_slice(b.get(..N).unwrap_or_default());
    out
}

/// What the household key gives: the frame key, device ids and the relay topic.
#[derive(Clone)]
pub struct Keys {
    key: [u8; 32],
    frame_key: [u8; 32],
}

impl Keys {
    pub fn new(key: [u8; 32]) -> Self {
        let frame_key = hmac(&key, &[b"bt-handoff frame v1"]);
        Self { key, frame_key }
    }

    /// Decodes an unpadded base64url key of 32 bytes.
    pub fn parse(text: &str) -> Option<Self> {
        let bytes = URL_SAFE_NO_PAD.decode(text.trim()).ok()?;
        Some(Self::new(bytes.try_into().ok()?))
    }

    pub fn device_id(&self, mac: &str) -> DeviceId {
        prefix(&hmac(&self.key, &[b"bt-handoff device v1", mac.to_ascii_uppercase().as_bytes()]))
    }

    pub fn topic(&self) -> String {
        let h: [u8; 12] = prefix(&hmac(&self.key, &[b"bt-handoff topic v1"]));
        let mut s = String::from("bth-");
        for b in h {
            let _ = write!(s, "{b:02x}");
        }
        s
    }

    pub fn encode(&self, f: &Frame) -> Vec<u8> {
        let mut out = Vec::with_capacity(HEADER + f.payload.len() + TAG);
        out.push(MAGIC);
        out.push((VERSION << 4) | f.kind as u8);
        out.extend_from_slice(&f.sender);
        out.extend_from_slice(&f.time.to_be_bytes());
        out.push(f.seq);
        out.extend_from_slice(&f.device);
        out.extend_from_slice(&f.payload);
        let tag: [u8; TAG] = prefix(&hmac(&self.frame_key, &[&out]));
        out.extend_from_slice(&tag);
        out
    }

    pub fn decode(&self, b: &[u8]) -> Result<Frame, DecodeError> {
        if b.len() < HEADER + TAG {
            return Err(DecodeError::TooShort);
        }
        let (body, tag) = b.split_at(b.len() - TAG);
        let (head, payload) = body.split_at(HEADER);
        let [magic, vt, s0, s1, s2, s3, t0, t1, t2, t3, seq, d0, d1, d2, d3] = head else {
            return Err(DecodeError::TooShort);
        };
        if *magic != MAGIC {
            return Err(DecodeError::Magic);
        }
        if vt >> 4 != VERSION {
            return Err(DecodeError::Version(vt >> 4));
        }
        let want: [u8; TAG] = prefix(&hmac(&self.frame_key, &[body]));
        if want != tag {
            return Err(DecodeError::Tag);
        }
        let kind = Kind::from_u8(vt & 0x0F).ok_or(DecodeError::Kind(vt & 0x0F))?;
        Ok(Frame {
            kind,
            sender: [*s0, *s1, *s2, *s3],
            time: u32::from_be_bytes([*t0, *t1, *t2, *t3]),
            seq: *seq,
            device: [*d0, *d1, *d2, *d3],
            payload: payload.to_vec(),
        })
    }
}

/// Text form of a frame for the relay.
pub fn to_text(frame: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(frame)
}

pub fn from_text(text: &str) -> Option<Vec<u8>> {
    URL_SAFE_NO_PAD.decode(text.trim()).ok()
}

pub fn now_secs() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

/// Drops frames already seen (the same frame comes over several transports) and frames too far from our clock.
#[derive(Default)]
pub struct Dedupe {
    seen: HashMap<(SenderId, u32, u8), Instant>,
}

impl Dedupe {
    pub fn fresh(&mut self, f: &Frame, now: u64) -> bool {
        if now.abs_diff(u64::from(f.time)) > MAX_SKEW_SECS {
            return false;
        }
        let window = Duration::from_secs(MAX_SKEW_SECS * 2 + 1);
        self.seen.retain(|_, t| t.elapsed() < window);
        self.seen.insert((f.sender, f.time, f.seq), Instant::now()).is_none()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn keys() -> Keys {
        Keys::parse("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8").unwrap()
    }

    fn hex(b: &[u8]) -> String {
        crate::config::hex(b)
    }

    #[test]
    fn vectors() {
        let k = keys();
        assert_eq!(hex(&k.frame_key), "80cf99c60a888e0bde69239a6d3e847917082844a7114918fb95c28b518320b8");
        assert_eq!(hex(&k.device_id("80:99:e7:1b:af:a4")), "75c79a85");
        assert_eq!(k.topic(), "bth-aa9ef2cff5890a96e01579e9");
        let claim = Frame {
            kind: Kind::Claim,
            sender: [0x11, 0x22, 0x33, 0x44],
            time: 1_700_000_000,
            seq: 7,
            device: k.device_id("80:99:E7:1B:AF:A4"),
            payload: vec![],
        };
        let bytes = k.encode(&claim);
        assert_eq!(hex(&bytes), "b711112233446553f1000775c79a8511cbe0a2c79433fa");
        assert_eq!(to_text(&bytes), "txERIjNEZVPxAAd1x5qFEcvgoseUM_o");
        assert_eq!(k.decode(&from_text("txERIjNEZVPxAAd1x5qFEcvgoseUM_o").unwrap()), Ok(claim));
        let hello = Frame {
            kind: Kind::Hello,
            sender: [0x11, 0x22, 0x33, 0x44],
            time: 1_700_000_000,
            seq: 8,
            device: NO_DEVICE,
            payload: b"laptop".to_vec(),
        };
        let bytes = k.encode(&hello);
        assert_eq!(hex(&bytes), "b715112233446553f10008000000006c6170746f70153b3c6c48e7bac3");
        assert_eq!(k.decode(&bytes), Ok(hello));
    }

    #[test]
    fn rejects() {
        let k = keys();
        let mut b = k.encode(&Frame {
            kind: Kind::Held,
            sender: [1, 2, 3, 4],
            time: 5,
            seq: 0,
            device: [9; 4],
            payload: vec![],
        });
        assert_eq!(k.decode(b.get(..10).unwrap()), Err(DecodeError::TooShort));
        b[12] ^= 1;
        assert_eq!(k.decode(&b), Err(DecodeError::Tag));
        b[0] = 0;
        assert_eq!(k.decode(&b), Err(DecodeError::Magic));
        let other = Keys::new([7; 32]);
        let b = k.encode(&Frame {
            kind: Kind::Held,
            sender: [1, 2, 3, 4],
            time: 5,
            seq: 0,
            device: [9; 4],
            payload: vec![],
        });
        assert_eq!(other.decode(&b), Err(DecodeError::Tag));
    }

    #[test]
    fn dedupe() {
        let f = Frame { kind: Kind::Held, sender: [1; 4], time: 1000, seq: 1, device: [2; 4], payload: vec![] };
        let mut d = Dedupe::default();
        assert!(d.fresh(&f, 1010));
        assert!(!d.fresh(&f, 1010));
        assert!(d.fresh(&Frame { seq: 2, ..f.clone() }, 1010));
        assert!(!d.fresh(&Frame { seq: 3, ..f }, 1100));
    }
}
