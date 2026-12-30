# Lockdown Chat protocol (LDC1)

Status: draft 9. Server 0.5.1 implements it, apart from calls and push-to-talk, which live in the apps. Draft 9 says when a server uses slow radios (section 5), adds a login signature that names the certificate (section 3), changes how servers use `upto` (section 5), and describes how a server makes itself known (`BEACON.md`). Draft 8 added voice messages, optional fields for video and pictures, resumed uploads, shared Wi-Fi passwords, a size limit per sender, and push-to-talk between two people (section 4). Draft 7 added the signed certificate fingerprint of each server to `area` (section 4) and changes when `bad_time` is sent. Draft 6 added the computer as a Bluetooth link (section 3). Nothing older changed. Test values are in `test-vectors.json`.

There are three independent layers:

1. **Envelope**: the bytes of one message, the same over any carrier (Wi-Fi, cable, Bluetooth, a relaying phone, a relaying server).
2. **Phone to server**: WebSocket.
3. **Server to server**: the neighbourhood network. Phone apps do not need it.

`b64` is standard Base64 with padding. Hex is lower case. Numbers inside binary formats are big-endian. Times are milliseconds since 1970 unless stated.

## 1. Identity and card

- An identity is an Ed25519 public key (32 bytes). No server issues numbers. A member's id in JSON is the hex of this key (64 characters).
- The encryption key `boxKey` is separate from the signing key (section 2).
- Card: `{"signKey":b64,"boxKey":b64,"name":"...","ts":ms,"sig":b64}`
- The signature covers this UTF-8 text: `"LDC1-card\n" + boxKey(b64) + "\n" + ts + "\n" + name`
- Name: 1 to 40 Unicode code points, no spaces at either end, no control (Cc) or format (Cf) characters. Servers refuse anything else.
- Of two cards for one identity, the larger `ts` wins. Raise `ts` only when the card changes.
- Names are not verified. Two people can use the same one. Show the safety number for comparison.

**Safety number of two people:** `SHA-256("LDC1-safety" || smaller key || larger key)`, then the first six groups of 4 bytes, each a uint32 modulo 100000, written with five digits.

## 2. Envelope (LDC2)

| Offset | Length | Field |
|---|---|---|
| 0 | 4 | `LDC2` |
| 4 | 1 | Type: 1 private message, 2 receipt, 3 public room |
| 5 | 16 | Message id, random |
| 21 | 32 | Sender's Ed25519 key |
| 53 | 32 | Recipient's Ed25519 key, zeros for type 3 |
| 85 | 8 | Creation time in ms, sender's clock |
| 93 | 4 | Lifetime in seconds, more than zero |
| 97 | 4 | Body length n |
| 101 | n | Body |
| 101+n | 64 | Ed25519 signature over everything before it |

- A whole envelope is at most 98304 bytes (96 KiB). The smallest private message is about 1.3 KB.
- Hop counters and anything else that changes on the way stay outside the envelope. The carrier adds them.
- A recipient checks the signature first, then ignores repeats by (sender, id).

**The body of types 1 and 2 is encrypted with standard HPKE (RFC 9180), base mode:**

```
KEM  = X-Wing (X25519 + ML-KEM-768), id 0x647a
KDF  = HKDF-SHA256, id 0x0001
AEAD = AES-256-GCM, id 0x0002
info = "LDC2-msg"
aad  = envelope[0..101]
body = enc (1120 bytes) || ciphertext with its 16-byte tag
```

One envelope per HPKE context, so the sequence number is always zero. Resend the same bytes. Sealing is random, so the vectors for types 1 and 2 are for opening, not for comparison.

**Changing the encryption key (forward secrecy):**

- `boxKey` is an X-Wing public key, 1216 bytes. The private key is a 32-byte seed.
- The app makes a new key every 7 days and issues a new card with a larger `ts`.
- It keeps earlier keys for 30 days after they were replaced, then **erases** them. To open a message it tries the current key, then the earlier ones.
- If no key opens a message, show "A message from X could not be opened" and send no receipt.

**The body of type 3 is not encrypted:** it is signed JSON. Everyone on the network and every server can read the public room.

**The text after decryption** is UTF-8 JSON. Ignore unknown fields and kinds:

- `{"k":"text","text":"..."}`
- `{"k":"file","name":"...","mime":"...","size":original size,"blob":32 hex characters,"key":b64 of 32 bytes}`
  - Optional, for pictures, sound and video: `"ms"` length, `"w"` and `"h"` size in pixels, `"thumb"` a small JPEG in b64, at most 8192 characters.
- `{"k":"voice","id":32 hex characters,"ms":length,"data":b64}`: a voice message of at most 30 seconds.
  - `data` is a row of mono Opus packets (48 kHz), each after its length in 2 bytes. At most 65536 bytes before Base64: 30 seconds at 16 kbit/s in 20 ms packets is about 63000.
  - `id` is new for each recording. If it was already heard live (push-to-talk, section 4), do not play it again by itself.
  - Do not send it to the public room for now: every phone and every server would have to take it. Show it if one arrives.
  - The browser page plays these messages and cannot record them, because browsers block the microphone on plain `http`.
- `{"k":"wifi","ssid":"...","pass":"...","sec":"wpa|sae|open"}`: a Wi-Fi password that a person chose to share, **only inside type 1**.
  - Never send it to the public room, which is not encrypted. If one arrives there, drop it without showing it.
  - `ssid` is at most 32 bytes in UTF-8. `sec` is `wpa` for WPA2 and mixed WPA2/WPA3 networks, `sae` for WPA3 only, `open` for no password (then `pass` is missing or empty).
  - Show it only when the person asks to join. Do not join by yourself. The one who receives it can pass it on, and it can be taken back only by changing it in the router: say so before sending.
  - It stays in both phones' message history until the message is deleted, like any other message.
- `{"k":"receipt","ids":[message id in hex,...]}`, only inside type 2.

The recipient's app sends a receipt after it has stored a type 1 message. Types 2 and 3 get none. The recipient encrypts and signs the receipt, so a server cannot forge "received".

**Files:** a new random key for each file, then `ChaCha20-Poly1305(key, zero nonce, empty aad, whole file)`. The result is what gets uploaded, at most 25 MiB. Because one tag covers the whole file, it opens only when all of it has arrived. Compress video on the phone before uploading.

- After `blob.ticket`: `PUT /v1/blob/{id}`, answered with 204. The ticket is valid for 2 hours.
- If the link breaks, ask the same server `GET /v1/blob/{id}/have`: `{"have":n,"size":m,"done":true|false}`. Then send the rest with `PUT /v1/blob/{id}?from=n`. Without `from` the upload starts over. 416 means the server does not have the bytes before `from`: ask again. 404 means the server is older than 0.3.2 or has dropped the ticket: take a new ticket.
- `GET /v1/blob/{id}` takes `Range`. A server that does not have the file fetches all of it from a neighbour first, so the first answer can take up to 5 minutes.
- A file stays on the server where it was uploaded and on those that fetched it. It is not copied everywhere like messages: if that server is off, answer "not available now" and let the person try later.
- One person may upload 200 MiB a day. A server holds 2 GiB of files and keeps them for `keepDays`.

## 3. Phone to server

### Discovery and pairing

- mDNS: type `_lockdownchat._tcp`, on the TLS port. TXT records: `v=1`, `id` server id, `http` browser port, `fp` certificate fingerprint.
- The records are signed, and the same signal also goes out by UDP broadcast (port 47655), Bluetooth and a name for browsers: see `BEACON.md`.
- Reserved for direct links between phones, and not used by the server: UDP 47653, TCP 47654 and the mDNS type `_lockdownpeer._tcp`.
- The QR code is a link that a browser can open and the app can read:
  `http://IP:PORT/#id=..&tls=7443&fp=..&c=..&w=..&p=..`
  - The part after `#` is query-encoded. `c` is the join code and may be missing. `w` and `p` are the Wi-Fi name and password, both optional.
- `GET /v1/info` returns `{"app":"lockdownchat","v":1,"serverId","name","caps","tlsPort","fp"}`. It is not authenticated and is only for typing an address by hand.
- If the owner hides the server's name, `name` here and in `hello` is `Lockdown Chat`. The real name comes in `ready`.

### Transport

- `wss://IP:tlsPort/v1/ws` with a self-signed certificate. Pin it by comparing `fp` with the hex SHA-256 of the DER certificate. Do not check its name, issuer or dates.
- A fingerprint learned only from mDNS or `/v1/info` is trust on first use. Store it with `serverId`, and warn when it changes.
- `ws://IP:httpPort/v1/ws` is for the browser page only.

### Handshake

Every message is a JSON text frame with a `t` field, at most 256 KiB. Ignore unknown `t` values.

1. Server: `{"t":"hello","v":1,"serverId":hex64,"name","nonce":hex64,"join":"open|code|closed","now":ms,"auth":2}`. `auth` 2 says that the server knows the login signature that names the certificate. It is missing before server 0.4.3.
2. Phone: `{"t":"auth","v":1,"card":{card},"sig":b64,"joinProof":hex,"roomAfter":0,"membersAfter":0}`
   - Over TLS: add `"fp":hex64`, the fingerprint of the certificate **that the phone sees on this connection**, and `sig` = Ed25519 over `"LDC1-auth-tls\n" + serverId + "\n" + nonce + "\n" + fp`. The server compares with its own. The app uses the older form only when `auth` 2 is missing **and** the certificate matches a fingerprint that it trusts from the QR code or an earlier connection. Without a trusted fingerprint and without `auth` 2 it does not log in, and tells the person that the server needs an update.
   - In the browser page, which has no TLS, and in apps from before draft 9: no `fp`, and `sig` = Ed25519 over `"LDC1-auth\n" + serverId + "\n" + nonce`
   - `joinProof` = HMAC-SHA256, keyed with the join code (upper case, no dashes), over `"LDC1-join\n" + nonce + "\n" + signKey(b64)`. Needed only when `join` is `code` and **this server** has not let the member in before. Being known in the neighbourhood is not enough, so a phone that moves to such a server asks its owner for that server's code.
   - `roomAfter` and `membersAfter` are the last positions saved **for this server** (`serverId`), zero the first time.
3. Server: `{"t":"ready","id":hex64,"name","keepDays":7,"maxBlob":26214400}`, or an error and then it closes.

An error can come in place of `hello` (`rate_limited`). The time limit is 20 seconds. The server pings every 20 seconds.

### After connecting

From the server:

- `{"t":"members","seq":n,"list":[cards]}`: in pages, then on every change. Verify each signature. Save `seq`, which only the last page has.
- `{"t":"presence","online":[ids]}` at the start, then `{"t":"presence","id","on":true|false}`. This covers people connected to **this server** only. For the rest of the neighbourhood see `area`.
- `{"t":"env","seq":n,"env":b64}`: a private envelope or receipt for you. Store it, then send `ack`. Until then it is sent again.
- `{"t":"room","seq":n,"env":b64}`: from the public room. No `ack`. Save `seq`.
- `{"t":"stored","id","to"}`: this server has stored the envelope. It does not mean "received".
- `{"t":"blob.ticket","req","id"}`, or the same with `"error"`.
- `{"t":"error","code","id","to"}`.

From the phone:

- `{"t":"send","env":b64}`: accepts any correctly signed envelope, **also from someone else**, so that a phone can hand over what it carried by Bluetooth. Resend the same bytes until `stored` arrives. Repeats do no harm.
- `{"t":"ack","seq":n}`
- `{"t":"blob.new","req":"any text","size":n}`

### A phone that carries mail

A phone on Wi-Fi can carry mail for someone the network does not reach, for example over Bluetooth. What that person sends goes through `send` unchanged. To receive their mail:

- `{"t":"proxy","list":[{"card":{their card},"until":ms,"sig":b64}]}`
  - The card's owner signs `"LDC1-proxy\n" + courier's id in hex + "\n" + until`, so no one can pull another person's mail without consent.
  - `until` is at most one hour from `now`. Each list replaces the one before it and has at most 8 people. Renew it before it ends and after every reconnection.
  - Someone who is not a member is added when `join` is `open`, and otherwise refused with `join_closed`.
- The server answers with `{"t":"relay","env":b64}`: stored mail first, then new mail, without repeats in one connection.
- A server cannot read a type 2 receipt, so it does not learn from it what arrived. The recipient therefore signs a separate acknowledgement for servers, which any phone can carry:
  `{"t":"ack.for","key":"to|from|id","sig":b64}`, all in hex, signed by `to` over `"LDC1-ack\n" + key`. After it, every server in the neighbourhood stops delivering that envelope. Without it the envelope stays until it expires and is sent again on every connection.
- `bad_proxy` and other errors here carry `who`.
- The public room and cards need no consent. A courier passes on what it has.

Files: after the ticket, `PUT /v1/blob/{id}` with exactly the announced size within 10 minutes. Success is 204. Then send the envelope. Download with `GET /v1/blob/{id}` from any server in the neighbourhood. It fetches the file from the server that has it. 404 means not available now, or expired.

### The computer as a Bluetooth link

When the owner turns Bluetooth on, the server speaks the phones' own link protocol (`BLE-LINK.md` in the Android project, version 1):

- The computer only scans and connects, so the phone is always the peripheral. What it advertises (`BEACON.md`) cannot be connected to.
- Its `AUTH` frame has one more field: `{"card","sig","server":true}`. The card's `signKey` is the `serverId`. Show it as a computer and not as a person: nobody can write to it.
- The phone sends its card only after a valid `AUTH` from the computer. If the phone's owner has not approved that computer, the phone closes the link without sending its card, and asks its owner once.
- It offers mail and recent public messages with `HAVE`, and sends only what the phone asks for with `WANT`. It delivers private mail only to its owner, and only after `GRANT`. `ACKS` stops an envelope for the whole neighbourhood.
- If the phone is already connected to this server over Wi-Fi, the computer closes the Bluetooth link after `AUTH` and leaves the phone alone for 2 minutes. This is not a fault.
- When joining needs a code or is closed, only people whom this server let in before are accepted over Bluetooth.
- A computer holds at most 4 links at once and rotates them when more phones are waiting.
- Calls and files do not travel over this link.

### Error codes

- These close the connection: `bad_request` `bad_version` `bad_card` `bad_signature` `bad_code` `join_closed` `blocked` `rate_limited` `server_full` `server_error`, and `replaced` (the identity was opened elsewhere; do not reconnect automatically).
- These do not: `bad_envelope` `unknown_recipient` `not_online` `queue_full` `storage_full` `slow_down` (retry after a few seconds, then less and less often) `expired` `bad_time` (the phone's clock is more than a day ahead; compare with `now`. When at least three people whom the server has known for more than a day, and more than half of those, are ahead, the server takes its own clock to be wrong and accepts) `blocked_sender`.

### Limits

- 60 envelopes a minute per connection, with a first burst of 120. The public room takes 10 a minute from one sender.
- 4 MiB of new envelopes per **sender** at once, then 100 bytes a second. That is about 50 full voice messages in a row, then about 100 a day. Past it the answer is `slow_down`, whoever brings the envelope. Double the wait after each `slow_down`, up to 5 minutes. A repeat of a stored envelope costs nothing.
- When a server holds more than 4 GiB of messages, it answers `storage_full` to envelopes over 8 KiB. Text still goes through. Above 5 GiB, only text from people it has known for more than a day does.
- A server keeps an envelope for the shorter of its lifetime and `keepDays`, counted from its arrival and not from the sender's clock.
- An identity works on every open server of the neighbourhood without joining again. A server with a code or closed joining lets in only the people it admitted itself. The same envelope can arrive from two servers, so ignore repeats.
- People whom a server has known for less than a day share 64 MiB of envelopes, then 5 KiB a second, and 500 MiB of files a day with the other newcomers behind the same address. An IPv6 address counts by its /64.
- An inbox holds 5000 envelopes, at most 500 from one sender. In a full one, senders to whom the owner has written come first, then people known for more than a day, then others, and within a group whoever has fewer waiting.
- At most 8 unfinished uploads per person.
- When too many connections have not logged in yet, the oldest of them is closed. When 1000 people are connected, the one who joined last gives way.

## 4. The neighbourhood and calls

### Who is running and who is connected

- `{"t":"area","servers":[{"id","name","hops","fp","fpSig"}],"known":n,"on":[ids],"off":[ids]}` from the server, on connection and then on every change, at most every 2 seconds.
  - `servers`: the servers running now, **not counting yours**. The total running is its length + 1. `known` counts every server ever seen.
  - `fp` is the certificate fingerprint of that server and `fpSig` its own signature (b64, by the key `id`) over `"LDC1-fp\n" + fp`. Verify it, then save it: a phone that moves to that server can check it without a new QR code. Both can be missing.
  - `on` and `off`: who connected to or left the other servers since the last `area`. Start with an empty list on every connection.
  - A server that loses power disappears after 70 to 90 seconds, so a person can look connected during that time without being so.

### Quality of the path

- Ask with `{"t":"path","to":id}`. The answer is `{"t":"path","to":id,"links":[{"name","ms"},...]}` in order: first your phone's link to its server, then each link to the named server, and last (with an empty name) the link to the other phone.
- `ms` is the last measured round trip, taken every 15 to 20 seconds, or `-1` if there is none yet. It is a response time, not a speed or a signal strength.
- No answer within 3 seconds means the path is broken. Do not ask more than once every 5 seconds.

### Live traffic

- Send `{"t":"live","to":id,"p":0|1|2,"data":b64}`. Receive `{"t":"live","from":id,"p","data":b64}`.
- `p`: 0 call signals, 1 audio, 2 video. `data` is at most 16 KiB before Base64.
- It is not stored or resent, and it can be lost. The order on every link is chat, then signals and audio, then video, then files. Audio and video are dropped after waiting 400 ms in a server.
- If the person is not connected, the server answers `p:0` with `not_online`. It does not answer audio or video.
- Each phone may send about 2.6 Mbit/s. The rest is dropped.
- **Required for video:** count the `data` bytes (before Base64) received in `p:2` frames since the connection began, and after each such frame send `{"t":"got","n":total}`. Without it the server stops sending you video. The server sends you `got` for the video you send: leave no more than about 32 KiB unconfirmed, and drop older frames instead of queueing them.

### What a call contains (between the two apps; servers cannot see it)

This part is a proposed design. No real app has tried it yet.

The first byte of `data` is the kind.

**0, signal:** `0x00 || an LDC2 envelope` of type 1 with this JSON:

- `{"k":"call","op":"offer","call":32 hex characters,"key":b64 of 32 bytes,"max":"video|voice"}`
- `{"k":"call","op":"ringing|accept|reject|busy|end","call"}`. `accept` also has `key` and `max`.
- Repeat `offer` every 2 seconds until an answer comes, and stop after 45 seconds. Ignore an `offer` older than 60 seconds. Verify the envelope's signature and that its sender is `from`.
- If nobody answers, send an ordinary stored message `{"k":"missed","call"}`.
- If both sides call each other at once, the call of the smaller identity (hex) stays, and the other side accepts it by itself.
- `live` can lose a frame, so whoever accepts repeats `accept` every second until the first media or report frame arrives.
- A call ends after 60 seconds without reports.

**1 audio, 2 video, 3 report:** each side encrypts with the key it sent in `offer` or `accept`:

```
header = kind (1) || seq (8 bytes, from 0 for each kind)
nonce  = kind (1) || three zero bytes || seq (8)
data   = header || AES-256-GCM(key, nonce, aad=header, time_ms(4) || payload)
```

A `seq` never repeats for one kind within a call. The receiver refuses repeats. Every call has new keys. Reports are sent with `p:1`.

- Audio: mono Opus, 40 to 60 ms in each `live` frame.
- Video: H.264 baseline. A picture over 15 KiB is split: `payload = picture number(4) || part number(1) || number of parts(1) || bytes`. If a part is lost, drop the picture and ask for a whole one with `{"key":true}` in the report.

### Push-to-talk between two people

This part is a proposed design. No real app has tried it yet. Servers need no change for it.

Hold the button, speak, and the other person hears it at once. There is no ringing and no answer to press.

1. On press, send a signal (kind 0, `p:0`): `{"k":"ptt","op":"start","id":32 hex characters,"key":b64 of 32 bytes}`. Both are new for each press. `live` can lose a frame, so send it again after 200 ms and 600 ms, sealed again with a new envelope id.
2. Audio goes as kind 1 (`p:1`), encrypted as in a call with that key, and `seq` starts from 0.
3. On release, send `{"k":"ptt","op":"end","id"}`. The receiver also ends it after 3 seconds without audio. One press lasts at most 30 seconds.
4. The sender records the same sound while speaking. After release it sends the recording as an ordinary `voice` message **with the same `id`**. If the live part was lost, or the person was away (`not_online`), nothing is missed.
5. The receiver's app plays live sound only if its owner allowed this for that person. Off by default. Otherwise it ignores the live part, and the voice message arrives as usual.
6. If the live part was heard to the end without gaps, mark the voice message as heard. Otherwise leave it as new.

- Refuse a `start` older than 10 seconds, verify its signature, and check that its sender is `from`. Audio that arrives before its key is dropped.
- One voice at a time in each direction. During a call, ignore `ptt`.
- If both speak at once, both are heard. Two people do not need a turn system. A group would, and this version does not cover groups.

### The three levels

Each side sends a JSON report every second: `{"loss":share of audio lost,"late":ms,"kbps":received,"level":"video|voice|chat"}`. `late` is how much slower frames arrive than the fastest one of the last 30 seconds, so the clocks do not need to agree.

| Level | Stays while (last 3 seconds) |
|---|---|
| Video and voice | loss under 5% and delay under 250 ms |
| Voice and chat | loss under 20% and delay under 800 ms |
| Chat only | anything worse, or 5 seconds without reports. A report every 2 seconds goes on testing the path |

- Within "video and voice", lower the video rate first (for example 600, then 300, then 150 kbit/s) before turning video off.
- In "chat only" the loss is taken from the reports of the last 10 seconds.
- When a step up fails within 20 seconds, the wait before the next one doubles, up to 160 seconds, so the level does not swing.
- Going down is immediate. Going up is one level at a time after 10 stable seconds. The level in use is the lower of the two sides.
- These limits are a starting proposal and were not measured on real phones.

## 5. Server to server (the neighbourhood network)

There is no central server. Each server has an Ed25519 identity and its own numbered, signed log. All servers copy all logs, so a message cannot loop or repeat: an entry is known by (origin server, number).

- Entry: `{"o":hex64,"s":number,"k":"env|ack|member|blob","at":ms,"d":text,"sig":b64}`, signed over `"LDC1-entry\n"+o+"\n"+s+"\n"+k+"\n"+at+"\n"+d`.
  - `env`: `d` is an envelope in b64. `member`: a card as JSON. `ack`: `to|from|id` in hex, meaning that some server delivered it and the others need not. `blob`: `id|size`, announcing a file held by the origin server.
  - A signed entry that a server does not understand is stored and passed on without being acted on, so that two versions do not split the network.
- Connection: `wss://IP:tlsPort/v1/peer`, with a shared network key (16 characters) that is never sent:
  1. Receiver: `{"t":"hello","id","name","nonce"}`
  2. Caller: `{"t":"auth","id","name","nonce","mac"}` with `mac = HMAC(key, "LDC1-peer-c\n"+nonceS+"\n"+nonceC+"\n"+idS+"\n"+idC+"\n"+fpS)`
  3. Receiver: `{"t":"ok","name","mac"}` over the same text with `LDC1-peer-s`. The certificate fingerprint `fpS` in it exposes anyone in the middle.
- Synchronisation: `have {vec:{o:s}}` announces, `want {o,after}` asks, `entries {o,upto,list}` answers. A server moves its position only to the number of a signed entry that it holds. `upto` says that this neighbour has nothing more up to there, and is remembered for that link alone. The one exception is the server's own log: if a neighbour once saw higher numbers, it continues after them, but never above its clock in milliseconds. Asking after an announcement keeps every neighbour from sending the same entry.
- Files are not copied to everyone. `blob.get {id,path}` asks the neighbour closest to the origin, which answers with `blob.data` at a lower priority than chat. The question has a number `r`, and the answer repeats it, so that the rest of an interrupted transfer is not taken for a new one (from 0.5.1). A new question about the same file, or `blob.stop {id,r}`, ends the earlier answer.
- An answer can leave out entries that expired, or that the neighbour holds back. A server remembers each part that was passed over for as long as messages are kept, and asks its neighbours for it one after the other with `want {o,after,upto}`, on every new link and again every hour. `filled {o}` tells neighbours that such a part has arrived. Versions before 0.5.0 ignore `upto` in the question.
- After a split or a power cut, `have` and `want` fill the gap, within the time that messages are kept.
- `beat {o,n,v,ids}`: a heartbeat every 20 seconds that spreads through the neighbourhood, with the list of connected people when it changed. The first copy to arrive shows the fastest way to that server, and `live` and `path` follow it.
- `got {n}` confirms video and file bytes. The sending window shrinks when delay grows, so chat and voice do not wait behind video.
- mDNS: the `net` record is the first 16 characters of `HMAC(key,"LDC1-net")`, by which servers of one neighbourhood recognise each other. Across different subnets the address is typed by hand.

### Slow radios

A server may have LoRa (Meshtastic) and packet radio (KISS) attached. The packets are those of `LINKS.md`, section 2, the same as between phones. What arrives is checked and stored like any other envelope, card or signed acknowledgement, and so continues by every other way. What leaves by radio:

- Private envelopes of at most 4096 bytes, whose recipient is connected neither to this server nor to a linked one. If the recipient has not been heard by this radio, the envelope must be 10 minutes old. If nobody confirms it, it is sent at most 3 times, 30 minutes apart.
- Public envelopes of at most 1024 bytes with `"k":"text"`, that arrived after the radio was started.
- Cards that were asked for.

An envelope that was heard by a radio is not sent again by the same radio. Air time is counted in advance: private envelopes may use 8 percent of the time and public ones 2 percent, after a reserve of 180 and 30 seconds. Private ones wait for time, and public ones without time are left out. A server that is linked to others waits a random moment first, so that two of them do not send the same thing.

A server cannot sign an acknowledgement for a person. A message that crossed by radio therefore stays waiting on the first server until the two are linked, the recipient's phone brings a signed acknowledgement, or it expires.

## 6. Updates without internet

Servers and phones pass new versions to each other. What is trusted is the maker's signature, not the one who brings the file. Nothing is installed until the owner of the device agrees.

**A release** is `{"release":b64,"sig":b64}`. `sig` is Ed25519 over `"LDC1-release\n"` followed by the decoded bytes of `release`, by a key that is built into the server and the app. Verify those exact bytes before parsing them. They are JSON:

`{"product":"android|server","edition":"public","version":"1.2.3","code":n,"at":ms,"notes":"...","files":[{"name","system","arch","size","sha256"}]}`

- `code` grows with every release: Android's `versionCode`, or 1.2.3 as 1002003 for the server. Never go back to a lower one. `android` has exactly one file.
- `edition` keeps builds that must not replace each other apart. Take only your own.
- A file counts only when its size and SHA-256 match. Check them again right before installing.
- `at` is for display. A device cannot know that a newer version exists somewhere else, so someone who controls the network can delay an update, but cannot change one.

**Phone and server** (either port, no login):

- `GET /v1/release/{product}`: the newest release that is whole on this server, or 404.
- `GET /v1/release/file/{sha256}`: a file of it. Takes `Range`.
- `POST /v1/release` with a release that the phone brings from another house: `{"need":[{"sha256","have":bytes}]}`, 409 if the server has this version or a newer one, 400 if it is not valid. Then `PUT /v1/release/file/{sha256}?from=have`: 204, or 400 when cut short or changed, or 416 when `from` is past what is stored, or 429 when too many uploads are under way. Send a random word of your own as the header `LDC-Sender` on both: it keeps your unfinished file apart, so nobody else can spoil or stop it. Without it, the address counts. An upload has to bring 64 KiB every 30 seconds. An address can have 4 uploads under way, so phones behind one repeater that hides their addresses can make each other wait.
- An app that is already installed gives its own package file, so every updated phone can carry the update.

**Server and server:** `rel {rel:[releases]}` after the link is made and whenever a new one is whole. The other side asks for each missing file with `blob.get {id:sha256,n:first byte}` and gets `blob.data` as for any file, at the same low priority. A server announces a release only when it has all its files, for every system, so the next one can take it from there. Servers before this version ignore `rel`. The files of the two products come side by side. Every 30 seconds a server compares its neighbours, and changes over when another one that has the file is untried or more than twice as fast. When a file with parts from several neighbours turns out wrong, it takes the file again from one at a time, to learn which one is at fault. A server that knows the neighborhood key can still delay an update with wrong files, because a file is checked only when it is complete. It cannot get one installed.

An `app.apk` that the owner put on the server stays the one that phones download, unless the signed one has a higher version code.

**The app** checks the package name, the version code, and that the signing certificate is its own, then gives the package to Android, which asks the user.

**The server** installs only when its owner presses the button on the control page. It unpacks the new program beside the present one, runs it once with `-version`, closes, and renames it into the same place, so firewall rules and the automatic start stay valid. If the new one does not come up within 90 seconds, the earlier one is put back. The earlier one is kept until the new one has run for 10 minutes; if the new one is started more than 4 times without getting that far, the earlier one comes back by itself. A version must therefore leave data that the version before it can still read.

## 7. Known security limits

- Whoever has the update key can offer a program to every device. It is kept outside the code. Losing it means that people must install the next version by hand.
- An update that a device refuses is not reported to anyone.
- The join rule protects one server, not the neighbourhood. Whoever joins through an open server cannot enter a server with a code, but can still read and write the public room that all linked servers share, and can write to its members.
- A server sees who writes to or calls whom, and when. It does not see private content.
- Everyone who holds the network key is trusted to run the network. They can flood it, claim that a person is present, or drop messages. They cannot read private messages or forge anyone's.
- Someone who breaks into a recipient's device reads what is on it, and any recorded messages from about the last 37 days (the life of the keys). Older ones are protected because the keys were erased. This is coarser than Signal's Double Ratchet, which changes keys with every message. It was chosen because it needs no session and no answer from the other side, so it works when an envelope arrives by several paths or days later.
- Ed25519 signatures are classical. A future quantum computer could impersonate an identity at that time, but could not decrypt today's messages.
- ML-KEM is a published standard (FIPS 203). The X-Wing combination is an IETF draft and not yet an RFC. If ML-KEM turned out to be flawed, X25519 would still protect the messages.
- The public room is not private.
- The browser page arrives over plain HTTP. Whoever controls the network can change it, and so take the person's keys, read their messages and write in their name. Another device that later has the same address can read what the browser kept for that address. Any device on the network can also answer to a `lockdown-xxxxxx.local` name.
- A server of the neighbourhood can hold back messages from the servers that get them only through it. They arrive once there is a link to another server that has them. Links to several neighbours reduce this.
- A server knows at most 5000 people. Whoever holds the network key can fill that list with invented ones. Those whom a server let in itself keep their place, but people who are known only through other servers can be pushed out or not fit in, and then cannot be written to from there until their server announces them again.
- An inbox holds 5000 waiting messages. Whoever has had hundreds of identities for a day can fill it, so that others get `queue_full` until the recipient connects. Those whom the recipient has written to go first.
- Someone behind the same address can open so many connections that a neighbour on a slow link does not manage to log in while it lasts.
- No independent cryptographer has reviewed this protocol.
