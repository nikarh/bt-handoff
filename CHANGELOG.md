# Changelog

All notable changes to this project are documented in this file. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), versions follow [Semantic Versioning](https://semver.org).

## [0.2.2] - 2026-12-26

### Features

- **android:** Open codes scanned with a camera app (#17) by @nikarh in #17

### Fixes

- Leave keyboards alone, and don't scan while an LE input device is reconnecting (#16) by @nikarh in #16

## [0.2.1] - 2026-12-23

### Features

- **android:** Settings → Start by itself (#12) by @nikarh in #12

### Fixes

- **android:** The device lists open at the top, not scrolled down (#14) by @nikarh in #14

## [0.2.0] - 2026-12-21

### Features

- Android updates, Obtainium docs, demo with Waybar and the phone's notification (#5) by @nikarh in #5
- **android:** The daily update check is off until turned on (#6) by @nikarh in #6
- **linux:** An OpenSSL build, and a release binary 40% smaller (#8) by @nikarh in #8

### Fixes

- **linux:** The terminal QR code is black on white on any terminal (#10) by @nikarh in #10

## [0.1.0] - 2026-12-21

### Features

- **probe:** Bluetooth feasibility probe for Linux and Android by @nikarh
- **android:** Protocol frames and the agent's behaviour, with the test vectors by @nikarh
- **linux:** The bt-handoff daemon and CLI by @nikarh
- **android:** The app: service, transports, Bluetooth control tiers, tile, picker and settings by @nikarh
- **linux:** Pair and join with QR codes by @nikarh
- **linux:** Watch stream, JSON QR codes and a notification on taking, for the desktop shell by @nikarh
- **android:** QR pairing both ways, and root only when turned on by @nikarh
- Host names over BLE in NAME parts, and every HELLO answered (once a minute), so hosts that meet only over Bluetooth know each other's names by @nikarh
- **android:** Host names over BLE as NAME parts, and every HELLO answered once a minute by @nikarh
- **linux:** Send directly to hosts heard before, to configured peers and to the tailnet; bt-handoff name renames this host; the daemon restarts when the adapter goes away by @nikarh
- The relay gets frames encrypted (AES-256-GCM) and only as the last resort: for hosts not heard over BLE or the network lately, and for a claim nobody answered otherwise by @nikarh
- **android:** A device list on the main screen, settings redesigned, only devices this phone can move by @nikarh
- **android:** Send on the local network by unicast too, to every address a household frame came from by @nikarh
- **android:** The relay gets frames encrypted, and only as the last resort by @nikarh
- **linux:** Bt-handoff --version, with BT_HANDOFF_VERSION_SUFFIX for the builds of main by @nikarh
- **android:** Simulated Bluetooth devices in debug builds, for recordings on an emulator by @nikarh

### Fixes

- **android:** Mask the household key, say when there is nothing to move, log frames by @nikarh
- **android:** The root helper waits 2 s, not 4, for profiles the phone doesn't have by @nikarh
- **linux:** No colour codes in the log when it isn't a terminal (the journal) by @nikarh
- **android:** Don't crash when the service restarts by @nikarh
- **android:** A free device says "Not connected", so every row reads the same; docs: a claim with no known holder waits 1 s by @nikarh
- **android:** A tap on the row moves the device; no "Move here" button or check mark repeating the status, so names have the width by @nikarh
- **linux:** Harden the network listener: constant-time tag check, at most 200 datagrams a second looked at, direct sends only to local addresses first heard in a new frame, at most 32 by @nikarh
- Record a host's address before answering its frame, only from new frames and local addresses; Android: the same hardening as Linux (at most 200 datagrams a second, 32 peers), the system's own Bluetooth icons, no footer line unless something is off by @nikarh

### Documentation

- **probe:** Results from a real phone; phone.sh survives the screen going off by @nikarh
- **probe:** An ordinary Android app connects and disconnects A2DP on a bonded headset by @nikarh
- Protocol for claims between hosts, with test vectors by @nikarh
- **protocol:** Reply HELLO to a new or changed name, so later hosts learn earlier ones by @nikarh
- README by @nikarh
- How to test by hand, with real hosts and devices by @nikarh
- **testing:** The phone's notification text as the app shows it by @nikarh
- Adding a host with a QR code, both ways, with test vectors by @nikarh
- **testing:** The phone's setup and checks as the redesigned app shows them by @nikarh
- Security policy, how releases are made and verified, the release keys' public parts, the changelog by @nikarh
- The Quickshell Bluetooth panel as a standalone example by @nikarh
- Record the README's animation from real runs in a Linux VM and an Android emulator by @nikarh
- **readme:** Install, how hosts talk to each other, the relay, the firewall, security, verifying downloads, the animation by @nikarh

[0.2.2]: https://github.com/nikarh/bt-handoff/compare/v0.2.1..v0.2.2
[0.2.1]: https://github.com/nikarh/bt-handoff/compare/v0.2.0..v0.2.1
[0.2.0]: https://github.com/nikarh/bt-handoff/compare/v0.1.0..v0.2.0

<!-- generated by git-cliff -->
