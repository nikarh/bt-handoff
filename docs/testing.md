# Testing by hand

What can only be tried with real hosts and real devices. Each test says what to do and what should happen.

## Setup

**Laptop.** `mise run linux:install` builds the daemon, installs `~/.local/bin/bt-handoff` and starts the systemd
user service. `bt-handoff init` once (or `bt-handoff init --key KEY` to join an existing household). Its log:
`journalctl --user -u bt-handoff -f`; more detail with `systemctl --user edit bt-handoff` →
`Environment=RUST_LOG=bt_handoff=debug`.

**Phone.**

1. Install: with the phone on adb, `ANDROID_SERIAL=<ip:port> mise run android:install`; or copy
   `android/app/build/outputs/apk/debug/app-debug.apk` to the phone and open it.
2. Open BT handoff → **Allow** (Bluetooth access).
3. Settings (the gear) → **Name** to name the phone; **Household key** → paste the key from `bt-handoff key` (over
   adb: `adb shell input text "$(bt-handoff key)"` with the key field focused) → **Save**. Or **Scan a code** of
   `bt-handoff pair`.
4. Turn Bluetooth on. Pull down Quick Settings → edit → add the **Handoff** tile.

**Devices.** Each device to move must be paired with every host it moves between (`bluetoothctl` → `scan on`,
`pair <addr>`, `trust <addr>` on Linux; the phone's Bluetooth settings on Android). A device that remembers only one
host can't be moved this way.

## Tests

| # | Do | Expect |
|---|---|---|
| 1 | Headphones connected to the phone. On the laptop: `bt-handoff list` | the headphones show `on <phone name>` |
| 2 | Headphones connected to the laptop. On the phone: tile → picker | they show as on the laptop |
| 3 | Music playing on the phone. On the laptop: `bt-handoff take xm4` (or `bt-handoff menu`) | the phone shows "WH-1000XM4 moved to gravity-laptop"; the headphones play the laptop within ~10 s; `take` prints "is here" |
| 4 | Then: tile → picker → **Move here** on the phone | the reverse; a notification on the laptop |
| 5 | Right after 3 or 4: switch the headphones off and on | they end up on the host that took them, not the previous one |
| 6 | Wait 60 s after a move, then on the old host connect them by hand | it works (the refusal has expired) |
| 7 | Same as 3 and 4 with the JBL speaker | the same |
| 8 | **Bluetooth only**: Wi-Fi off on both (laptop: `nmcli radio wifi off`; phone: airplane mode, then Bluetooth back on). Repeat 3 and 4 | the same, a few seconds slower |
| 9 | **Different networks**: phone on mobile data, laptop on Wi-Fi, Bluetooth on both but the hosts in different rooms. Set the same relay on both (`relay = "https://ntfy.sh"` in the config, then `systemctl --user restart bt-handoff`; Settings → **Relay** on the phone). Repeat 3 and 4 | the same |
| 10 | Phone screen off and locked. Repeat 3 | the phone still lets go (slower over BLE alone with the screen off) |
| 11 | Gamepad connected to the laptop. On the phone: picker | without root it isn't listed (HID needs the root helper or, later, Shizuku); with **Use root** on and granted, it's listed as on the laptop |
| 12 | Gamepad on the laptop, `bt-handoff take` it on another Linux host | moves; pressing its home button doesn't bring it back to the first laptop for 60 s |

For test 9 with the hosts close together, BLE may answer first: that's fine, but to be sure the relay works, turn
Bluetooth scanning off on the laptop with `ble_scan = "never"`.

## When something goes wrong

Write the logs to files and say which test it was:

```sh
journalctl --user -u bt-handoff --since -15min > ~/bt-handoff-laptop.log 2>&1
adb logcat -d > ~/bt-handoff-phone.log 2>&1      # phone on adb
```
