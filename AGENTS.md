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
- `demo/record.sh [scene]...` records the README's animations (`handoff`, `app`) in a Linux VM and an Android
  emulator (simulated Bluetooth on both: `demo/guest/bluez.py`, the app's `bt/Simulated.kt`, debug builds only).
  Record again after a visible change to the panel, the app's device list, picker, settings or notifications, then
  copy `demo/out/*.webp` into `docs/media/`. The emulator is the Google Play image (`mise run android:emulator-sdk`), a
  user build: its AVD and adb key live in the podman volume `bt-handoff-demo-cache`; delete `avd/pixel.*` there to
  start it afresh. Taps on the phone go to fixed places (`guest/main.py`); after a layout change, run the scene once
  with `tap <text>` and take the places host.py prints. `demo/container.sh setup` leaves the phone running without
  recording, for working on a scene.

Use conventional commits.
