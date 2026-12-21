#!/usr/bin/env python3
"""What an unprivileged Linux user can do to other Bluetooth devices through BlueZ over D-Bus.

  probe.py info                      paired devices and their state
  probe.py block MAC on|off          refuse (or allow again) every connection from a device, pairing kept
  probe.py connect|disconnect MAC    the whole device (every profile)
  probe.py adv [SECONDS]             a BLE advertisement: company 0xFFFF, payload "BTHO" + 4 bytes of time
  probe.py scan [SECONDS]            print every BLE advertisement with that payload
"""

import struct
import sys
import time

import dbus
import dbus.mainloop.glib
import dbus.service
from gi.repository import GLib

BLUEZ = "org.bluez"
TEST_COMPANY = 0xFFFF
MAGIC = b"BTHO"

dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
bus = dbus.SystemBus()


def objects():
    om = dbus.Interface(bus.get_object(BLUEZ, "/"), "org.freedesktop.DBus.ObjectManager")
    return om.GetManagedObjects()


def adapter_path():
    for path, ifaces in objects().items():
        if "org.bluez.Adapter1" in ifaces:
            return path
    sys.exit("no Bluetooth adapter")


def device_path(mac):
    return f"{adapter_path()}/dev_{mac.upper().replace(':', '_')}"


def props(path):
    return dbus.Interface(bus.get_object(BLUEZ, path), "org.freedesktop.DBus.Properties")


def info():
    for path, ifaces in sorted(objects().items()):
        d = ifaces.get("org.bluez.Device1")
        if not d or not d.get("Paired"):
            continue
        print(f"{d['Address']} {str(d.get('Alias', '')):32} icon={d.get('Icon', '-'):16} "
              f"connected={bool(d['Connected'])} trusted={bool(d['Trusted'])} blocked={bool(d['Blocked'])}")


def block(mac, on):
    path = device_path(mac)
    props(path).Set("org.bluez.Device1", "Blocked", dbus.Boolean(on))
    d = props(path).GetAll("org.bluez.Device1")
    print(f"{mac} blocked={bool(d['Blocked'])} paired={bool(d['Paired'])} bonded={bool(d.get('Bonded'))}")


def connect(mac, on):
    dev = dbus.Interface(bus.get_object(BLUEZ, device_path(mac)), "org.bluez.Device1")
    t0 = time.monotonic()
    try:
        dev.Connect(timeout=30) if on else dev.Disconnect(timeout=30)
        print(f"{'connect' if on else 'disconnect'}: ok in {time.monotonic() - t0:.2f}s")
    except dbus.DBusException as e:
        print(f"{'connect' if on else 'disconnect'}: {e.get_dbus_name()}: {e.get_dbus_message()} "
              f"after {time.monotonic() - t0:.2f}s")


class Advertisement(dbus.service.Object):
    PATH = "/bthandoff/probe/adv0"

    def __init__(self, payload):
        super().__init__(bus, self.PATH)
        self.payload = payload

    @dbus.service.method("org.freedesktop.DBus.Properties", in_signature="s", out_signature="a{sv}")
    def GetAll(self, interface):
        return {
            "Type": "broadcast",
            "ManufacturerData": dbus.Dictionary(
                {dbus.UInt16(TEST_COMPANY): dbus.Array(self.payload, signature="y")}, signature="qv"),
        }

    @dbus.service.method("org.bluez.LEAdvertisement1")
    def Release(self):
        pass


def adv(seconds):
    payload = MAGIC + struct.pack(">I", int(time.time()))
    ad = Advertisement(payload)
    manager = dbus.Interface(bus.get_object(BLUEZ, adapter_path()), "org.bluez.LEAdvertisingManager1")
    loop = GLib.MainLoop()

    def registered():
        print(f"adv started payload={payload.hex()}")

    def failed(e):
        print(f"adv failed: {e.get_dbus_name()}: {e.get_dbus_message()}")
        loop.quit()

    manager.RegisterAdvertisement(ad, {}, reply_handler=registered, error_handler=failed)
    GLib.timeout_add_seconds(seconds, loop.quit)
    loop.run()
    try:
        manager.UnregisterAdvertisement(ad)
    except dbus.DBusException:
        pass
    print(f"adv stopped after {seconds}s")


def scan(seconds):
    path = adapter_path()
    adapter = dbus.Interface(bus.get_object(BLUEZ, path), "org.bluez.Adapter1")
    t0 = time.monotonic()

    def check(dev_path, changed):
        data = changed.get("ManufacturerData")
        if not data or TEST_COMPANY not in data:
            return
        payload = bytes(data[TEST_COMPANY])
        if payload.startswith(MAGIC):
            rssi = changed.get("RSSI", "?")
            print(f"scan +{(time.monotonic() - t0) * 1000:.0f}ms from {dev_path.rsplit('/', 1)[-1]} "
                  f"rssi={rssi} data={payload.hex()}", flush=True)

    bus.add_signal_receiver(
        lambda p, ifaces: check(p, ifaces.get("org.bluez.Device1", {})),
        dbus_interface="org.freedesktop.DBus.ObjectManager", signal_name="InterfacesAdded")
    bus.add_signal_receiver(
        lambda iface, changed, _inv, path=None: iface == "org.bluez.Device1" and check(path, changed),
        dbus_interface="org.freedesktop.DBus.Properties", signal_name="PropertiesChanged", path_keyword="path")
    adapter.SetDiscoveryFilter({"Transport": "le", "DuplicateData": dbus.Boolean(True)})
    adapter.StartDiscovery()
    print(f"scan started for {seconds}s", flush=True)
    loop = GLib.MainLoop()
    GLib.timeout_add_seconds(seconds, loop.quit)
    loop.run()
    adapter.StopDiscovery()
    print("scan stopped")


def main():
    a = sys.argv[1:] or ["info"]
    cmd = a[0]
    if cmd == "info":
        info()
    elif cmd == "block":
        block(a[1], a[2] == "on")
    elif cmd in ("connect", "disconnect"):
        connect(a[1], cmd == "connect")
    elif cmd == "adv":
        adv(int(a[1]) if len(a) > 1 else 10)
    elif cmd == "scan":
        scan(int(a[1]) if len(a) > 1 else 10)
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()
