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
| 15 | n | payload (HELLO and NAME only) |
| 15+n | 8 | tag: `H(frame key, bytes 0 .. 15+n)[0..8]` |

Types:

| Type | Name | Device | Meaning |
|---|---|---|---|
| 1 | CLAIM | yes | the sender is taking the device; whoever holds it lets go |
| 2 | RELEASED | yes | the sender no longer holds the device (gave it away, or it disconnected) |
| 3 | WHERE | yes, or zeros for all | who holds this device? |
| 4 | HELD | yes | the sender holds the device (on connecting, and in reply to WHERE) |
| 5 | HELLO | zeros | payload: the sender's display name, UTF-8, at most 32 bytes |
| 6 | NAME | a part | a part of the sender's name, for BLE: see below |

**NAME.** A HELLO doesn't fit a legacy BLE advertisement, so over BLE the name goes in parts of 7 bytes. The name is
first cut to 32 bytes on a character boundary; an empty name is one part with no bytes. For part `i` of `n` (at
most 5):

- device field: byte 0 = `i << 4 | (n - 1)`; bytes 1–3 = the part's first 3 bytes, zero-padded when it is shorter;
- payload: the rest of the part, 0–4 bytes;
- every part of one name has the same time, which ties them together, and its own sequence number.

A receiver collects parts by (sender, time) and drops what isn't complete after 30 s. When all `n` are in, the
name is their bytes in order, from bytes 1–3 of the device field and then the payload, with trailing zero bytes
removed. It counts as a HELLO from that sender.

A receiver drops a frame when the tag is wrong, the version is not 1, the sender is itself, the time is more than
60 s away from its clock, or it has already seen the same (sender, time, sequence) — the same frame arrives on
several transports.

## Transports

A frame is sent on every transport at once; whichever arrives first counts.

- **BLE**: legacy, non-connectable, non-scannable advertisement with manufacturer data, company `0xFFFF`, data = the
  frame (at most 27 bytes). Sent for 3 s. HELLO goes as its NAME parts instead, each its own advertisement, all at
  once. Receivers scan with a filter on company `0xFFFF` and first byte `0xB7`.
- **Local network**: UDP to the IPv4 multicast group `239.255.43.17`, port `47417`, TTL 1; datagram = the frame.
  Also by unicast to port `47417` of every address a frame of the household came from lately, of configured peers,
  and (where the host can list them) of the online hosts of its Tailscale tailnet: multicast doesn't always reach
  (a phone's hotspot may send it out on mobile data) and doesn't cross a VPN. A host that hears from an address this
  way sends to it too, so one side knowing the other's address is enough.
- **Relay** (optional, the last resort): an [ntfy](https://ntfy.sh)-compatible server, which only passes messages
  on, so it gets them encrypted. Relay key = `H(household key, "bt-handoff relay v1")`. Message = unpadded base64url
  of a random 12-byte nonce ‖ AES-256-GCM(relay key, nonce, no associated data, the frame) with its 16-byte tag.
  Send: `POST {relay}/{topic}` with the message as the body and the headers `Cache: no` and `Firebase: no` (not
  kept, not passed to Firebase). Receive: `GET {relay}/{topic}/json` streams JSON lines; those with
  `"event":"message"` carry the message in `"message"`.

  A frame goes through the relay only when some known host wasn't heard over BLE or the network in the last
  10 minutes, or no host is known yet (unless the host is set to use it always). A CLAIM that went without it and has
  no RELEASED after 0.7 s is sent through the relay as well, as a new frame.

## Behaviour

**Holding.** When a device connects to a host (for whatever reason), the host sends HELD. When it disconnects
without a claim, the host sends RELEASED. On WHERE for a device it holds (or for all), it replies HELD.

**Taking (on the host where the user asks).** Send CLAIM. If another host is known to hold the device, wait for its
RELEASED, at most 3 s; otherwise at most 1 s (a host not heard from may still answer, or the claim may need the
relay). Connect the device, retrying up to 4 times, 2 s apart (the other host
may still be letting go). On success send HELD.

**Giving away (on the host that holds it).** On CLAIM for a device it holds, from another host: disconnect the
device, send RELEASED, show "<device> moved to <host>". Then refuse the device's own reconnects — it usually pages
the last host it was connected to — until HELD for it arrives from another host, or 60 s pass.

**Names.** HELLO is sent on start and when the host's name changes; in reply to frames from a sender whose name
isn't known; and in reply to every HELLO (or complete NAME), as its sender may not know ours yet. Replies go at most
once a minute per sender. HELLO is sent on every transport, over BLE as NAME parts. Names are remembered.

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
| the same CLAIM as unpadded base64url | `txERIjNEZVPxAAd1x5qFEcvgoseUM_o` |
| relay key | `3e0d12cc10d7f4ff0e74f025208a1d4f0b023ba4d723ff766ce89e547755156a` |
| that CLAIM as a relay message, nonce twelve `0x42` | `QkJCQkJCQkJCQkJCrorVxZO1Fb2Ek542BYmMK96RqJkNK0_Xa7CfTCDCXnZDxB3fyw1Y` |
| HELLO, sender `11223344`, time 1700000000, seq 8, name `laptop` | `b715112233446553f10008000000006c6170746f70153b3c6c48e7bac3` |
| NAME part 0 of 2, sender `11223344`, time 1700000000, seq 9, name `OnePlus 8T` | `b716112233446553f10009014f6e65506c75734478752af5fed56e` |
| NAME part 1 of 2, the same, seq 10 | `b716112233446553f1000a11203854f4f39e5fde51c62f` |
