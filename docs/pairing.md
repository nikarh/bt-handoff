# Adding a host with a QR code

A host joins the household by getting its key. Either side may show the QR code:

- **A host that has the key shows it** (`bt-handoff pair` on Linux, "Show QR" in the app); the new phone scans it.
- **A new host shows a join code** (`bt-handoff join` on Linux); a phone that has the key scans it and hands the key
  over Bluetooth. A laptop has no camera to speak of, so this is how a new computer joins.

No network is needed for either: the phone that scans is next to the screen, so Bluetooth reaches.

## QR contents

| Code | Text |
|---|---|
| key | `bthandoff:key:<household key, unpadded base64url>` |
| join | `bthandoff:join:<S, 32 random bytes, unpadded base64url>` |

Both are links of the app's own scheme, which the Android app opens: a camera app that follows such links brings the
code straight to it. Not all do (LineageOS's Aperture opens web links only); the scanner in the app always works. Any
app or web page can open such a link as well, so the app asks before it acts on a code that came from outside.

`S` is made new for every `join` and lives only until the key arrives or the join is abandoned.

## Handing the key to a host that shows a join code

The new host serves a BLE GATT service and advertises it, connectable:

| | |
|---|---|
| service UUID | `fb57237b-af16-4e21-be6b-9e69338ecec7` |
| characteristic UUID | `c88754d3-9553-4a9f-aaad-e753c41b1892`, write (with response) |
| advertisement | service data for the service UUID = join id (4 bytes); nothing else besides flags |
| join id | `H(S, "bt-handoff join id v1")[0..4]` |

The phone scans for that service data (filter: service UUID + join id), connects, asks for an MTU of at least 51,
and writes 48 bytes:

- `cipher = key XOR H(S, "bt-handoff join stream v1")` (32 bytes)
- `tag = H(S, "bt-handoff join tag v1" ‖ cipher)[0..16]`
- value = `cipher ‖ tag`

`H` is HMAC-SHA256. The new host checks the tag; when it matches, the write succeeds, the host keeps the key and stops
advertising; otherwise the write fails with an error and the host keeps waiting. The phone reports success when the
write succeeds.

## Test vectors

`S` = bytes 32..63 = `ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8`, key = bytes 0..31
(`AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8`):

| | |
|---|---|
| join id | `c156b876` |
| value | `5c9ecbd876790e641d08abeeec4d34436f844831c4060cefcba2cda1789040c949c89204a4341231a49902860d568029` |
