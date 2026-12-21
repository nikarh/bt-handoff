# Protocol

Every host (a Linux machine, an Android phone) runs one agent. Agents tell each other which Bluetooth devices they
hold, and a host that wants a device sends a claim; the host that holds it lets go. Nothing moves unless someone asks
for it on the host that takes it.

## Key and identities

All of one person's hosts share a **household key**: 32 random bytes, written as unpadded base64url. Everything below
is derived from it with HMAC-SHA256 (`H(k, m)`):

| Name | Value |
|---|---|
| frame key | `H(key, "bt-handoff frame v1")` |
| device id | `H(key, "bt-handoff device v1" ‖ MAC)[0..4]`, MAC as upper-case ASCII `AA:BB:CC:DD:EE:FF` |
| relay topic | `"bth-" ‖ hex(H(key, "bt-handoff topic v1")[0..12])` |

A host's **sender id** is 4 random bytes chosen once, at install, and kept. Devices are named by their device id, so a
frame doesn't show which devices someone owns; each host recognises the ids of the devices paired with it.

## Frame

The same bytes on every transport:

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | magic `0xB7` |
| 1 | 1 | `version << 4 \| type`, version 1 |
| 2 | 4 | sender id |
| 6 | 4 | time, unix seconds, big endian |
| 10 | 1 | sequence number, per sender, wrapping |
| 11 | 4 | device id (zeros when the type has no device) |
| 15 | n | payload (HELLO only) |
| 15+n | 8 | tag: `H(frame key, bytes 0 .. 15+n)[0..8]` |

Types:

| Type | Name | Device | Meaning |
|---|---|---|---|
| 1 | CLAIM | yes | the sender is taking the device; whoever holds it lets go |
| 2 | RELEASED | yes | the sender no longer holds the device (gave it away, or it disconnected) |
| 3 | WHERE | yes, or zeros for all | who holds this device? |
| 4 | HELD | yes | the sender holds the device (on connecting, and in reply to WHERE) |
| 5 | HELLO | zeros | payload: the sender's display name, UTF-8, at most 32 bytes |

A receiver drops a frame when the tag is wrong, the version is not 1, the sender is itself, the time is more than
60 s away from its clock, or it has already seen the same (sender, time, sequence) — the same frame arrives on
several transports.

## Transports

A frame is sent on every transport at once; whichever arrives first counts.

- **BLE**: legacy, non-connectable, non-scannable advertisement with manufacturer data, company `0xFFFF`, data = the
  frame. Sent for 3 s. HELLO is not sent over BLE (too long for a legacy advertisement). Receivers scan with a
  filter on company `0xFFFF` and first byte `0xB7`.
- **Local network**: UDP to the IPv4 multicast group `239.255.43.17`, port `47417`, TTL 1; datagram = the frame.
- **Relay** (optional): an [ntfy](https://ntfy.sh)-compatible server. Send: `POST {relay}/{topic}` with the frame as
  unpadded base64url in the body. Receive: `GET {relay}/{topic}/json` streams JSON lines; those with
  `"event":"message"` carry the frame in `"message"`.

## Behaviour

**Holding.** When a device connects to a host (for whatever reason), the host sends HELD. When it disconnects
without a claim, the host sends RELEASED. On WHERE for a device it holds (or for all), it replies HELD.

**Taking (on the host where the user asks).** Send CLAIM. If another host is known to hold the device, wait for its
RELEASED, at most 3 s; otherwise go on at once. Connect the device, retrying up to 4 times, 2 s apart (the other host
may still be letting go). On success send HELD.

**Giving away (on the host that holds it).** On CLAIM for a device it holds, from another host: disconnect the
device, send RELEASED, show "<device> moved to <host>". Then refuse the device's own reconnects — it usually pages
the last host it was connected to — until HELD for it arrives from another host, or 60 s pass.

**Names.** HELLO is sent on start; in reply to frames from a sender whose name isn't known; and in reply to a
HELLO that brings a new or changed name, so a host that starts later learns the names of those already running. At
most once a minute per sender, over the local network and the relay. Names are remembered, so a host known once is named even
when only BLE reaches it.

**Picker.** Lists the devices paired on this host. When it opens, the host sends WHERE (zeros) and shows each device
as here, on <host>, or free.

## Test vectors

Key `AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8` (bytes 0..31):

| | |
|---|---|
| frame key | `80cf99c60a888e0bde69239a6d3e847917082844a7114918fb95c28b518320b8` |
| device id of `80:99:E7:1B:AF:A4` | `75c79a85` |
| relay topic | `bth-aa9ef2cff5890a96e01579e9` |
| CLAIM, sender `11223344`, time 1700000000, seq 7, that device | `b711112233446553f1000775c79a8511cbe0a2c79433fa` |
| the same CLAIM as relay text | `txERIjNEZVPxAAd1x5qFEcvgoseUM_o` |
| HELLO, sender `11223344`, time 1700000000, seq 8, name `laptop` | `b715112233446553f10008000000006c6170746f70153b3c6c48e7bac3` |
