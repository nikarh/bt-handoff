"""A simulated BlueZ on the VM's system bus: one adapter and a few paired devices that connect when asked.

A VM has no Bluetooth, so this stands in for bluetoothd. Everything that talks to it is real: the bt-handoff daemon,
Quickshell's Bluetooth service, the panel. It answers only what those two ask: the object manager, Adapter1,
Device1, Battery1, and LEAdvertisingManager1 / GattManager1 that accept and do nothing (no radio, no adverts).
The same devices, by address, are in the phone app's simulated Bluetooth (android/.../bt/Simulated.kt).

bluez.py [address of a device connected at the start]...
"""

import asyncio, sys

from dbus_next import BusType, PropertyAccess, Variant
from dbus_next.aio import MessageBus
from dbus_next.service import ServiceInterface, dbus_property, method, signal

ADAPTER = "/org/bluez/hci0"
DEVICES = [
    # address, name, icon, class of device, battery
    ("4C:87:5D:1A:2B:3C", "WH-1000XM5", "audio-headphones", 0x240404, 80),
    ("F8:5C:7D:4E:5F:60", "JBL Flip 6", "audio-card", 0x240414, 60),
    ("3C:28:6D:7E:8F:90", "Pixel Buds Pro 2", "audio-headphones", 0x240404, 70),
    ("9C:AA:1B:2C:3D:4E", "Xbox Wireless Controller", "input-gaming", 0x000508, None),
]
A2DP_SINK = "0000110b-0000-1000-8000-00805f9b34fb"
HID = "00001124-0000-1000-8000-00805f9b34fb"
CONNECT_S, DISCONNECT_S = 1.2, 0.3

objects = {}  # path → {interface name: ServiceInterface}


def props(iface):
    """An interface's properties as GetManagedObjects gives them"""
    out = {}
    for p in ServiceInterface._get_properties(iface):
        if p.disabled:
            continue
        out[p.name] = Variant(p.signature, getattr(iface, p.prop_getter.__name__))
    return out


class ObjectManager(ServiceInterface):
    def __init__(self):
        super().__init__("org.freedesktop.DBus.ObjectManager")

    @method()
    def GetManagedObjects(self) -> "a{oa{sa{sv}}}":
        return {path: {name: props(i) for name, i in ifaces.items()} for path, ifaces in objects.items()}

    @signal()
    def InterfacesAdded(self, path, ifaces) -> "oa{sa{sv}}":
        return [path, ifaces]

    @signal()
    def InterfacesRemoved(self, path, names) -> "oas":
        return [path, names]


class Adapter(ServiceInterface):
    def __init__(self):
        super().__init__("org.bluez.Adapter1")
        self.powered, self.discovering = True, False

    @dbus_property(access=PropertyAccess.READ)
    def Address(self) -> "s":
        return "D0:AB:D5:11:22:33"

    @dbus_property(access=PropertyAccess.READ)
    def AddressType(self) -> "s":
        return "public"

    @dbus_property(access=PropertyAccess.READ)
    def Name(self) -> "s":
        return "laptop"

    @dbus_property()
    def Alias(self) -> "s":
        return "laptop"

    @Alias.setter
    def Alias(self, v: "s"):
        pass

    @dbus_property(access=PropertyAccess.READ)
    def Class(self) -> "u":
        return 0x6C010C

    @dbus_property()
    def Powered(self) -> "b":
        return self.powered

    @Powered.setter
    def Powered(self, v: "b"):
        self.powered = v
        self.emit_properties_changed({"Powered": v})

    @dbus_property(access=PropertyAccess.READ)
    def PowerState(self) -> "s":
        return "on" if self.powered else "off"

    @dbus_property()
    def Discoverable(self) -> "b":
        return False

    @Discoverable.setter
    def Discoverable(self, v: "b"):
        pass

    @dbus_property()
    def Pairable(self) -> "b":
        return True

    @Pairable.setter
    def Pairable(self, v: "b"):
        pass

    @dbus_property()
    def DiscoverableTimeout(self) -> "u":
        return 180

    @DiscoverableTimeout.setter
    def DiscoverableTimeout(self, v: "u"):
        pass

    @dbus_property()
    def PairableTimeout(self) -> "u":
        return 0

    @PairableTimeout.setter
    def PairableTimeout(self, v: "u"):
        pass

    @dbus_property(access=PropertyAccess.READ)
    def Discovering(self) -> "b":
        return self.discovering

    @dbus_property(access=PropertyAccess.READ)
    def UUIDs(self) -> "as":
        return []

    @dbus_property(access=PropertyAccess.READ)
    def Modalias(self) -> "s":
        return "usb:v1D6Bp0246d0548"

    @dbus_property(access=PropertyAccess.READ)
    def Roles(self) -> "as":
        return ["central", "peripheral"]

    def _discovering(self, on):
        if self.discovering != on:
            self.discovering = on
            self.emit_properties_changed({"Discovering": on})

    @method()
    def StartDiscovery(self):
        self._discovering(True)

    @method()
    def StopDiscovery(self):
        self._discovering(False)

    @method()
    def SetDiscoveryFilter(self, filter: "a{sv}"):
        pass

    @method()
    def GetDiscoveryFilters(self) -> "as":
        return ["UUIDs", "RSSI", "Pathloss", "Transport", "DuplicateData", "Discoverable", "Pattern"]

    @method()
    def RemoveDevice(self, device: "o"):
        pass


class Advertising(ServiceInterface):
    def __init__(self):
        super().__init__("org.bluez.LEAdvertisingManager1")

    @method()
    def RegisterAdvertisement(self, advertisement: "o", options: "a{sv}"):
        pass

    @method()
    def UnregisterAdvertisement(self, advertisement: "o"):
        pass

    @dbus_property(access=PropertyAccess.READ)
    def ActiveInstances(self) -> "y":
        return 0

    @dbus_property(access=PropertyAccess.READ)
    def SupportedInstances(self) -> "y":
        return 4

    @dbus_property(access=PropertyAccess.READ)
    def SupportedIncludes(self) -> "as":
        return ["tx-power", "appearance", "local-name"]


class Gatt(ServiceInterface):
    def __init__(self):
        super().__init__("org.bluez.GattManager1")

    @method()
    def RegisterApplication(self, application: "o", options: "a{sv}"):
        pass

    @method()
    def UnregisterApplication(self, application: "o"):
        pass


class Battery(ServiceInterface):
    def __init__(self, percentage):
        super().__init__("org.bluez.Battery1")
        self.percentage = percentage

    @dbus_property(access=PropertyAccess.READ)
    def Percentage(self) -> "y":
        return self.percentage

    @dbus_property(access=PropertyAccess.READ)
    def Source(self) -> "s":
        return "HFP"


class Device(ServiceInterface):
    def __init__(self, bus, path, address, name, icon, cls, battery, connected):
        super().__init__("org.bluez.Device1")
        self.bus, self.path = bus, path
        self.address, self.label, self.icon, self.cls = address, name, icon, cls
        self.battery = Battery(battery) if battery is not None else None
        self.connected, self.blocked, self.trusted = connected, False, True
        self.busy = None

    @dbus_property(access=PropertyAccess.READ)
    def Address(self) -> "s":
        return self.address

    @dbus_property(access=PropertyAccess.READ)
    def AddressType(self) -> "s":
        return "public"

    @dbus_property(access=PropertyAccess.READ)
    def Name(self) -> "s":
        return self.label

    @dbus_property()
    def Alias(self) -> "s":
        return self.label

    @Alias.setter
    def Alias(self, v: "s"):
        pass

    @dbus_property(access=PropertyAccess.READ)
    def Icon(self) -> "s":
        return self.icon

    @dbus_property(access=PropertyAccess.READ)
    def Class(self) -> "u":
        return self.cls

    @dbus_property(access=PropertyAccess.READ)
    def Appearance(self) -> "q":
        return 0

    @dbus_property(access=PropertyAccess.READ)
    def UUIDs(self) -> "as":
        return [HID] if self.icon.startswith("input") else [A2DP_SINK]

    @dbus_property(access=PropertyAccess.READ)
    def Paired(self) -> "b":
        return True

    @dbus_property(access=PropertyAccess.READ)
    def Bonded(self) -> "b":
        return True

    @dbus_property(access=PropertyAccess.READ)
    def Connected(self) -> "b":
        return self.connected

    @dbus_property(access=PropertyAccess.READ)
    def ServicesResolved(self) -> "b":
        return self.connected

    @dbus_property()
    def Trusted(self) -> "b":
        return self.trusted

    @Trusted.setter
    def Trusted(self, v: "b"):
        self.trusted = v
        self.emit_properties_changed({"Trusted": v})

    @dbus_property()
    def Blocked(self) -> "b":
        return self.blocked

    @Blocked.setter
    def Blocked(self, v: "b"):
        self.blocked = v
        self.emit_properties_changed({"Blocked": v})

    @dbus_property()
    def WakeAllowed(self) -> "b":
        return False

    @WakeAllowed.setter
    def WakeAllowed(self, v: "b"):
        pass

    @dbus_property(access=PropertyAccess.READ)
    def LegacyPairing(self) -> "b":
        return False

    @dbus_property(access=PropertyAccess.READ)
    def Adapter(self) -> "o":
        return ADAPTER

    def set_connected(self, on):
        if self.connected == on:
            return
        self.connected = on
        self.emit_properties_changed({"Connected": on, "ServicesResolved": on})
        if self.battery:
            manager = objects["/"]["org.freedesktop.DBus.ObjectManager"]
            if on:
                self.bus.export(self.path, self.battery)
                objects[self.path]["org.bluez.Battery1"] = self.battery
                manager.InterfacesAdded(self.path, {"org.bluez.Battery1": props(self.battery)})
            else:
                self.bus.unexport(self.path, self.battery)
                objects[self.path].pop("org.bluez.Battery1", None)
                manager.InterfacesRemoved(self.path, ["org.bluez.Battery1"])
        print(f"{self.label}: {'connected' if on else 'disconnected'}", flush=True)

    @method()
    async def Connect(self):
        if self.blocked:
            raise_failed("Blocked")
        if not self.connected:
            await asyncio.sleep(CONNECT_S)
            self.set_connected(True)

    @method()
    async def Disconnect(self):
        if self.connected:
            await asyncio.sleep(DISCONNECT_S)
            self.set_connected(False)

    @method()
    async def ConnectProfile(self, uuid: "s"):
        await self.Connect()

    @method()
    async def DisconnectProfile(self, uuid: "s"):
        await self.Disconnect()

    @method()
    def Pair(self):
        pass

    @method()
    def CancelPairing(self):
        pass


def raise_failed(why):
    from dbus_next import DBusError

    raise DBusError("org.bluez.Error.Failed", why)


async def main():
    connected = {a.upper() for a in sys.argv[1:]}
    bus = await MessageBus(bus_type=BusType.SYSTEM).connect()
    manager = ObjectManager()
    bus.export("/", manager)
    objects["/"] = {"org.freedesktop.DBus.ObjectManager": manager}
    adapter = {i.name: i for i in (Adapter(), Advertising(), Gatt())}
    for i in adapter.values():
        bus.export(ADAPTER, i)
    objects[ADAPTER] = adapter
    for address, name, icon, cls, battery in DEVICES:
        path = f"{ADAPTER}/dev_{address.replace(':', '_')}"
        d = Device(bus, path, address, name, icon, cls, battery, address in connected)
        bus.export(path, d)
        objects[path] = {"org.bluez.Device1": d}
        if d.connected and d.battery:
            bus.export(path, d.battery)
            objects[path]["org.bluez.Battery1"] = d.battery
    await bus.request_name("org.bluez")
    print("bluez: ready", flush=True)
    await asyncio.get_running_loop().create_future()


asyncio.run(main())
