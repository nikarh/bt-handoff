//! Adding a host with a QR code: see `docs/pairing.md`.

use std::time::Duration;

use hmac::{Hmac, KeyInit as _, Mac as _};
use sha2::Sha256;
use tokio::sync::mpsc;
use zbus::{OwnedObjectPath, OwnedVariant};

use crate::bluez::{Advertisement, Bluez};
use crate::protocol;

pub const SERVICE_UUID: &str = "fb57237b-af16-4e21-be6b-9e69338ecec7";
pub const CHAR_UUID: &str = "c88754d3-9553-4a9f-aaad-e753c41b1892";
const ROOT: &str = "/dev/nikarh/bthandoff/join";
const VALUE_LEN: usize = 48;

fn hmac(key: &[u8], parts: &[&[u8]]) -> [u8; 32] {
    let Ok(mut mac) = Hmac::<Sha256>::new_from_slice(key) else { unreachable!("HMAC takes keys of any length") };
    for p in parts {
        mac.update(p);
    }
    mac.finalize().into_bytes().into()
}

pub fn key_qr_text(key: &str) -> String {
    format!("bthandoff:key:{}", key.trim())
}

pub fn join_qr_text(secret: &[u8; 32]) -> String {
    format!("bthandoff:join:{}", protocol::to_text(secret))
}

pub fn join_id(secret: &[u8; 32]) -> [u8; 4] {
    let h = hmac(secret, &[b"bt-handoff join id v1"]);
    let mut id = [0; 4];
    id.copy_from_slice(h.get(..4).unwrap_or_default());
    id
}

/// What the phone writes: the key, hidden and authenticated with the join secret.
#[cfg(test)]
pub fn seal(secret: &[u8; 32], key: &[u8; 32]) -> Vec<u8> {
    let stream = hmac(secret, &[b"bt-handoff join stream v1"]);
    let cipher: Vec<u8> = key.iter().zip(stream).map(|(k, s)| k ^ s).collect();
    let tag = hmac(secret, &[b"bt-handoff join tag v1", &cipher]);
    let mut out = cipher;
    out.extend_from_slice(tag.get(..16).unwrap_or_default());
    out
}

/// The key, when `value` was sealed with this secret.
pub fn open(secret: &[u8; 32], value: &[u8]) -> Option<[u8; 32]> {
    if value.len() != VALUE_LEN {
        return None;
    }
    let (cipher, tag) = value.split_at(32);
    let want = hmac(secret, &[b"bt-handoff join tag v1", cipher]);
    // Not constant time, but a wrong guess gains nothing: the secret is new for every join and never repeats.
    if want.get(..16) != Some(tag) {
        return None;
    }
    let stream = hmac(secret, &[b"bt-handoff join stream v1"]);
    let mut key = [0u8; 32];
    for ((k, c), s) in key.iter_mut().zip(cipher).zip(stream) {
        *k = c ^ s;
    }
    Some(key)
}

/// A QR code as JSON for a UI to draw: `{"qr": ["0110…", …]}`, one string per row, `1` for dark.
pub fn qr_json(text: &str) -> Result<String, String> {
    let code = qrcode::QrCode::new(text.as_bytes()).map_err(|e| e.to_string())?;
    let width = code.width();
    let colors = code.to_colors();
    let rows: Vec<String> = colors
        .chunks(width)
        .map(|row| row.iter().map(|c| if *c == qrcode::Color::Dark { '1' } else { '0' }).collect())
        .collect();
    Ok(serde_json::json!({ "qr": rows }).to_string())
}

/// A QR code for the terminal, two rows of modules per line, dark modules drawn in the text's colour. With `colour`,
/// black on white whatever the terminal's colours (ANSI, as `qrencode -t ansiutf8`), so it scans on a dark terminal
/// as on a light one.
pub fn render_qr(text: &str, colour: bool) -> Result<String, String> {
    use qrcode::render::unicode::Dense1x2;
    let code = qrcode::QrCode::new(text.as_bytes()).map_err(|e| e.to_string())?;
    let plain = code.render::<Dense1x2>().quiet_zone(true).build();
    if !colour {
        return Ok(plain);
    }
    Ok(plain.lines().map(|line| format!("\x1b[30;47m{line}\x1b[0m")).collect::<Vec<_>>().join("\n"))
}

struct Service;

#[zbus::interface(name = "org.bluez.GattService1")]
#[allow(clippy::unused_self, reason = "D-Bus properties take self")]
impl Service {
    #[zbus(property, name = "UUID")]
    fn uuid(&self) -> String {
        SERVICE_UUID.to_owned()
    }

    #[zbus(property)]
    fn primary(&self) -> bool {
        true
    }
}

struct Characteristic {
    secret: [u8; 32],
    found: mpsc::Sender<[u8; 32]>,
}

#[zbus::interface(name = "org.bluez.GattCharacteristic1")]
#[allow(clippy::unused_self, reason = "D-Bus properties take self")]
impl Characteristic {
    #[zbus(property, name = "UUID")]
    fn uuid(&self) -> String {
        CHAR_UUID.to_owned()
    }

    #[zbus(property)]
    fn service(&self) -> OwnedObjectPath {
        OwnedObjectPath::try_from(format!("{ROOT}/service0")).unwrap_or_default()
    }

    #[zbus(property)]
    fn flags(&self) -> Vec<String> {
        vec!["write".to_owned()]
    }

    async fn write_value(
        &self,
        value: Vec<u8>,
        options: std::collections::HashMap<String, OwnedVariant>,
    ) -> zbus::fdo::Result<()> {
        tracing::debug!("join write from {:?}", options.get("device"));
        if let Some(key) = open(&self.secret, &value) {
            let _ = self.found.send(key).await;
            Ok(())
        } else {
            tracing::warn!("a write with the wrong secret ({} bytes)", value.len());
            Err(zbus::fdo::Error::Failed("not for this join code".to_owned()))
        }
    }
}

/// Shows a join code and waits for a phone of the household to hand the key over Bluetooth.
pub async fn receive_key(secret: [u8; 32], timeout: Duration) -> Result<[u8; 32], String> {
    let bluez = Bluez::new().await.map_err(|e| format!("D-Bus: {e}"))?;
    let adapter = bluez.adapter().await.map_err(|e| format!("BlueZ: {e}"))?.ok_or("no Bluetooth adapter")?;
    let (tx, mut rx) = mpsc::channel(1);
    let objects = bluez.connection().object_server();
    let fail = |e: zbus::Error| format!("serving the join service: {e}");
    objects.at(ROOT, zbus::fdo::ObjectManager).await.map_err(fail)?;
    objects.at(format!("{ROOT}/service0").as_str(), Service).await.map_err(fail)?;
    objects.at(format!("{ROOT}/service0/char0").as_str(), Characteristic { secret, found: tx }).await.map_err(fail)?;
    bluez.register_gatt(&adapter, ROOT).await.map_err(|e| format!("registering the join service: {e}"))?;
    let ad = Advertisement {
        connectable: true,
        manufacturer: None,
        service_data: Some((SERVICE_UUID.to_owned(), join_id(&secret).to_vec())),
    };
    let advert = bluez.start_advert(&adapter, ad).await.map_err(|e| format!("advertising: {e}"));
    let result = match advert {
        Ok(path) => {
            let r = tokio::time::timeout(timeout, rx.recv()).await;
            bluez.stop_advert(&adapter, &path).await;
            match r {
                Ok(Some(key)) => Ok(key),
                _ => Err("no phone handed the key over in time".to_owned()),
            }
        }
        Err(e) => Err(e),
    };
    bluez.unregister_gatt(&adapter, ROOT).await;
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    fn secret() -> [u8; 32] {
        let mut s = [0; 32];
        for (i, b) in s.iter_mut().enumerate() {
            *b = 32 + u8::try_from(i).unwrap();
        }
        s
    }

    fn key() -> [u8; 32] {
        let mut k = [0; 32];
        for (i, b) in k.iter_mut().enumerate() {
            *b = u8::try_from(i).unwrap();
        }
        k
    }

    #[test]
    fn vectors() {
        let s = secret();
        assert_eq!(join_qr_text(&s), "bthandoff:join:ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8");
        assert_eq!(crate::config::hex(&join_id(&s)), "c156b876");
        let value = seal(&s, &key());
        assert_eq!(
            crate::config::hex(&value),
            "5c9ecbd876790e641d08abeeec4d34436f844831c4060cefcba2cda1789040c949c89204a4341231a49902860d568029"
        );
        assert_eq!(open(&s, &value), Some(key()));
    }

    #[test]
    fn rejects_other_secrets_and_lengths() {
        let s = secret();
        let mut value = seal(&s, &key());
        assert_eq!(open(&[9; 32], &value), None);
        assert_eq!(open(&s, value.get(..40).unwrap()), None);
        value[0] ^= 1;
        assert_eq!(open(&s, &value), None);
    }

    #[test]
    fn renders() {
        let text = key_qr_text("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8");
        let plain = render_qr(&text, false).unwrap();
        assert!(plain.lines().count() > 10);
        assert!(!plain.contains('\x1b'));
        let coloured = render_qr(&text, true).unwrap();
        assert_eq!(coloured.lines().count(), plain.lines().count());
        assert!(coloured.lines().all(|l| l.starts_with("\x1b[30;47m") && l.ends_with("\x1b[0m")));
    }
}
