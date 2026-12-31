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

## 5. Calls and files between two phones, without a server

Adds to section 1. Numbers are big-endian. Nothing here changes an envelope, a card, a call or a file key: the same bytes that a server carries now also go straight from one app to the other.

### Where it works

Only on **sealed** links over IP: the same router, a hotspot, Wi-Fi Direct, Wi-Fi Aware. Not over Bluetooth, NFC or radio, and not through a third phone. The two must be linked directly.

### Sealing the link

Every fast link except NFC is sealed if both apps know how. With an older app it stays as it was, and carries messages only.

After the two hellos, before any other record:

| Kind | Name | Bytes |
|---|---|---|
| 8 | KEY | From the side that opened the connection: a new X-Wing public key, 1216 bytes, for this connection only |
| 9 | ANSWER | From the other side: `enc`, 1120 bytes |
| 10 | SEALED | Everything after that, in both directions: AES-256-GCM of `kind(1) || content` |

```
hellos  = hello of the caller (12 bytes) || hello of the other side (12 bytes)
info    = "LDS1-seal" || hellos
HPKE base mode, X-Wing, HKDF-SHA256, AES-256-GCM (as LDC2): SetupBaseS(KEY, info) gives enc
channel = SHA-256(info || KEY || enc)
key for what the caller writes = Export("caller" || channel, 32)
key for what the other writes  = Export("host" || channel, 32)
nonce   = 0x00000000 || counter(8), from 0 in each direction
aad     = the five bytes before the ciphertext: 10 || length(4)
```

- Both hold back frames until this is settled. An app that knows nothing of it speaks at once: if the first record is not KEY (at the called side) or ANSWER (at the caller), the link goes on unsealed from that record.
- On a sealed link only kind 10 is valid. A record that does not open ends the link.
- AUTH then signs `"LDS1-sealed\n" + hex(channel) + "\n" + hex(the other side's random bytes)` instead of the text in `BLE-LINK.md`. Someone who seals a link of their own with each side has two channels, so the signature fits neither.
- Check the length of every record before making room for it: 1: 4. 3: 2 to 16385. 4: 4. 5: 28. 6: 25 to 16408. 7: 17. 8: 1216. 9: 1120. Others, also a sealed one, up to 262144. A frame (record 0) is therefore at most 262127 bytes, sealed or not.
- `direct-vector.json` has a KEY from a fixed seed, an ANSWER, the keys, the text that AUTH signs, and two sealed records from the caller.

### Saying what this app can do

New frame of the phone link protocol (`BLE-LINK.md`), sent right after AUTH, on a sealed link over IP only:

| Frame | Body |
|---|---|
| 9 CAN | JSON `{"live":1,"blob":1}` |

An app that does not know frame 9 ignores it. Never send the records below to a peer that has not sent CAN. CAN is a hint and not signed: it only decides which way is tried.

### New records on the stream

Accept them only after the other side proved who it is (AUTH). An unknown record kind is ignored, as before.

| Kind | Name | Bytes |
|---|---|---|
| 3 | LIVE | `p(1) || data`. `p` and `data` are those of `live` in PROTOCOL.md section 4: 0 signal, 1 audio, 2 video, at most 16 KiB |
| 4 | GOT | `n(4)`: bytes of `data` received with `p` = 2 since the link opened, modulo 2^32 |
| 5 | ASK | `blob(16) || from(8) || n(4)`: send me this part, `n` at most 65536 |
| 6 | PART | `blob(16) || from(8) || bytes`, at most 16 KiB of the sealed file |
| 7 | NONE | `blob(16) || why(1)`: 1 not here, 2 not now (a call is on): ask again after 15 seconds |

Ignore kinds 3 to 7 on a link that is not sealed. They are not counted by record 1 (frames taken) and can be lost with the link.

**Order of writing:** records 1, 2, 4 and LIVE signals and audio; then frames (record 0); then video; then ASK, PART, NONE. Within one order nothing overtakes. Audio and video that waited 400 ms are dropped, signals are not. Keep the socket's send buffer small (64 KiB) and turn Nagle off, or sound waits behind a file.

**Video:** answer every `p` = 2 record with GOT. The sender leaves no more than 32 KiB unconfirmed, as with a server.

**Limit:** a receiver drops LIVE beyond 4 Mbit/s and signals beyond 10 a second for each link, counting 64 bytes more for every record. After 256 ASK and NONE in a second it stops reading until the next one.

### Calls and push-to-talk

Signals, keys, reports, levels and times are exactly those of PROTOCOL.md section 4. `from` is the identity proved in AUTH. The envelope of a signal is checked as always, so a link that somebody took over cannot start or answer a call.

- **Which way:** signals (`p` = 0) go every way that is open, the direct link and the server. Repeats are harmless already. Audio and video go one way: the direct link, and after 3 seconds without any record from the other side the server if there is one, for at least 10 seconds. The link is sealed and proved, so nobody else can make it look alive. Reports go every way that is open, the same bytes: they show which way works, and a server with a call record counts the time rightly.
- A frame of sound or video is never sealed twice. `seq` goes on when the way changes.
- A server's `not_online` does not end a call while a direct link is open.
- Blocking somebody ends every link to them at once.
- Message requests, blocking, hidden mode and the missed call message stay as they are.

### Files

The sealed file is the one that would be uploaded: ChaCha20-Poly1305 with a key of its own, at most 25 MiB. Only its place is different.

1. If a server is connected and the recipient is on its network, the file goes there as today, so that it can be fetched later too. Otherwise, if a direct link with `"blob":1` is open to the recipient, the sender names the file itself, 16 random bytes, and sends the usual `{"k":"file",...}` message at once with one more field: `"at":"phone"`. Without either it waits. The file is sealed **once**, and the sealed copy is kept and given out: never seal it again with the same key. If that copy is lost, the answer is NONE 1. Sending it again later through a server is a new message with the server's id. Only for messages of type 1, never the public room.
2. The recipient asks **the sender** for the parts, in order, with at most four ASK open. It continues a broken transfer from what it has, also over another link later.
3. The sender answers only for a file that it named in a message **to this person**, and only while it keeps that message. Anything else gets NONE 1, the same answer as for a file that never existed. This is checked **before** NONE 2, or anyone could learn that a call is on. A person takes one file at most three times over a day.
4. The recipient begins by itself if it has accepted the sender for good (not only because of a help request), the file is at most 25 MiB, at most 100 MiB a day came from this person and 500 MiB from all, and 1 GiB stays free. Otherwise it waits for a tap. From someone who is still a request, nothing is fetched.
5. The recipient keeps the file under the sender **and** the name, because the sender chose the name. It refuses parts it did not ask for, and bytes past `size + 16`. It checks the tag over the whole file before showing anything. If that fails it deletes everything and tries once more, then waits for a tap. It makes no room because of the written `size` before bytes arrive.
6. If there is no link to the sender: "It is on the other phone. It arrives when the app is open on both phones on the same Wi-Fi." No server is asked for it.
7. No PART while either is in a call or in push-to-talk. The sender stops with NONE 2 as soon as one begins.
8. Reserved: `"on"`, the identity of the device that holds the file, for people with several devices. Missing means the sender.

### What others on the same network can see

On a sealed link: that two devices exchange data, when, and how much, and from the size and rhythm perhaps that it is a call. Not who they are, except that the broadcast in the same network and the radar show names as before. On a link with an older app, the identity keys in the envelopes can still be seen, as today.
