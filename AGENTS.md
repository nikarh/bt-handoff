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

- `examples/quickshell/` is a standalone copy of the Bluetooth panel in nikarh's dotfiles (bar-panels), without the
  dotfiles' codec switching and theme plumbing. A change to how the panel uses bt-handoff goes into both.
- `demo/record.sh` records the README's animation in a Linux VM and an Android emulator (simulated Bluetooth on both:
  `demo/guest/bluez.py`, the app's `bt/Simulated.kt`, debug builds only). Record again after a visible change to the
  panel, the app's device list or the notifications, then copy `demo/out/*.webp` into `docs/media/`.

Use conventional commits.
