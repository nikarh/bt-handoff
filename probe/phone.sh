#!/usr/bin/env bash
# The feasibility probe on a real phone (adb over USB or Wireless debugging) together with this machine's Bluetooth.
# Writes everything to target/probe-<time>.txt. Changes nothing on the phone except installing the probe app and, for
# the length of one test, allowing hidden APIs (settings global hidden_api_policy, restored on exit).
set -uo pipefail
cd "$(dirname "$0")/.."
mkdir -p target
out=target/probe-$(date +%F-%H%M%S).txt
linux=probe/linux/probe.py
sdk=${ANDROID_HOME:?run through mise}
jar=probe/android/out/probe.jar
apk=probe/android/out/probe.apk
[[ -f $jar && -f $apk ]] || probe/android/build.sh

bt_was=$(adb shell settings get global bluetooth_on | tr -d '\r')
restore() { adb shell settings delete global hidden_api_policy > /dev/null 2>&1; }
cleanup() {
  restore
  [[ $bt_was == 0 ]] && adb shell svc bluetooth disable > /dev/null 2>&1
}
trap cleanup EXIT

# Waits until adb reaches the phone again (Wireless debugging drops while the screen is off).
reachable() {
  for _ in $(seq 1 30); do
    timeout 5 adb shell true 2> /dev/null && return 0
    adb connect "${ANDROID_SERIAL:-}" > /dev/null 2>&1
    sleep 2
  done
  echo "phone unreachable over adb"
  return 1
}

shell() { adb shell CLASSPATH=/data/local/tmp/probe.jar app_process / bthandoff.probe.Main "$@"; }
app() {
  adb shell am force-stop bthandoff.probe
  adb logcat -c
  adb shell am start -W -n bthandoff.probe/.ProbeActivity --es args "'$*'" > /dev/null
  for _ in $(seq 1 60); do
    adb logcat -d -s BtHandoffProbe:I | grep -q '# done' && break
    sleep 0.5
  done
  adb logcat -d -s BtHandoffProbe:I -v raw | grep -v '^-----'
}

{
  echo "== phone"
  adb shell 'echo "android $(getprop ro.build.version.release) sdk $(getprop ro.build.version.sdk) $(getprop ro.product.manufacturer) $(getprop ro.product.model) $(getprop ro.build.display.id)"; echo "su: $(command -v su || echo none)"'
  adb shell dumpsys package com.android.shell | grep -E 'BLUETOOTH_PRIVILEGED: granted' | head -1
  if [[ $bt_was == 0 ]]; then
    echo "bluetooth was off: on for the probe, off again after"
    adb shell svc bluetooth enable
    sleep 4
  fi
  adb push -q "$jar" /data/local/tmp/probe.jar
  echo; echo "== shell: info"; shell info
  echo; echo "== shell: perms"; shell perms
  adb install -r -g "$apk" > /dev/null
  echo; echo "== app: perms, hidden APIs allowed by default policy"; app perms
  adb shell settings put global hidden_api_policy 1
  echo; echo "== app: perms, all hidden APIs allowed"; app perms
  restore
  echo; echo "== BLE phone -> laptop (app advertises, laptop scans)"
  "$linux" scan 10 & sleep 1; app adv 6; wait
  echo; echo "== BLE laptop -> phone (laptop advertises, app scans)"
  app scan 10 & sleep 2; "$linux" adv 6; wait
  echo; echo "== BLE laptop -> phone with the screen off"
  # adb can't reach the phone while it sleeps: the phone turns its own screen off and on, the log is read after.
  adb shell am force-stop bthandoff.probe
  adb logcat -c
  adb shell am start -W -n bthandoff.probe/.ProbeActivity --es args "'scan 22'" > /dev/null
  adb shell 'nohup sh -c "sleep 2; input keyevent KEYCODE_SLEEP; sleep 18; input keyevent KEYCODE_WAKEUP" > /dev/null 2>&1 &'
  sleep 8
  "$linux" adv 8
  sleep 10
  reachable && adb logcat -d -s BtHandoffProbe:I -v raw | grep -v '^-----'
} 2>&1 | tee "$out"
echo "written to $out"
