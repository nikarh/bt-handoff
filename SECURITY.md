# Security

bt-handoff lets hosts that share a household key move Bluetooth devices between them, over BLE advertisements, UDP on
the local network and an optional public relay. Anyone else nearby, on the same network or reading the relay must not
be able to do anything with it. These are security issues:

- moving, disconnecting or holding back someone's device without their household key: a forged frame accepted, an old
  one replayed and acted on, a frame of one household accepted by another;
- learning the household key, or which devices a household owns or where they are, from what the hosts send (BLE,
  the network, the relay, the QR codes);
- reading or changing what goes through the relay, or getting a host to act on a relay message it didn't verify;
- a crash, hang, unbounded memory or CPU use, or any memory unsafety caused by what arrives from the network or over
  Bluetooth, on Linux or Android;
- getting the app or the daemon to do more than move the household's own paired devices: run commands, touch files,
  use the root helper of the Android app for anything else, or have other apps on the phone drive it;
- the release files not being what this repository built (see [docs/releasing.md](docs/releasing.md)).

What a host that has the household key does is not a vulnerability: every host of a household is trusted with its
devices. Neither is a device that someone nearby can pair with or connect to by Bluetooth's own means.

Please report issues privately, through
[GitHub's vulnerability reporting](https://github.com/nikarh/bt-handoff/security/advisories/new), not in a public
issue.
