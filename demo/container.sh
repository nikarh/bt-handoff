#!/bin/bash
# Runs in the container, started by record.sh: makes the VM's disk, starts the Android emulator with the app, plays
# each scene with the VM while host.py films both screens, and composes the animations into /out
set -e -o pipefail
DEMO=/src/demo
CACHE=/cache  # kept between runs: the disk and the emulator's AVD
export ANDROID_SDK_ROOT=/sdk ANDROID_HOME=/sdk ANDROID_AVD_HOME=$CACHE/avd
ADB=/sdk/platform-tools/adb
SERIAL=emulator-5554
APP=dev.nikarh.bthandoff

scenes=("$@")
[ ${#scenes[@]} -gt 0 ] || scenes=(handoff app)

quietly() {
	"$@" > /tmp/build.log 2>&1 || { tail -n 60 /tmp/build.log; exit 1; }
}

echo "Making the disk"
install -m755 /src/linux/target/release/bt-handoff /usr/local/bin/bt-handoff
mkdir -p /usr/share/backgrounds && python3 $DEMO/guest/wallpaper.py /usr/share/backgrounds/demo.png 1024 640
cat > /etc/systemd/system/demo.service <<-EOF
	[Unit]
	After=multi-user.target dbus.service systemd-networkd.service
	[Service]
	ExecStartPre=/usr/bin/mkdir -p /opt/demo /opt/panel
	ExecStartPre=/usr/bin/mount -t 9p -o trans=virtio,version=9p2000.L,ro demo /opt/demo
	ExecStartPre=/usr/bin/mount -t 9p -o trans=virtio,version=9p2000.L,ro panel /opt/panel
	ExecStart=/usr/bin/python3 -u /opt/demo/main.py
	StandardOutput=file:/dev/ttyS0
	StandardError=file:/dev/ttyS0
	[Install]
	WantedBy=multi-user.target
EOF
systemctl enable -q demo
# The scenes, the simulated BlueZ and the panel come from the checkout through 9p: the disk changes only with what's
# installed
stamp=$(cat /usr/local/bin/bt-handoff /usr/share/backgrounds/demo.png $DEMO/container.sh <(pacman -Q) | sha256sum)
if [ ! -f $CACHE/root.img ] || [ "$(cat $CACHE/root.stamp 2> /dev/null)" != "$stamp" ]; then
	rm -rf /vm/root && mkdir -p /vm/root/{dev,proc,sys,run,tmp}
	tar -C / --one-file-system --exclude=./vm --exclude=./cache --exclude=./src --exclude=./sdk --exclude=./out \
		--exclude=./proc --exclude=./sys --exclude=./dev --exclude=./run --exclude=./tmp --exclude=./var/cache/pacman \
		-cf - . | tar -C /vm/root -xf -
	echo laptop > /vm/root/etc/hostname
	chmod 1777 /vm/root/tmp
	rm -f $CACHE/root.img
	quietly mkfs.ext4 -q -d /vm/root $CACHE/root.img 8G
	rm -rf /vm/root
	echo "$stamp" > $CACHE/root.stamp
fi

echo "Starting the phone"
AVD=pixel
if [ ! -f "$ANDROID_AVD_HOME/$AVD.ini" ]; then
	mkdir -p "$ANDROID_AVD_HOME/$AVD.avd"
	printf '%s\n' "avd.ini.encoding=UTF-8" "path=$ANDROID_AVD_HOME/$AVD.avd" "target=android-35" > "$ANDROID_AVD_HOME/$AVD.ini"
	printf '%s\n' \
		"image.sysdir.1=system-images/android-35/google_apis_playstore/x86_64/" "abi.type=x86_64" \
		"hw.cpu.arch=x86_64" "tag.id=google_apis_playstore" "PlayStore.enabled=true" "hw.lcd.width=1080" "hw.lcd.height=2400" "hw.lcd.density=420" \
		"hw.ramSize=3072" "disk.dataPartition.size=4G" "hw.keyboard=yes" "hw.gpu.enabled=yes" \
		"hw.device.name=pixel_9" "showDeviceFrame=no" \
		> "$ANDROID_AVD_HOME/$AVD.avd/config.ini"
fi
# adb's key kept with the AVD: the image is a user build, which trusts only the key it saw on its first start
mkdir -p $CACHE/android && ln -sfn $CACHE/android /root/.android
$ADB start-server > /dev/null 2>&1
# Already running when the container is kept for more runs; otherwise what an earlier container left locked is free
if ! grep -q "^$SERIAL" < <($ADB devices); then
	find "$ANDROID_AVD_HOME/$AVD.avd" -name '*.lock' -prune -exec rm -rf {} +
	setsid -f /sdk/emulator/emulator -avd $AVD -port 5554 -no-window -no-audio \
		-no-boot-anim -gpu swiftshader_indirect -grpc 8554 -no-snapshot -camera-back none -camera-front none \
		> /tmp/emulator.log 2>&1
fi
$ADB -s $SERIAL wait-for-device
until [ "$($ADB -s $SERIAL shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ]; do
	sleep 1
done
phone() { $ADB -s $SERIAL "$@"; }
# Taps the element showing this text, found in the accessibility tree
tap_text() {
	phone shell uiautomator dump /sdcard/ui.xml > /dev/null
	local b
	b=$(phone shell cat /sdcard/ui.xml | grep -o "text=\"$1\"[^>]*bounds=\"[^\"]*\"" | head -1 | grep -oE '[0-9]+' | tail -4 | tr '\n' ' ')
	read -r x0 y0 x1 y1 <<< "$b"
	phone shell input tap $(((x0 + x1) / 2)) $(((y0 + y1) / 2))
}
# The laptop's wallpaper on the phone too, set as a user would (the image is a user build, adb can't be root): once
python3 $DEMO/guest/wallpaper.py /tmp/phone-wallpaper.png 1080 2400
wallpaper=$(sha256sum < /tmp/phone-wallpaper.png | cut -d' ' -f1)
if [ "$(cat "$ANDROID_AVD_HOME/$AVD.avd/wallpaper" 2> /dev/null)" != "$wallpaper" ]; then
	phone push /tmp/phone-wallpaper.png /sdcard/Pictures/wallpaper.png > /dev/null
	phone shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/wallpaper.png > /dev/null
	sleep 2
	id=$(phone shell content query --uri content://media/external/images/media --projection _id:_display_name |
		sed -nE 's/.*_id=([0-9]+), _display_name=wallpaper.png.*/\1/p' | tail -1)
	phone shell am start -a android.service.wallpaper.CROP_AND_SET_WALLPAPER --grant-read-uri-permission -t image/png \
		-d "content://media/external/images/media/$id" \
		-n com.google.android.apps.wallpaper/com.android.wallpaper.picker.StandalonePreviewActivity > /dev/null
	sleep 4
	tap_text "Set wallpaper"
	sleep 2
	tap_text "Set"
	sleep 3
	echo "$wallpaper" > "$ANDROID_AVD_HOME/$AVD.avd/wallpaper"
fi
# The launcher bounces its icons to hint at the app drawer until it has been opened once
phone shell input keyevent KEYCODE_HOME
sleep 1
phone shell input swipe 540 1900 540 700 250
sleep 1.5
phone shell input keyevent KEYCODE_HOME
# Only the app's notifications in the shade and no dots on the icons: none for adb or open Wi-Fi networks, and what
# the system and Google Play posted since it started snoozed for a day
phone shell settings put global adb_notify 0
phone shell settings put global wifi_networks_available_notification_on 0
phone shell settings put secure notification_badging 0
for key in $(phone shell dumpsys notification --noredact | sed -nE 's/^\s+NotificationRecord\(.* key=([^:]+): .*/\1/p' | grep -v "|$APP|"); do
	phone shell "cmd notification snooze --for 86400000 '$key'" > /dev/null 2>&1 || true
done
phone install -r -g /src/android/app/build/outputs/apk/debug/app-debug.apk > /dev/null
phone shell cmd uimode night yes
# No touch dots of Android's own: compose.py draws the finger where host.py tapped
phone shell settings put system show_touches 0
phone shell settings put global window_animation_scale 1
phone shell cmd notification set_dnd off
# One network on the phone, the emulator's own (the status bar shows it as Wi-Fi): with its virtual Wi-Fi on too, both
# in 10.0.2.0/24, the frames forwarded to it don't arrive
phone shell cmd wifi set-wifi-enabled disabled
phone shell settings put global sysui_demo_allowed 1
demo() { phone shell am broadcast -a com.android.systemui.demo -e command "$@" > /dev/null; }
# The text size (density), and a tidy status bar: 9:41, Wi-Fi, a full battery, the app's notification icons
look() {
	if [ "$(phone shell wm density | tail -1 | tr -dc 0-9)" != "$1" ]; then
		phone shell wm density "$1"
		sleep 4 # the system UI starts again with it, and would forget the status bar
	fi
	demo exit # what an earlier run told it is forgotten
	demo enter
	demo clock -e hhmm 0941
	demo battery -e level 100 -e plugged false
	demo network -e wifi show -e level 4 -e fully true
	demo status -e bluetooth hide -e location hide -e alarm hide -e volume hide -e mute hide -e speakerphone hide \
		-e tty hide -e eri hide -e sync hide -e zen hide
}
phone emu redir add udp:47501:47417 > /dev/null

# For working on the scenes: the phone set up and left running, no recording
[ "${scenes[0]}" != setup ] || exit 0
failed=0
for scene in "${scenes[@]}"; do
	printf '\n## %s\n' "$scene"
	key=$(head -c 32 /dev/urandom | base64 -w0 | tr '+/' '-_' | tr -d '=')
	# Larger text next to the laptop, where the phone is shown small; as most phones have it when shown alone
	if [ "$scene" = app ]; then look 480; else look 560; fi
	# The phone starts afresh in each scene: the household, its name, and the headphones connected to it
	phone shell am force-stop $APP
	phone shell pm clear $APP > /dev/null
	for p in POST_NOTIFICATIONS BLUETOOTH_CONNECT BLUETOOTH_SCAN BLUETOOTH_ADVERTISE; do
		phone shell pm grant $APP android.permission.$p
	done
	phone shell "run-as $APP sh -c 'mkdir -p shared_prefs && cat > shared_prefs/settings.xml'" <<-EOF
		<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
		<map>
		    <string name="key">$key</string>
		    <string name="name">Pixel 9</string>
		    <string name="simulate">4C:87:5D:1A:2B:3C</string>
		</map>
	EOF
	# The phone's frames reach the laptop through 10.0.2.2 (host.py). It would learn that address from the laptop's
	# frames, but through the emulator's port forwarding they come from 127.0.0.1
	phone shell "run-as $APP sh -c 'cat > shared_prefs/peers.xml'" <<-EOF
		<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
		<map>
		    <long name="10.0.2.2" value="$(date +%s)" />
		</map>
	EOF
	vm=/vm/$scene
	rm -rf "$vm" "$CACHE/work/$scene" && mkdir -p "$vm" "$CACHE/work/$scene" && : > "$vm/serial"
	timeout -k 5 300 qemu-system-x86_64 -machine q35 -enable-kvm -cpu host -smp 4 -m 4G -nodefaults -no-reboot \
		-kernel /usr/lib/modules/*/vmlinuz -initrd /boot/initrd-vm \
		-append "root=/dev/vda rw console=ttyS0 quiet loglevel=3 fbcon=map:9 demo=$scene key=$key" \
		-drive file=$CACHE/root.img,if=virtio,format=raw,snapshot=on \
		-virtfs local,path=$DEMO/guest,mount_tag=demo,security_model=none,readonly=on \
		-virtfs local,path=/src/examples/quickshell,mount_tag=panel,security_model=none,readonly=on \
		-netdev user,id=net,hostfwd=udp:127.0.0.1:47502-:47417 -device virtio-net-pci,netdev=net \
		-device virtio-gpu-gl-pci,id=gpu,max_outputs=1,xres=2048,yres=1280 \
		-display egl-headless,rendernode=/dev/dri/renderD128 \
		-device virtio-keyboard-pci -serial "file:$vm/serial" -vnc "unix:$vm/vnc0,id=vnc0,display=gpu,head=0" \
		-monitor "unix:$vm/monitor,server,nowait" 2> "$vm/qemu" &
	python3 $DEMO/host.py "$vm" "$CACHE/work/$scene" 2048 1280 || failed=1
	wait %?qemu 2> /dev/null || true
	[ $failed = 1 ] || python3 $DEMO/compose.py $CACHE/work "$scene" "/out/$scene.webp" || failed=1
done
exit $failed
