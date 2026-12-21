# bt-handoff

Move a Bluetooth device (headphones, speakers, gamepads, keyboards) between your own Linux and Android devices with
one tap: the device that takes it sends a signed claim over BLE, the local network and an internet relay at once,
and the device that holds it lets go. Nothing moves on its own.

Feasibility findings are in `docs/feasibility.md`; the probe that produced them is in `probe/`.

- Linux needs no root: BlueZ over D-Bus as the session user. Root stays an option, never a requirement.
- Android: ordinary app where it suffices, a Shizuku (shell user) or root helper for what needs
  `BLUETOOTH_PRIVILEGED`.
- `mise run android:sdk` (or `android:emulator-sdk`) installs the SDK into `.android-sdk`; `mise run probe:android`
  builds the probe; `probe/phone.sh` runs it against a phone on adb.

Use conventional commits.
