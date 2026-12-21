# bt-handoff

Move a Bluetooth device — headphones, a speaker, a gamepad, a keyboard — between your own Linux machines and Android
phones with one tap on the one that should have it. The host that holds the device lets go of it, and keeps it from
coming back by itself, without you touching that host.

Nothing moves on its own: a device only moves when you ask for it on the host that takes it.

## How it works

Every host runs a small agent. When you take a device, your host sends a signed **claim**; the host that holds the
device disconnects it, answers that it let go, and refuses the device's own attempts to reconnect to it until another
host has it. Your host then connects.

The claim goes out on three channels at once, so it gets through wherever you are:

| Situation | Channel |
|---|---|
| Hosts on different networks, both online | a relay (any [ntfy](https://ntfy.sh)-compatible server), optional |
| Same network, with or without internet | UDP multicast on the local network |
| No network at all (a plane) | a BLE advertisement: the device is near both hosts, so they are near each other |

Frames are authenticated with a key all your hosts share, and name devices by an id derived from that key, so others
on the network or nearby can neither move your devices nor see which ones you own. See
[docs/protocol.md](docs/protocol.md).

## Linux

No root: BlueZ lets the session user do everything needed over D-Bus.

```sh
mise run linux:install        # builds, installs ~/.local/bin/bt-handoff, enables the systemd user service
bt-handoff init               # first host: writes ~/.config/bt-handoff/config.toml with a new key
bt-handoff join               # or join: shows a QR code; scan it with the app on a phone that has the key
bt-handoff pair               # shows this household's key as a QR code, for a new phone to scan
```

See [docs/pairing.md](docs/pairing.md) for how a QR code carries the key.

```sh
bt-handoff list               # each paired audio and input device: here, on <host>, or not connected
bt-handoff take xm4           # move it here (address, name, or part of the name)
bt-handoff menu               # the same, picked in rofi — bind it to a key
bt-handoff name "Work laptop" # rename this host; the others learn it at once
```

`~/.config/bt-handoff/config.toml`:

| Key | Meaning |
|---|---|
| `name` | this host's name as other hosts show it (default: the hostname) |
| `key` / `key_file` | the household key (32 bytes, base64url); exactly one of the two |
| `relay` | an ntfy-compatible server, e.g. the free public `https://ntfy.sh`; frames go through it encrypted, and only when a host wasn't heard otherwise lately; empty = off |
| `relay_always` | send every frame through the relay too (default `false`) |
| `ble_scan` | `auto` (listen while a device is connected here, and briefly after `list`/`take`), `always`, `never` |
| `ignore` | addresses of paired devices to leave alone |
| `peers` | hosts to send to directly where multicast doesn't reach, by address or name |
| `tailscale` | also send directly to the online hosts of the tailnet (default `true`; needs the `tailscale` command) |

Hosts find each other over BLE, by multicast on the local network, and directly: to the `peers`, to the tailnet, and
to every address a host was heard from on any network in the last 30 days.

## Android

See [android/](android/). Without root the app moves headphones and speakers (A2DP and hands-free); with root it also
moves gamepads and keyboards (HID) and refuses reconnects properly. What each level can do, as measured on real
hardware, is in [docs/feasibility.md](docs/feasibility.md).

## License

MIT OR Apache-2.0.
