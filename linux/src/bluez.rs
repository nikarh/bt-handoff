//! `BlueZ` over D-Bus, as the session user: devices, connecting, blocking, BLE advertising and scanning.

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use futures_util::StreamExt as _;
use tokio::sync::mpsc;
use zbus::message::Type as MessageType;
use zbus::{Connection, MatchRule, MessageStream, OwnedObjectPath, OwnedVariant, Variant};

use crate::protocol::COMPANY;

const BLUEZ: &str = "org.bluez";
const DEVICE: &str = "org.bluez.Device1";
const ADAPTER: &str = "org.bluez.Adapter1";
/// HID over GATT: the service of keyboards, mice and gamepads that connect over Bluetooth LE.
const HOGP: &str = "00001812-0000-1000-8000-00805f9b34fb";
const PROPERTIES: &str = "org.freedesktop.DBus.Properties";
const OBJECT_MANAGER: &str = "org.freedesktop.DBus.ObjectManager";

type Props = HashMap<String, OwnedVariant>;
type Objects = HashMap<OwnedObjectPath, HashMap<String, Props>>;

#[derive(Debug, Clone)]
pub struct Device {
    pub path: String,
    pub mac: String,
    pub name: String,
    pub icon: String,
    pub connected: bool,
    pub blocked: bool,
    /// Whether it has the HID service of Bluetooth LE.
    pub hogp: bool,
}

impl Device {
    /// Audio and input devices are the ones worth moving between hosts, except keyboards: they pick their host
    /// themselves, and being without one is worse than having it on the wrong host.
    pub fn movable(&self) -> bool {
        self.icon.starts_with("audio-") || (self.icon.starts_with("input-") && self.icon != "input-keyboard")
    }

    /// Whether it is an LE input device that may be calling this host to reconnect. While a discovery runs, the
    /// kernel listens from a random address and misses calls made to the adapter's own (directed advertising).
    pub fn awaited(&self) -> bool {
        self.hogp && !self.connected && !self.blocked
    }
}

fn get<T: TryFrom<OwnedVariant>>(p: &Props, key: &str) -> Option<T> {
    p.get(key).and_then(|v| v.try_clone().ok()).and_then(|v| T::try_from(v).ok())
}

#[derive(Clone)]
pub struct Bluez {
    conn: Connection,
}

/// What `BlueZ` tells us as it happens.
#[derive(Debug)]
pub enum Event {
    /// A device connected to this host or disconnected from it.
    Connected { path: String, connected: bool },
    /// A BLE advertisement with our company id.
    Advert(Vec<u8>),
    /// An adapter went away: the controller was reset or unplugged. It comes back under another path.
    AdapterGone(String),
}

static ADVERTS: AtomicU64 = AtomicU64::new(0);

/// A BLE advertisement served to `BlueZ`: a broadcast with our manufacturer data, or a connectable one with service
/// data (pairing).
pub struct Advertisement {
    pub connectable: bool,
    pub manufacturer: Option<Vec<u8>>,
    pub service_data: Option<(String, Vec<u8>)>,
}

fn variant_bytes(b: &[u8]) -> Option<OwnedVariant> {
    OwnedVariant::try_from(Variant::from(b.to_vec())).ok()
}

#[zbus::interface(name = "org.bluez.LEAdvertisement1")]
#[allow(clippy::unused_self, reason = "D-Bus methods and properties take self")]
impl Advertisement {
    fn release(&self) {}

    #[zbus(property, name = "Type")]
    fn kind(&self) -> String {
        if self.connectable { "peripheral" } else { "broadcast" }.to_owned()
    }

    #[zbus(property)]
    fn manufacturer_data(&self) -> HashMap<u16, OwnedVariant> {
        self.manufacturer.iter().filter_map(|d| Some((COMPANY, variant_bytes(d)?))).collect()
    }

    #[zbus(property)]
    fn service_data(&self) -> HashMap<String, OwnedVariant> {
        self.service_data.iter().filter_map(|(u, d)| Some((u.clone(), variant_bytes(d)?))).collect()
    }
}

impl Bluez {
    pub async fn new() -> zbus::Result<Self> {
        Ok(Self { conn: Connection::system().await? })
    }

    async fn objects(&self) -> zbus::Result<Objects> {
        let reply = self.conn.call_method(Some(BLUEZ), "/", Some(OBJECT_MANAGER), "GetManagedObjects", &()).await?;
        reply.body().deserialize()
    }

    pub async fn adapter(&self) -> zbus::Result<Option<String>> {
        Ok(self.objects().await?.into_iter().find(|(_, i)| i.contains_key(ADAPTER)).map(|(p, _)| p.as_str().to_owned()))
    }

    /// The devices paired with this host.
    pub async fn devices(&self) -> zbus::Result<Vec<Device>> {
        let mut out: Vec<Device> = self
            .objects()
            .await?
            .into_iter()
            .filter_map(|(path, ifaces)| {
                let d = ifaces.get(DEVICE)?;
                if !get::<bool>(d, "Paired").unwrap_or(false) {
                    return None;
                }
                Some(Device {
                    path: path.as_str().to_owned(),
                    mac: get::<String>(d, "Address")?.to_ascii_uppercase(),
                    name: get::<String>(d, "Alias").unwrap_or_default(),
                    icon: get::<String>(d, "Icon").unwrap_or_default(),
                    connected: get::<bool>(d, "Connected").unwrap_or(false),
                    blocked: get::<bool>(d, "Blocked").unwrap_or(false),
                    hogp: get::<Vec<String>>(d, "UUIDs").is_some_and(|u| u.iter().any(|u| u == HOGP)),
                })
            })
            .collect();
        out.sort_by_key(|d| d.name.to_lowercase());
        Ok(out)
    }

    pub async fn connect(&self, path: &str) -> zbus::Result<()> {
        self.conn.call_method(Some(BLUEZ), path, Some(DEVICE), "Connect", &()).await.map(|_| ())
    }

    pub async fn disconnect(&self, path: &str) -> zbus::Result<()> {
        self.conn.call_method(Some(BLUEZ), path, Some(DEVICE), "Disconnect", &()).await.map(|_| ())
    }

    /// A blocked device's connections are refused; its pairing stays.
    pub async fn set_blocked(&self, path: &str, blocked: bool) -> zbus::Result<()> {
        self.conn
            .call_method(Some(BLUEZ), path, Some(PROPERTIES), "Set", &(DEVICE, "Blocked", Variant::from(blocked)))
            .await
            .map(|_| ())
    }

    pub async fn discovery(&self, adapter: &str, on: bool) -> zbus::Result<()> {
        if on {
            let mut filter: HashMap<&str, Variant<'_>> = HashMap::new();
            filter.insert("Transport", Variant::from("le"));
            filter.insert("DuplicateData", Variant::from(true));
            self.conn.call_method(Some(BLUEZ), adapter, Some(ADAPTER), "SetDiscoveryFilter", &(filter,)).await?;
            self.conn.call_method(Some(BLUEZ), adapter, Some(ADAPTER), "StartDiscovery", &()).await?;
        } else {
            self.conn.call_method(Some(BLUEZ), adapter, Some(ADAPTER), "StopDiscovery", &()).await?;
        }
        Ok(())
    }

    pub fn connection(&self) -> &Connection {
        &self.conn
    }

    /// Serves and registers an advertisement; it stays until `stop_advert`.
    pub async fn start_advert(&self, adapter: &str, ad: Advertisement) -> zbus::Result<String> {
        let path = format!("/dev/nikarh/bthandoff/adv{}", ADVERTS.fetch_add(1, Ordering::Relaxed));
        self.conn.object_server().at(path.as_str(), ad).await?;
        let path_obj = zbus::ObjectPath::try_from(path.as_str())?;
        let registered = self
            .conn
            .call_method(
                Some(BLUEZ),
                adapter,
                Some("org.bluez.LEAdvertisingManager1"),
                "RegisterAdvertisement",
                &(&path_obj, HashMap::<&str, Variant<'_>>::new()),
            )
            .await;
        if let Err(e) = registered {
            let _ = self.conn.object_server().remove::<Advertisement, _>(path.as_str()).await;
            return Err(e);
        }
        Ok(path)
    }

    pub async fn stop_advert(&self, adapter: &str, path: &str) {
        if let Ok(path_obj) = zbus::ObjectPath::try_from(path) {
            let _ = self
                .conn
                .call_method(
                    Some(BLUEZ),
                    adapter,
                    Some("org.bluez.LEAdvertisingManager1"),
                    "UnregisterAdvertisement",
                    &(&path_obj,),
                )
                .await;
        }
        let _ = self.conn.object_server().remove::<Advertisement, _>(path).await;
    }

    /// Sends `data` as a non-connectable BLE advertisement for `secs` seconds.
    pub async fn advertise(&self, adapter: &str, data: Vec<u8>, secs: u64) -> zbus::Result<()> {
        let ad = Advertisement { connectable: false, manufacturer: Some(data), service_data: None };
        let path = self.start_advert(adapter, ad).await?;
        tokio::time::sleep(Duration::from_secs(secs)).await;
        self.stop_advert(adapter, &path).await;
        Ok(())
    }

    /// Registers a GATT application whose object tree (with an object manager) is served at `root`.
    pub async fn register_gatt(&self, adapter: &str, root: &str) -> zbus::Result<()> {
        let root = zbus::ObjectPath::try_from(root)?;
        self.conn
            .call_method(
                Some(BLUEZ),
                adapter,
                Some("org.bluez.GattManager1"),
                "RegisterApplication",
                &(&root, HashMap::<&str, Variant<'_>>::new()),
            )
            .await
            .map(|_| ())
    }

    pub async fn unregister_gatt(&self, adapter: &str, root: &str) {
        if let Ok(root) = zbus::ObjectPath::try_from(root) {
            let _ = self
                .conn
                .call_method(Some(BLUEZ), adapter, Some("org.bluez.GattManager1"), "UnregisterApplication", &(&root,))
                .await;
        }
    }

    /// Follows devices connecting and disconnecting, and BLE advertisements with our company id.
    pub async fn watch(&self, tx: mpsc::Sender<Event>) -> zbus::Result<()> {
        let changed = MatchRule::builder()
            .msg_type(MessageType::Signal)
            .sender(BLUEZ)
            .interface(PROPERTIES)
            .member("PropertiesChanged")
            .build()?;
        let added = MatchRule::builder()
            .msg_type(MessageType::Signal)
            .sender(BLUEZ)
            .interface(OBJECT_MANAGER)
            .member("InterfacesAdded")
            .build()?;
        let mut changed = MessageStream::for_match_rule(changed, &self.conn, None).await?;
        let removed = MatchRule::builder()
            .msg_type(MessageType::Signal)
            .sender(BLUEZ)
            .interface(OBJECT_MANAGER)
            .member("InterfacesRemoved")
            .build()?;
        let mut added = MessageStream::for_match_rule(added, &self.conn, None).await?;
        let mut removed = MessageStream::for_match_rule(removed, &self.conn, None).await?;
        loop {
            tokio::select! {
                Some(Ok(msg)) = changed.next() => {
                    let Some(path) = msg.header().path().map(|p| p.as_str().to_owned()) else { continue };
                    let Ok((iface, props, _)) = msg.body().deserialize::<(String, Props, Vec<String>)>() else {
                        continue;
                    };
                    if iface == DEVICE {
                        Self::device_props(&tx, path, &props).await;
                    }
                }
                Some(Ok(msg)) = added.next() => {
                    let Ok((path, ifaces)) = msg.body().deserialize::<(OwnedObjectPath, HashMap<String, Props>)>()
                    else {
                        continue;
                    };
                    if let Some(props) = ifaces.get(DEVICE) {
                        Self::device_props(&tx, path.as_str().to_owned(), props).await;
                    }
                }
                Some(Ok(msg)) = removed.next() => {
                    let Ok((path, ifaces)) = msg.body().deserialize::<(OwnedObjectPath, Vec<String>)>() else {
                        continue;
                    };
                    if ifaces.iter().any(|i| i == ADAPTER) {
                        let _ = tx.send(Event::AdapterGone(path.as_str().to_owned())).await;
                    }
                }
                else => return Ok(()),
            }
        }
    }

    async fn device_props(tx: &mpsc::Sender<Event>, path: String, props: &Props) {
        if let Some(data) = get::<HashMap<u16, OwnedVariant>>(props, "ManufacturerData")
            && let Some(v) = data.get(&COMPANY).and_then(|v| v.try_clone().ok())
            && let Ok(bytes) = Vec::<u8>::try_from(v)
        {
            let _ = tx.send(Event::Advert(bytes)).await;
        }
        if let Some(connected) = get::<bool>(props, "Connected") {
            let _ = tx.send(Event::Connected { path, connected }).await;
        }
    }
}
