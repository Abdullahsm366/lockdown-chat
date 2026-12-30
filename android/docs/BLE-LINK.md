# LDC phone link (version 1)

Shared by the Android app, the iPhone app and the home server's Bluetooth. Envelopes, cards and signatures are those of the server's `PROTOCOL.md`, passed byte for byte.

## Bluetooth
- Service `8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70001`
- Written by the connecting side: `...70002` (write with response). Sent by the hosting side: `...70003` (indicate, with descriptor 2902).
- Advertisement: the service UUID. Scan response (Android): service data with 8 random bytes per run. No name or identity is broadcast.
- Every phone advertises and scans together. The smaller token starts the connection; the other side tries after 20 seconds. A peer with no token (iPhone cannot broadcast service data) is connected to at once.
- If two connections reach the same person, the one started by the smaller identity (hex) stays.
- The connecting side asks for an MTU of 517.

## Fragments
Each fragment: `flags(1) | seq(2) | data`, big-endian. flags: 1 first, 2 last. The first fragment's data starts with `length(4) | crc32(4)`, where crc32 (as in zip) covers the whole frame. Any ordering fault drops the frame. Largest frame 256 KiB. A fragment is at most `min(MTU-3, 512)` bytes, and the next one waits until the previous is confirmed (write response or indication confirmation).

After indications are enabled each side sends HELLO, then AUTH in reply to the other's HELLO. Nothing else is accepted before a valid AUTH. Limit per connection: 8 MiB a minute.

## Frames
The first byte is the type:

| Type | Content |
|---|---|
| 1 HELLO | 32 random bytes |
| 2 AUTH | `{"card","sig"}`, signing `"LDC1-peerlink\n" + hex(the other side's random bytes)`. A computer adds `"server":true` |
| 3 HAVE | 8-byte tags of what this side carries |
| 4 WANT | the tags requested |
| 5 CARDS | array of cards |
| 6 ENV | hop counter (one byte), then the envelope |
| 7 GRANT | `{"until","sig"}`, an `LDC1-proxy` permission for the other side |
| 8 ACKS | array of `{"key","sig"}` of the `ack.for` kind |

- Tag: the first 8 bytes of `SHA-256(hex(sender) + ":" + hex(id))`.
- The counter starts at 7, drops by one at each carrier, and is not relayed at zero.
- An envelope expires at `created + min(ttl, 7 days)`. Its id is kept two days longer, so it cannot circle.
- The signature over HELLO stops replay of a stolen card. It does not stop someone relaying a connection live between two people. Message content is protected in both cases.
- Status: tested in simulation only, not yet over real Bluetooth.
