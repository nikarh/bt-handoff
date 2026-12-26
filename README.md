# bt-handoff

Move a Bluetooth device (headphones, a speaker, a gamepad, a mouse) between your own Linux computers and Android
phones with one tap on the one that should have it. The host that has the device lets it go, and keeps it from
reconnecting on its own, without you touching that host.

Nothing moves by itself: a device moves only when you ask for it on the host that takes it.

<img src="docs/media/handoff.webp" width="900" alt="A phone and a laptop side by side. The headphones play on the phone. On the laptop, a click on the Bluetooth icon in Waybar opens the Quickshell Bluetooth panel, and Connect takes them: the phone lets go, the laptop connects and shows a notification. On the phone, the notifications pulled down show that the headphones moved to the laptop; a tap on BT handoff's notification opens its picker, and a tap on the headphones brings them back, which the laptop's notification confirms.">

<sub>Recorded with [demo/](demo/): a Linux VM (sway, Waybar) and an Android emulator on one virtual network. Neither
has a Bluetooth radio, so both simulate the same paired devices; the daemon, the app, the panel and the notifications
are the real ones.</sub>

- [How it works](#how-it-works)
- [Install](#install): [Linux](#linux), [Android](#android), [Obtainium](#obtainium-and-obtainx), [verify downloads](#verify-downloads)
- [How hosts talk to each other](#how-hosts-talk-to-each-other): [the relay](#the-relay), [UDP port 47417 and your firewall](#udp-port-47417-and-your-firewall)
- [Security](#security)
- [Quickshell](#quickshell)
- [Building](#building)

## How it works

Each host runs a small agent. When you take a device, your host sends a signed **claim**. The host that has the
device disconnects it, answers that it let go, and refuses the device's own attempts to reconnect to it until another
host has it. Your host then connects.

All your hosts share one secret, the **household key**. Every frame between them carries a tag made with it, and
devices are named by ids derived from it, so nobody else on the network or nearby can move your devices or tell which
ones you own. A new host gets the key from a QR code, without a network.

| What | Linux | Android, ordinary app | Android, with root (opt-in) |
|---|---|---|---|
| Headphones and speakers (A2DP, hands-free) | yes | yes | yes |
| Gamepads, mice (HID) | yes | no | yes |
| Keeps a released device from reconnecting | yes (BlueZ `Blocked`) | disconnects it again when it comes back | yes |

Keyboards are left alone: they aren't listed, moved or refused.

Linux needs no root: BlueZ lets the session user do all of it over D-Bus. On Android an ordinary app can connect and
disconnect audio devices only; root adds input devices and a proper refusal, and the app asks for su only once you
turn that on. What each level can do, measured on real phones, is in [docs/feasibility.md](docs/feasibility.md).

## Install

### Linux

Download the archive for your machine from the [latest release](https://github.com/nikarh/bt-handoff/releases/latest)
(`x86_64` or `aarch64`), then:

- `-gnu`: glibc 2.28 and newer, with TLS and encryption built in (rustls and ring);
- `-gnu-openssl`: glibc 2.35 and newer, with the system's OpenSSL 3 and its certificates instead, and smaller;
- `-musl`: a static binary that runs anywhere.

On Arch Linux, the package `bt-handoff` in [arch-repo](https://github.com/nikarh/arch-repo) is the OpenSSL build and
installs the systemd user unit; enable it with `systemctl --user enable --now bt-handoff.service`. Otherwise:

```sh
tar xf bt-handoff-x86_64-linux-gnu.tar.gz
install -Dm755 bt-handoff ~/.local/bin/bt-handoff
install -Dm644 bt-handoff.service ~/.config/systemd/user/bt-handoff.service
systemctl --user enable --now bt-handoff.service
```

Then put the host in a household. On your first host:

```sh
bt-handoff init               # writes ~/.config/bt-handoff/config.toml with a new key
bt-handoff pair               # shows the key as a QR code, for a phone to scan
```

On every other computer, a phone that is already in the household hands the key over:

```sh
bt-handoff join               # shows a join code: scan it in the app (Settings → Scan a code) or with the camera*
```

\* A camera app that opens app links brings the code to BT handoff, which asks before it acts on it. Not every camera
app does: LineageOS's opens web links only.

Day to day:

```sh
bt-handoff list               # each paired audio and input device: here, on <host>, or not connected
bt-handoff take xm5           # move it here (an address, a name, or part of the name)
bt-handoff menu               # the same, picked in rofi: bind it to a key
bt-handoff name "Work laptop" # rename this host; the others learn it at once
bt-handoff watch              # what the devices do, as JSON lines (for a desktop shell)
```

A device that moves here or away shows a desktop notification (`notify-send`).

`~/.config/bt-handoff/config.toml`:

| Key | Meaning |
|---|---|
| `name` | this host's name as the other hosts show it (default: the hostname) |
| `key` / `key_file` | the household key (32 bytes, unpadded base64url); exactly one of the two |
| `relay` | an ntfy-compatible server, for example the free public `https://ntfy.sh`; empty means off (the default). See [the relay](#the-relay) |
| `relay_always` | send every frame through the relay too, not only as the last resort (default `false`) |
| `peers` | hosts to send to directly, by address or name, where multicast doesn't reach |
| `tailscale` | also send directly to the online hosts of your tailnet (default `true`; needs the `tailscale` command, does nothing without it) |
| `ble_scan` | `auto` (listen while a device is connected here, and briefly after `list`/`take`), `always`, `never`. Listening keeps Bluetooth LE keyboards, mice and gamepads from reconnecting, so `auto` pauses it while a paired one is disconnected; claims then come over the network or the relay |
| `ignore` | addresses of paired devices to leave alone |

### Android

Install `bt-handoff.apk` from the [latest release](https://github.com/nikarh/bt-handoff/releases/latest) (Android 12
or newer), or through [Obtainium](#obtainium-and-obtainx). Open it, allow Bluetooth and notifications, then in
Settings either scan the QR code that `bt-handoff pair` shows, or generate a new key there and show it to your other
hosts.

<img src="docs/media/app.webp" width="420" alt="The app on a phone: the list of devices, WH-1000XM5 connected, JBL Flip 6 on the laptop, Pixel Buds Pro 2 not connected. A tap on JBL Flip 6 moves it here. Then the settings: this phone's name and root, the household key, the relay, updates; and the household key as a QR code for a new phone to scan.">

The main screen lists the devices this phone can move, connected first and then by how often you use them, each
saying where it is. Tap one to move it here. The app's notification, and a quick settings tile, Handoff, open the
same list over whatever you are doing.

The app runs as a foreground service with that notification, which Android doesn't stop. Some phones (OnePlus,
Xiaomi, Samsung and others; see [dontkillmyapp.com](https://dontkillmyapp.com)) stop background apps anyway unless
they are exempt from battery optimization: Settings → Status → Battery says which it is, and a tap asks for the
exemption.

The app can update itself: Settings → Updates → Version asks GitHub for the latest release, and a tap installs it.
Turn on "Check for updates" next to it, and the app asks once a day and shows a notification when there is a newer
release. The APK is downloaded and installed only if it is this app, signed with the same certificate, and newer; the
first time, Android asks you to allow installing apps from BT handoff. The daily check is off until you turn it on.

### Obtainium and ObtainX

[Obtainium](https://github.com/ImranR98/Obtainium) and its fork [ObtainX](https://github.com/bikram-agarwal/ObtainX)
install apps from their GitHub releases and keep them up to date. Add BT handoff by its repository's address: tap Add
App and paste

```
https://github.com/nikarh/bt-handoff
```

With Obtainium installed, the badge (on the phone) or the QR code (from a computer) opens that screen filled in:

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/nikarh/bt-handoff"><img src="docs/media/badge_obtainium.png" height="48" alt="Get it on Obtainium"></a>
<img src="docs/media/obtainium-qr.png" width="120" alt="A QR code of the same link">

Both follow releases only, never the `latest` pre-release that every commit to main updates, unless you turn on
"Include prereleases". Android itself refuses an update signed with another certificate, so check the first install
(below). ObtainX can also check each release's [provenance attestation](#verify-downloads): set GitHub Build
Verification to Enforce (it needs a GitHub token).

### Verify downloads

Release files are listed in `SHA256SUMS`, which is signed with the release key
`75E43ADFF50B72174D705E31DDE3924572B977F6` (ed25519, [docs/signing-key.asc](docs/signing-key.asc)), and every file
has a provenance attestation from the workflow that built it.

```sh
base=https://github.com/nikarh/bt-handoff/releases/latest/download
curl -fLO "$base/SHA256SUMS" -fLO "$base/SHA256SUMS.asc" -fLO "$base/bt-handoff-x86_64-linux-musl.tar.gz"
curl -fsSL https://raw.githubusercontent.com/nikarh/bt-handoff/main/docs/signing-key.asc | gpg --import
gpg --verify SHA256SUMS.asc SHA256SUMS
sha256sum --check --ignore-missing SHA256SUMS
gh attestation verify bt-handoff-x86_64-linux-musl.tar.gz --repo nikarh/bt-handoff
```

The app is signed with this certificate. Check it with `apksigner verify --print-certs bt-handoff.apk`, or with
[AppVerifier](https://github.com/soupslurpr/AppVerifier) on the phone (package `dev.nikarh.bthandoff`):

```
04:32:0D:D3:35:D2:DA:98:41:B0:67:22:C9:84:00:93:27:60:73:46:3F:FF:18:36:25:D6:96:A7:6D:4A:29:56
```

How releases are made: [docs/releasing.md](docs/releasing.md).

## How hosts talk to each other

A claim has to get through wherever you are: at home on one Wi-Fi, on two different networks, or on a plane with no
network at all. So every frame goes out on every channel the host has at once, and whichever arrives first counts.
Duplicates are dropped.

| Channel | Reaches | What others can see |
|---|---|---|
| **Bluetooth LE** advertisement, 3 s per frame | hosts within Bluetooth range; the device you move is next to you, so usually the host that has it is too | anyone nearby: that bt-handoff runs here, the sender's random id |
| **UDP multicast** to `239.255.43.17:47417`, TTL 1 | hosts on the same local network | the same, on that network |
| **UDP unicast** to port `47417` | hosts heard from before, on any local or VPN network; your `peers`; the online hosts of your tailnet | the same, on the way |
| **Relay** over HTTPS, optional and off by default | hosts on other networks, behind NAT, anywhere online | the relay's operator: your IP addresses, when messages go and how many; not what they say |

Hosts find each other without setup. Every frame sent to the multicast group also goes by unicast to each address a
frame of the household came from in the last 30 days (local, private and VPN ranges only, at most 32), to the
configured `peers`, and to the tailnet if there is one. A host that hears from an address sends to it too, so one
side knowing the other's address is enough. Nothing is sent to keep connections alive: frames go out only when
something happens (a device connects or disconnects, someone takes one, a host starts).

The frame format, every rule, and test vectors are in [docs/protocol.md](docs/protocol.md); pairing by QR code is in
[docs/pairing.md](docs/pairing.md).

### The relay

When two hosts are on different networks (the phone on mobile data, the laptop at home), only a relay connects them.
bt-handoff can use any [ntfy](https://ntfy.sh)-compatible server: the free public `https://ntfy.sh`, or your own.
It's off until you set `relay` (Linux) or Settings → Relay (Android).

It's the last resort. A frame goes through the relay only when some host you know wasn't heard over Bluetooth or the
local network in the last 10 minutes, or when no host is known yet; and a claim that got no answer within 0.7 s on the
other channels goes through it again. With `relay_always` every frame goes there as well.

What the relay sees and what it can do:

- **Content: nothing.** Each frame is encrypted with AES-256-GCM under a key derived from the household key, with a
  fresh random nonce, and the frame inside is signed as on every other channel.
- **Metadata: yes.** The relay sees the topic (`bth-` and 24 hex digits, derived from the key: the same for all your
  hosts, and it doesn't change), the IP addresses of your hosts while they are subscribed, and when messages go and
  how long they are (about 70 bytes for a claim).
- **Storage: asked not to.** Messages are posted with `Cache: no` and `Firebase: no`, so ntfy.sh neither keeps them
  for later subscribers nor passes them to Firebase. A server you don't run could ignore that; it would still hold
  only ciphertext.
- **Tampering: no.** A changed, made-up or replayed message fails to decrypt, or fails the frame's own checks (tag,
  clock, replay filter). A relay can drop or delay messages, which only takes that channel away.

Run your own server (ntfy is a single binary) if you'd rather nobody else saw even the metadata.

### UDP port 47417 and your firewall

Sending needs nothing. To *receive* frames over the network, a host has to accept UDP on port 47417. On a desktop
whose firewall drops incoming traffic, nothing from the network arrives until you allow it; the host then hears only
Bluetooth and the relay, which still works when the hosts are next to each other, a little slower.

Allow it from local, private and VPN ranges only, rate-limited. With nftables, in your `input` chain:

```nft
udp dport 47417 ip saddr { 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 169.254.0.0/16, 100.64.0.0/10 } limit rate 200/second burst 50 packets accept comment "bt-handoff"
```

With firewalld, for your home zone only: `firewall-cmd --permanent --zone=home --add-port=47417/udp` and
`firewall-cmd --reload`. With ufw: `ufw allow from 192.168.0.0/16 to any port 47417 proto udp`. On Android nothing is
in the way.

Why this is safe to open, in short (details under [Security](#security)): the listener reads at most 200 datagrams a
second; a datagram without a valid tag from the household key is dropped after one HMAC, without an answer or any
other effect; nothing in a frame is read as text to interpret, a path or a command; and the daemon is a memory-safe
Rust program without `unsafe` code, running as your user.

## Security

**What it protects.** Only hosts that have the household key can move your devices, learn which devices you own, or
read what goes through the relay. The key leaves your hosts only in the QR code you show.

**How.**

- **Every frame is authenticated** with an HMAC-SHA256 tag (8 bytes of it) under a key derived from the household
  key, checked in constant time on Linux and Android alike. A frame with a wrong tag is dropped before anything else
  looks at it.
- **No replays.** A frame carries its sender's clock: one more than 60 s off is dropped, and so is one already seen
  (same sender, time and sequence number). A recorded claim can't be played back later.
- **Device ids, not addresses.** A frame names a device by 4 bytes derived from the key and the device's address. An
  observer can't tell which devices you have, only that some device moved.
- **Bounded work for strangers.** The network listener reads at most 200 datagrams a second and drops the rest.
  Replies go only to authenticated frames, and names are answered at most once a minute per host. A host sends
  directly only to addresses that an authenticated new frame came from, in local, private or VPN ranges, at most 32,
  so a replayed or spoofed frame can't point it at other addresses.
- **The relay gets only ciphertext** (AES-256-GCM, with a key of its own), as above.
- **Pairing.** The key's QR code is the key itself: whoever scans it is in. A join code holds only a one-time secret;
  the phone that scans it sends the key over Bluetooth LE encrypted with a stream derived from that secret and
  tagged, and the new host takes it only if the tag matches.
- **Updates.** The app installs an update only when asked, and only an APK of this app, signed with the same
  certificate and of a later version; Android checks the certificate again.
- **Least privilege.** On Linux it runs as your user and talks to BlueZ over D-Bus, without root. On Android it is
  an ordinary app; root only if you turn it on. The app's data is left out of Android backups.
- **Memory safety.** The daemon is Rust with `unsafe_code = "deny"`, the app is Kotlin. Frame parsing has a test
  that feeds it garbage of every length up to 600 bytes, and it never panics.

**What it doesn't hide, and its limits.**

- Anyone in Bluetooth range or on your network can see that bt-handoff runs there, each host's random 4-byte sender
  id (it stays the same, so a host can be recognized while it sends), and when frames go. They can't map device ids
  back to devices, or forge anything.
- A flood of junk at port 47417 can crowd out real frames on that channel, since the listener takes only 200 a
  second. A claim then gets through over Bluetooth or the relay.
- One key for all hosts: a stolen or compromised host can move your devices until you make a new key
  (`bt-handoff init` on one host, then pair the others again). No single host can be shut out.
- The key is stored as plain text: in `~/.config/bt-handoff/config.toml` (mode 600) on Linux, where whatever runs as
  your user can read it, and in the app's private storage on Android.
- Your hosts' clocks have to agree within a minute, or frames between them are dropped.
- Besides your hosts and the relay, the app talks to one server: GitHub, for the latest release, when you tap
  Settings → Updates → Version, and once a day if you turn on "Check for updates". GitHub sees your address and the
  app's version.

Report a vulnerability privately through
[GitHub's security advisories](https://github.com/nikarh/bt-handoff/security/advisories/new); see
[SECURITY.md](SECURITY.md).

## Quickshell

[examples/quickshell/](examples/quickshell/) is a Bluetooth panel for [Quickshell](https://quickshell.org) that knows
about bt-handoff: each paired device says where it is ("on Pixel 9"), Connect takes it from there, and a Handoff
section shows the QR codes that add a phone or join a household, with this computer's name. It runs `bt-handoff
watch` for live state, and `take`, `pair --json`, `join --json` and `name` for the rest, so the same can be done in
any shell or bar that runs commands.

```sh
quickshell -p examples/quickshell                              # start it
quickshell -p examples/quickshell ipc call bluetooth toggle    # open or close it: bind this to a key or a bar icon
```

In the animation, Waybar's Bluetooth icon opens it:

```jsonc
"bluetooth": {
  "on-click": "quickshell -p /path/to/examples/quickshell ipc call bluetooth toggle"
}
```

It needs a Nerd Font for its icons. Take what you like into your own shell.

## Building

The tools come from [mise](https://mise.jdx.dev) (`mise install`).

```sh
mise run linux:build          # linux/target/release/bt-handoff
mise run linux:install        # builds, installs into ~/.local/bin, enables the systemd user service
mise run android:sdk          # the pinned Android SDK, into .android-sdk
mise run android:install      # a debug build, onto the phone on adb
mise run ci                   # every check
```

[docs/testing.md](docs/testing.md) is how to test by hand with real hosts and devices; [demo/](demo/) records the
animation above.

## License

MIT OR Apache-2.0.
