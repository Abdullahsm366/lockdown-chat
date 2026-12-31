# Wire formats of the extra links

Version 1. Numbers are big-endian. Envelopes, cards and signatures are those of the main protocol (LDC2 envelope), unchanged.

## 1. Fast links

Same network, hotspot, Wi-Fi Direct, Wi-Fi Aware, classic Bluetooth, long range Bluetooth and NFC all become one ordered byte stream. On it:

```
hello   "LDS1" || token(8)              both sides, once. The token is random for each run
record  kind(1) || length(4) || bytes
```

| Kind | Meaning |
|---|---|
| 0 | A frame of the phone link protocol (`BLE-LINK.md`), at most 256 KiB |
| 1 | Frames taken so far, 4 bytes. A frame counts as delivered only after this |
| 2 | Sign of life, every 15 seconds. 50 seconds of silence end the link |

The side that opened the connection proves who it is first. If two phones call each other at once, both keep the call made by the smaller token.

| Link | How phones meet |
|---|---|
| Any IP network | UDP port 47653, every 5 seconds: `"LDB1" || token(8) || TCP port(2)`. Also mDNS `_lockdownpeer._tcp`, name `ld-` and the token in hex. TCP port 47654 if free. The smaller token calls; the other waits 12 seconds |
| Hotspot | The standard `WIFI:` QR code, then as above. The joining phone also calls the hotspot's own address on port 47654 |
| Wi-Fi Direct | Service `lockdown`, type `_lockdown._tcp`, TXT `v=1`, `n` group name, `p` password, `t` token. Joining phones call the group owner on port 47654. A phone that finds no group within 20 to 45 seconds opens one |
| Wi-Fi Aware | Service `lockdown-chat`, service info = token. The smaller token sends its token; the other opens its end and answers with its own. Passphrase `ld-<smaller>-<larger>` in hex |
| Classic Bluetooth | Insecure RFCOMM, service `8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70020` |
| Long range Bluetooth | Extended advertising on the coded PHY, service data of `...70010`: `token(8) || L2CAP PSM(2)`. Then an insecure L2CAP channel |
| NFC | Application id `F04C4443484154`. After SELECT, `80 10 00 00 <length> <bytes> 00` and the answer `<bytes> 90 00` carry the stream, up to 240 bytes each way |

None of these passwords is a secret. Protection comes from the app's own encryption and signatures.

## 2. Slow links

LoRa, two-way radio, sound and SMS. There is no connection and no handshake: signed envelopes are sent to everyone in range.

```
item 1  envelope          0x01 || hops(1) || envelope
item 2  acknowledgement   0x02 || to(32) || from(32) || message id(16) || signature(64)
item 3  card              0x03 || signKey(32) || boxKey(1216) || ts(8) || signature(64) || name
tag     first 4 bytes of SHA-256(item)
```

| Packet | Content after the type byte |
|---|---|
| A1 part | tag, index(1), count(1), bytes. At most 64 parts |
| A2 need | tag, count(1), bit map of missing parts, lowest bit first |
| A3 got | tag |
| A4 ask | tag, count(1). Those who have it answer `got`, the others `need` |
| A5 card wanted | four zero bytes, first 8 bytes of the owner's signing key |
| A6 list | four zero bytes, then up to 40 times tag(4), count(1): what this device sent and still holds |

Answers wait a random time and are left out if another device gave the same one. The list is repeated with growing gaps, up to 30 minutes, so that a device that heard nothing at all can catch up.

| Radio | Largest packet | Carried in |
|---|---|---|
| LoRa | 233 bytes | Meshtastic `Data`, port 256 (`PRIVATE_APP`), to everyone |
| Two-way radio | 256 bytes | AX.25 UI frame to `LDCHAT`, protocol F0. As 1200 bit/s Bell 202 sound, or through a KISS modem |
| Sound | 120 bytes | Section 3 |
| SMS | 133 bytes | Data SMS to port 17654 |

A private text is about 1.4 KB, because of its post-quantum encryption: 7 LoRa packets of 2.2 seconds each at the default Meshtastic setting (calculated). A short room message is one or two.

## 3. Sound

48 kHz. A tone rising from 1.8 to 6 kHz (quiet mode: 17.2 to 19.5) for 100 ms, 25 ms of silence, then steps of 48 ms. In each step 6 tones play (quiet: 3), each choosing one of 16 pitches 46.9 Hz apart, starting at bin 40 (quiet: 368) of a 1024-point grid. A tone carries 4 bits, mixed with a fixed pattern. First block: length(1) and 8 Reed-Solomon check bytes. Second block: the packet and `max(16, a third)` check bytes. Field polynomial 0x11D, first root 1.

## 4. By hand

File: `"LDX1"`, items `kind(1) || length(4) || bytes`, then the first 8 bytes of SHA-256 of everything before. In a file the kind byte is not repeated inside the item.

QR codes: 500 bytes of that file each, as `"LDQ1" || tag(8 hex) || index(4 hex) || count(4 hex) || Base32 without padding`, upper case, in any order.
