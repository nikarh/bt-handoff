# Feasibility

What each kind of process may do to another Bluetooth device, as found by the probe (`probe/`).

## Linux (BlueZ 5.88)

BlueZ's D-Bus policy lets any local user call it, so all of this works as an ordinary user, no root:

| Action | How | Result |
|---|---|---|
| List paired devices and their state | `ObjectManager.GetManagedObjects` | works |
| Connect / disconnect a device (all profiles) | `Device1.Connect` / `Disconnect` | not yet tried on a real device |
| Refuse every connection from a device, pairing kept | `Device1.Blocked = true` | works; pairing and bond kept after unblocking |
| Send a BLE advertisement | `LEAdvertisingManager1.RegisterAdvertisement` | registers; not yet seen by another device |
| Receive BLE advertisements | `Adapter1.StartDiscovery` with an LE filter | runs; not yet seen another device's |

## Android 15 (LineageOS 15 on a OnePlus 8T, and the API 35 emulator)

Tried on an address no device has, so nothing changed; "passes" means the service took the call and refused it only
for that reason.

| Action | Ordinary app | Shell user (adb, Shizuku) or root |
|---|---|---|
| List bonded devices, connected devices per profile | yes (`BLUETOOTH_CONNECT`) | yes |
| A2DP `connect`, `disconnect` (hidden API) | passes | yes |
| Hands-free `connect` (hidden API) | phone: needs `MODIFY_PHONE_STATE` (emulator: passes) | yes |
| Hands-free `disconnect` (hidden API) | passes | yes |
| HID host `connect`, `disconnect` (gamepads, keyboards) | needs `BLUETOOTH_PRIVILEGED` | yes |
| `BluetoothDevice.connect()` / `disconnect()` (every profile) | needs `MODIFY_PHONE_STATE` / `BLUETOOTH_PRIVILEGED` | yes |
| `getConnectionPolicy` / `setConnectionPolicy` (refuse auto-reconnect) | needs `BLUETOOTH_PRIVILEGED` | yes |
| BLE advertising, extended advertising (1650 bytes) | yes (`BLUETOOTH_ADVERTISE`) | yes |

An ordinary app can't move a headset whole (hands-free needs `MODIFY_PHONE_STATE` on the phone) and can't refuse
reconnects, so Android needs a helper running as the shell user (Shizuku, or started over adb) or as root. Both are
the same code: a process started through `app_process`, like `probe/android/.../Main.java`.

## BLE between the phone and the laptop

Legacy advertisement, manufacturer data (company 0xFFFF, 8 bytes), ordinary permissions on both sides, the app with
`neverForLocation`:

| Direction | Received |
|---|---|
| Phone advertises, laptop scans | yes, 13 packets in 6 s |
| Laptop advertises, phone scans, screen on | yes, first within 1.6 s of the scan's start |
| Laptop advertises, phone scans, screen off | yes, 3 packets in 8 s (Android scans at low duty with the screen off) |

## Still to check

- Per device: whether it accepts a connection the host starts, how many hosts it remembers, and whether refusing it
  on one host makes it go to the other.
- Wireless debugging drops while the phone's screen is off, so the probe's screen-off test runs its timing on the
  phone itself.
