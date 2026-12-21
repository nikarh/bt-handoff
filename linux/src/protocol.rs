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
/// Name bytes in one NAME frame: three in the device field, four as payload.
const NAME_PART: usize = 7;
/// How long the parts of a name are waited for.
const NAME_WAIT: Duration = Duration::from_secs(30);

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
    Name = 6,
}

impl Kind {
    fn from_u8(v: u8) -> Option<Self> {
        Some(match v {
            1 => Self::Claim,
            2 => Self::Released,
            3 => Self::Where,
            4 => Self::Held,
            5 => Self::Hello,
            6 => Self::Name,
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

/// AES-256-GCM, no associated data: the ciphertext with its 16-byte tag after it.
#[cfg(not(feature = "openssl"))]
mod aead {
    use ring::aead::{AES_256_GCM, Aad, LessSafeKey, Nonce, UnboundKey};

    fn cipher(key: &[u8; 32]) -> LessSafeKey {
        let Ok(key) = UnboundKey::new(&AES_256_GCM, key) else { unreachable!("the key is 32 bytes") };
        LessSafeKey::new(key)
    }

    pub fn seal(key: &[u8; 32], nonce: [u8; 12], plain: &[u8]) -> Vec<u8> {
        let mut body = plain.to_vec();
        let n = Nonce::assume_unique_for_key(nonce);
        if cipher(key).seal_in_place_append_tag(n, Aad::empty(), &mut body).is_err() {
            unreachable!("a frame is far shorter than AES-GCM's limit");
        }
        body
    }

    pub fn open(key: &[u8; 32], nonce: &[u8], sealed: &[u8]) -> Option<Vec<u8>> {
        let n = Nonce::try_assume_unique_for_key(nonce).ok()?;
        let mut body = sealed.to_vec();
        Some(cipher(key).open_in_place(n, Aad::empty(), &mut body).ok()?.to_vec())
    }
}

/// AES-256-GCM, no associated data: the ciphertext with its 16-byte tag after it.
#[cfg(feature = "openssl")]
mod aead {
    use openssl::symm::{Cipher, decrypt_aead, encrypt_aead};

    pub fn seal(key: &[u8; 32], nonce: [u8; 12], plain: &[u8]) -> Vec<u8> {
        let mut tag = [0u8; 16];
        let Ok(mut body) = encrypt_aead(Cipher::aes_256_gcm(), key, Some(&nonce), &[], plain, &mut tag) else {
            unreachable!("a frame is far shorter than AES-GCM's limit");
        };
        body.extend_from_slice(&tag);
        body
    }

    /// OpenSSL checks the tag in constant time (`CRYPTO_memcmp`).
    pub fn open(key: &[u8; 32], nonce: &[u8], sealed: &[u8]) -> Option<Vec<u8>> {
        let (body, tag) = sealed.split_at_checked(sealed.len().checked_sub(16)?)?;
        decrypt_aead(Cipher::aes_256_gcm(), key, Some(nonce), &[], body, tag).ok()
    }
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
    relay_key: [u8; 32],
}

impl Keys {
    pub fn new(key: [u8; 32]) -> Self {
        let frame_key = hmac(&key, &[b"bt-handoff frame v1"]);
        let relay_key = hmac(&key, &[b"bt-handoff relay v1"]);
        Self { key, frame_key, relay_key }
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

    /// A frame for the relay, which only passes it on: encrypted (AES-256-GCM, a random nonce), as unpadded
    /// base64url of nonce ‖ ciphertext ‖ tag.
    pub fn seal_relay(&self, frame: &[u8]) -> String {
        let mut nonce = [0u8; 12];
        if getrandom::fill(&mut nonce).is_err() {
            unreachable!("the kernel's random source is always there");
        }
        self.seal_relay_with(frame, nonce)
    }

    fn seal_relay_with(&self, frame: &[u8], nonce: [u8; 12]) -> String {
        let mut out = nonce.to_vec();
        out.extend_from_slice(&aead::seal(&self.relay_key, nonce, frame));
        to_text(&out)
    }

    /// The frame in a relay message, when it is one of this household's.
    pub fn open_relay(&self, text: &str) -> Option<Vec<u8>> {
        let bytes = from_text(text)?;
        if bytes.len() < 12 + 16 {
            return None;
        }
        let (nonce, body) = bytes.split_at(12);
        aead::open(&self.relay_key, nonce, body)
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
        // In constant time: how much of a forged tag was right must not show in how long the check took
        let Ok(mut mac) = Hmac::<Sha256>::new_from_slice(&self.frame_key) else { unreachable!("any key length") };
        mac.update(body);
        mac.verify_truncated_left(tag).map_err(|_| DecodeError::Tag)?;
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

/// A name cut to `MAX_NAME` bytes, on a character boundary.
pub fn short_name(name: &str) -> &str {
    let mut end = name.len().min(MAX_NAME);
    while !name.is_char_boundary(end) {
        end -= 1;
    }
    name.get(..end).unwrap_or_default()
}

/// The device field and payload of each NAME frame that carries `name` over BLE. All parts of one name are sent with
/// the same time, which is what ties them together.
pub fn name_parts(name: &str) -> Vec<(DeviceId, Vec<u8>)> {
    let bytes = short_name(name).as_bytes();
    let chunks: Vec<&[u8]> = if bytes.is_empty() { vec![&[]] } else { bytes.chunks(NAME_PART).collect() };
    let count = chunks.len();
    chunks
        .into_iter()
        .enumerate()
        .map(|(i, chunk)| {
            let mut device = [0; 4];
            // At most 5 parts: both fit in a nibble
            device[0] = u8::try_from((i << 4) | (count - 1)).unwrap_or_default();
            let (head, payload) = chunk.split_at(chunk.len().min(3));
            device.get_mut(1..=head.len()).unwrap_or_default().copy_from_slice(head);
            (device, payload.to_vec())
        })
        .collect()
}

/// The parts of one name that came so far, by index, and when the first did.
type Partial = (Instant, Vec<Option<Vec<u8>>>);

/// Puts names together from their NAME parts.
#[derive(Default)]
pub struct Names {
    partial: HashMap<(SenderId, u32), Partial>,
}

impl Names {
    /// Takes a NAME frame; gives the name once all its parts are in.
    pub fn add(&mut self, f: &Frame) -> Option<String> {
        self.partial.retain(|_, (t, _)| t.elapsed() < NAME_WAIT);
        let [head, a, b, c] = f.device;
        let index = usize::from(head >> 4);
        let count = usize::from(head & 0x0F) + 1;
        if index >= count || count * NAME_PART > MAX_NAME + NAME_PART || f.payload.len() > NAME_PART - 3 {
            return None;
        }
        let entry = self.partial.entry((f.sender, f.time)).or_insert_with(|| (Instant::now(), vec![None; count]));
        if entry.1.len() != count {
            return None;
        }
        let mut part = vec![a, b, c];
        part.extend_from_slice(&f.payload);
        *entry.1.get_mut(index)? = Some(part);
        if entry.1.iter().any(Option::is_none) {
            return None;
        }
        let (_, parts) = self.partial.remove(&(f.sender, f.time))?;
        let mut bytes: Vec<u8> = parts.into_iter().flatten().flatten().collect();
        while bytes.last() == Some(&0) {
            bytes.pop();
        }
        Some(String::from_utf8_lossy(&bytes).trim().to_owned())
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
        let sealed = k.seal_relay_with(&bytes, [0x42; 12]);
        assert_eq!(sealed, "QkJCQkJCQkJCQkJCrorVxZO1Fb2Ek542BYmMK96RqJkNK0_Xa7CfTCDCXnZDxB3fyw1Y");
        assert_eq!(hex(&k.relay_key), "3e0d12cc10d7f4ff0e74f025208a1d4f0b023ba4d723ff766ce89e547755156a");
        assert_eq!(k.open_relay(&sealed), Some(bytes.clone()));
        assert_eq!(k.open_relay(&k.seal_relay(&bytes)), Some(bytes.clone()));
        assert_eq!(Keys::new([7; 32]).open_relay(&sealed), None);
        assert_eq!(k.open_relay(&to_text(&bytes)), None);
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
    fn names() {
        let k = keys();
        let parts = name_parts("OnePlus 8T");
        let frames: Vec<Frame> = parts
            .into_iter()
            .enumerate()
            .map(|(i, (device, payload))| Frame {
                kind: Kind::Name,
                sender: [0x11, 0x22, 0x33, 0x44],
                time: 1_700_000_000,
                seq: 9 + u8::try_from(i).unwrap(),
                device,
                payload,
            })
            .collect();
        let hexes: Vec<String> = frames.iter().map(|f| hex(&k.encode(f))).collect();
        assert_eq!(
            hexes,
            [
                "b716112233446553f10009014f6e65506c75734478752af5fed56e",
                "b716112233446553f1000a11203854f4f39e5fde51c62f"
            ]
        );
        let mut names = Names::default();
        assert_eq!(names.add(&frames[1]), None);
        assert_eq!(names.add(&frames[0]), Some("OnePlus 8T".to_owned()));
        for bytes in &hexes {
            assert!(bytes.len() / 2 <= 27, "fits a legacy advert");
        }
        // Short, long and multibyte names come back whole, or cut at 32 bytes on a character boundary
        for name in ["", "a", "laptop", "1234567", "12345678", "Ноутбук на кухне", &"x".repeat(40)] {
            let mut names = Names::default();
            let mut got = None;
            for (i, (device, payload)) in name_parts(name).into_iter().enumerate().rev() {
                let seq = u8::try_from(i).unwrap();
                got = names.add(&Frame { kind: Kind::Name, sender: [1; 4], time: 5, seq, device, payload });
            }
            assert_eq!(got.as_deref(), Some(short_name(name)), "{name}");
        }
        assert_eq!(short_name("Ноутбук на кухне").len(), 30);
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
    fn garbage_never_panics() {
        let k = keys();
        let good =
            k.encode(&Frame { kind: Kind::Held, sender: [1; 4], time: 5, seq: 0, device: [9; 4], payload: vec![] });
        let mut state = 0x9E37_79B9_u32;
        let mut names = Names::default();
        for len in 0..600 {
            for _ in 0..20 {
                let bytes: Vec<u8> = (0..len)
                    .map(|_| {
                        state ^= state << 13;
                        state ^= state >> 17;
                        state ^= state << 5;
                        state.to_le_bytes()[0]
                    })
                    .collect();
                assert!(k.decode(&bytes).is_err());
                assert_eq!(k.open_relay(&to_text(&bytes)), None);
            }
            // A real frame cut short or grown is no frame either
            if len < good.len() {
                assert!(k.decode(good.get(..len).unwrap()).is_err());
            }
        }
        // Name parts with every head byte: never a panic, never more than 32 bytes
        for head in 0..=255u8 {
            let f = Frame {
                kind: Kind::Name,
                sender: [2; 4],
                time: 1,
                seq: head,
                device: [head, 1, 2, 3],
                payload: vec![4; 4],
            };
            if let Some(n) = names.add(&f) {
                assert!(n.len() <= MAX_NAME);
            }
        }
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
