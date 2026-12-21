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

restore() { adb shell settings delete global hidden_api_policy > /dev/null 2>&1; }
trap restore EXIT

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
  app scan 16 & sleep 3; adb shell input keyevent KEYCODE_SLEEP; sleep 3; "$linux" adv 6; wait
  adb shell input keyevent KEYCODE_WAKEUP
} 2>&1 | tee "$out"
echo "written to $out"
