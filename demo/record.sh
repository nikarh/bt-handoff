#!/bin/sh
# Records the animations of the README from real runs: demo/record.sh [scene]... (handoff, app; both by default)
#
# A Linux VM (sway, Waybar, the Quickshell panel of examples/quickshell, the bt-handoff daemon) and an Android
# emulator (the app, a debug build) on one virtual network, in a container. Neither has Bluetooth, so both simulate
# the same few paired devices (guest/bluez.py, android/.../bt/Simulated.kt); everything else is what ships. The
# animations land in demo/out/; copy them to docs/media/ once they look right. Needs KVM, podman, and the Android SDK
# with the emulator (mise run android:sdk android:emulator-sdk).
set -e
cd "$(dirname "$0")/.."
mise run linux:build > /dev/null
(cd android && ./gradlew -q :app:assembleDebug)
podman build --network=host --security-opt label=disable -t bt-handoff-demo demo
mkdir -p docs/media demo/out
exec podman run --rm --security-opt label=disable --device /dev/kvm --device /dev/dri/renderD128 \
	-v "$PWD":/src:ro -v "$PWD/.android-sdk":/sdk:ro -v bt-handoff-demo-cache:/cache -v "$PWD/demo/out":/out \
	${VNC_DEBUG:+-e VNC_DEBUG=1} bt-handoff-demo bash /src/demo/container.sh "$@"
