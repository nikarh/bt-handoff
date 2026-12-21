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

## Android 15 (API 35, emulator)

| Action | Ordinary app | Shell user (adb, Shizuku) |
|---|---|---|
| List bonded devices, connected devices per profile | yes (`BLUETOOTH_CONNECT`) | yes |
| A2DP / hands-free `connect`, `disconnect` (hidden API) | passes the permission check; refused only because the test address has no such profile | yes |
| HID host `connect`, `disconnect` (gamepads, keyboards) | `SecurityException`: needs `BLUETOOTH_PRIVILEGED` | yes |
| `BluetoothDevice.connect()` / `disconnect()` (every profile) | `SecurityException`: needs `BLUETOOTH_PRIVILEGED` | yes |
| `getConnectionPolicy` / `setConnectionPolicy` (refuse auto-reconnect) | `SecurityException`: needs `BLUETOOTH_PRIVILEGED` | yes |
| BLE advertising, extended advertising | yes (`BLUETOOTH_ADVERTISE`) | yes |

The shell user holds `BLUETOOTH_PRIVILEGED`, so a helper running as shell (Shizuku, or adb) or as root can do all
of it. An ordinary app reaches the A2DP and hands-free calls only through hidden APIs, which a newer Android may close.

## Still to check on a real phone (`probe/phone.sh`)

- The same table on the phone's Android version.
- BLE between the phone and the laptop both ways, and with the phone's screen off.
- Per device: whether it accepts a connection the host starts, and how many hosts it remembers.
