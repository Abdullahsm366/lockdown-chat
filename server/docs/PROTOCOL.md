# Lockdown Chat protocol (LDC1)

Status: draft 11. Server 0.8.0 implements it, apart from calls and push-to-talk, which live in the apps. Draft 11 adds help requests (section 9): a public message with one more field, and an offer of help. Servers and apps of draft 10 show a request as a room message. Draft 10 adds message requests (section 4). They are a rule for apps and add nothing to the network. It also adds the record of calls and devices that a server's owner can turn on, and how its members are told (section 3), and hidden mode (section 4). Draft 9 said when a server uses slow radios (section 5), added a login signature that names the certificate (section 3), changed how servers use `upto` (section 5), and described how a server makes itself known (`BEACON.md`). Draft 8 added voice messages, optional fields for video and pictures, resumed uploads, shared Wi-Fi passwords, a size limit per sender, and push-to-talk between two people (section 4). Draft 7 added the signed certificate fingerprint of each server to `area` (section 4) and changes when `bad_time` is sent. Draft 6 added the computer as a Bluetooth link (section 3). Nothing older changed. Test values are in `test-vectors.json`.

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

The recipient's app sends a receipt after it has stored a type 1 message from someone it has accepted (section 4, "Message requests"). Types 2 and 3 get none. The recipient encrypts and signs the receipt, so a server cannot forge "received".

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
- `GET /v1/here` returns `{"bluetooth":bool}`, only to programs on the same computer: whether this server is using the computer's Bluetooth. Another program there leaves it alone meanwhile.
- A fingerprint learned only from mDNS or `/v1/info` is trust on first use. Store it with `serverId`, and warn when it changes.
- `ws://IP:httpPort/v1/ws` is for the browser page only.

### Handshake

Every message is a JSON text frame with a `t` field, at most 256 KiB. Ignore unknown `t` values.

1. Server: `{"t":"hello","v":1,"serverId":hex64,"name","nonce":hex64,"join":"open|code|closed","now":ms,"auth":2,"hide":1,"req":1,"rep":{"v":1,"site":false}}`. `rep` is there only over TLS from server 0.13.0 ("Reports of errors" below). `auth` 2 says that the server knows the login signature that names the certificate. It is missing before server 0.4.3.
2. Phone: `{"t":"auth","v":1,"card":{card},"sig":b64,"joinProof":hex,"roomAfter":0,"membersAfter":0,"req":1}` `req` only if `hello` had it (section 9).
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
- `{"t":"urgent","env":b64}`: an urgent help request ahead of its turn, and `{"t":"reach","id","servers":n}`: how far my own request got. Both in section 9, both only after `"req":1` in `auth`.
- `{"t":"stored","id","to"}`: this server has stored the envelope. It does not mean "received".
- `{"t":"blob.ticket","req","id"}`, or the same with `"error"`.
- `{"t":"error","code","id","to"}`.

From the phone:

- `{"t":"send","env":b64}`: accepts any correctly signed envelope, **also from someone else**, so that a phone can hand over what it carried by Bluetooth. Resend the same bytes until `stored` arrives. Repeats do no harm.
- `{"t":"ack","seq":n}`
- `{"t":"blob.new","req":"any text","size":n}`

### The record of calls and devices

The owner of a server can turn on a record of who called whom and from which device. It is off until the owner turns it on, and **this record holds nothing about a person whose app has not told them**.

- While it is on, `hello` has `"log":{"v":1,"days":30}`. Without `log` there is no record.
- **Before joining,** and before the first connection after the owner turned it on, the app shows what is recorded and who sees it, and the person chooses to go on or to leave. Suggested text:
  "The owner of this server keeps a record of its members for {days} days: who calls whom, when, for how long, and whether it was voice or video; and for each connection the time, the IP and MAC address, and the phone's model, system and app version. The content of calls and messages is not recorded and the server cannot read it. Neighbouring servers do not get this record."
- After the person agrees, the app sends in `auth`, on every connection to this server, what it showed them: `"log":{"v":1,"days":30}`. With it goes `"device":{"os":"Android 16","model":"Pixel 9","app":"0.4.0"}`. Each value has at most 40 characters and may be missing. Send nothing else that identifies the phone: no serial number, advertising id, phone number or IMEI. Without `log` in `hello`, send neither field.
- The app remembers the agreement for each `serverId` with `v` and `days`, and asks again if `v` changes or `days` grows.
- When the owner turns the record on or off, the server sends `{"t":"log","log":{"v":1,"days":30}}`, or `"log":null`, to those connected. The app shows the text. If the person agrees it sends `{"t":"log.ok","log":{"v":1,"days":30},"device":{...}}`, and otherwise it disconnects.
- The server records a person only if `v` is its own and `days` is not less than its own. A person who does not agree does not connect. If an app connects without `log`, the server lets it in without recording, so the owner's list is never complete, and the control page says so.
- While connected to such a server the app shows a lasting sign, for example "This server records calls", which opens the same text.
- An app from before draft 10 ignores all this. The server lets it in and records neither its calls nor its device.

What the server does with it:

- **A call** is recorded when at least one of the two is connected to this server and that person's app sent `log`. If the other person is on another server or was not told, only "someone else" stands in their place. The server cannot see inside a call. It takes one from the traffic: media or reports in both directions make a call, any video makes it a video call, and signals for more than 3 seconds without media in return make an unanswered one. The kind byte of a `live` frame is not encrypted, so push-to-talk, which goes one way and has no reports, is not taken for a call.
- Private messages are not in this record.
- The MAC address comes from the network's own address table and is often missing. Android and iPhone usually show each Wi-Fi network a random one, so it does not prove which phone it was.
- `device` is what the phone says about itself and proves nothing. The server removes control and direction characters and shows it as plain text.
- Repeated entries are joined into one line with a count, and each person and address has a limit, so that a flood does not push out the rest.
- The record stays on this server, encrypted on its disk, and is never copied to neighbours. Only the control page on the server's own computer shows it. Each entry carries the time at which it is erased, `days` after it was written, and the owner can erase all at once.

Apart from this, **every server keeps a security log** for its owner for 30 days, also about people who were not asked: who joined, who was blocked and unblocked, refused logins with their IP address, linked computers, changed rules and updates. It is not copied to neighbours either. The first screen of the app says so in one line: "Every server keeps a security log for its owner for 30 days: who joined, who was blocked, and refused logins with their IP address."

### Reports of errors

From server 0.13.0. An app keeps its own errors on the device and can send them to the server it is connected to. Nobody has to, and the app asks first unless the person chose otherwise.

- `hello` has `"rep":{"v":1,"site":true|false}`, **only over TLS**. `site` says whether the owner currently passes reports on to the project's website. Without `rep` the app keeps the report.
- After `ready` the app sends `{"t":"report","site":true|false,"report":{...}}`. `site` is the person's own switch. Never over Bluetooth, a relaying phone, a neighbour or the plain port of the browser page, where the server ignores it.
- The server answers `{"t":"report.ok","id"}` once it is on the disk, or `{"t":"report.no","id","code"}` with `bad_report` (delete it) or `slow_down` (keep it, try again after an hour, then double, at most a day). `id` is empty if the report had no valid one. The connection stays open. The same `id` again gives `report.ok` and is stored once.
- **The report** is a JSON object of at most 12288 bytes. Unknown, repeated or differently spelled fields are refused at every level, and so is anything after the object:

| Field | Rule |
|---|---|
| `v` | 1 |
| `id` | 16 random bytes in hex, new for each report, never derived from the device or the account |
| `app` | `android`, `ios`, `windows` (Lockdown Chat for Windows). `server` is for the server itself and refused from a phone |
| `ver`, `build` | the version, and optionally the build |
| `os`, `model`, `arch` | such as `Android 16`, `Google Pixel 9`, `arm64`. At most 40 and 60 characters, without control or format characters. `model` and `arch` are optional |
| `note` | optional, what the person typed, at most 500 characters |
| `events` | 1 to 20, the newest first, each with exactly `day` (UTC), `kind` (`crash`, `error`, `hang`, `killed`), `code` (`^[a-z][a-z0-9]*(\.[a-z0-9]+){0,3}$`, at most 40), `type` (the class, at most 100), `num` (-2147483648 to 4294967295), `n` (how often, 1 to 99999) and `stack` (at most 30 frames of 160 characters) |

- A `type` or frame with an IPv4 address, a MAC address or 32 hex digits in a row is refused. This is a second net: an app never puts the text of an error into a report, because it can hold names, addresses and places.
- **Limits** in a day: 3 for a person with all their devices, 1 for someone known for less than a day, 100 for the server, half of them for people known for more than a week.
- **What is kept:** the report, `site`, and the day it came, encrypted, for 90 days, at most 500 reports or 5 MiB. Not who sent it nor from which address, and neither goes into a log. It is not copied to neighbours. The owner can still guess the sender, for example from the model. When the store is full, reports that the website already has go first, then the oldest of the most frequent error.
- **To the website:** off until the owner turns it on. Then the server posts each report whose `site` is true to `https://lockdown.chat/api/report`, one for each request, at most 20 a day, with nothing about itself or its members beside the report. It makes no request when nothing waits. Whoever carries the connection sees that this home contacts the site, and the site and its carrier see its internet address.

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

- `{"t":"area","servers":[{"id","name","hops","fp","fpSig"}],"known":n,"on":[ids],"off":[ids]}` from the server, on connection and then on every change, at most every 2 seconds. If nothing but `hops` changed, at most every 5 minutes.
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

### Message requests: who may write to me

Everything here is decided on the device of the person who receives. There is no new message on the network, and no server learns the choice. It covers every path alike: a server, Bluetooth, a radio or a courier.

**A person is accepted** when at least one of these is true:

- I sent them a private message or called them.
- I scanned their code from their own screen.
- I accepted their request.
- We had a private conversation on this device when the app got this rule. This is decided once, at the update. A stranger who wrote while the setting was `everyone` is not accepted by that.

Being a member of the same server, being in the public room, or being near does not count. Keep the accepted as a list of its own, so that deleting old messages does not make them strangers again.

**The setting "Who can write to me?"** has three values: `everyone`, `ask` (the default) and `nobody` (no one new). It concerns only people who are not accepted.

**With `ask`, what a stranger sends becomes a request:**

1. Take the message from the network as usual: `ack` to a server and `ACKS` or `ack.for` on other paths, at once. Otherwise it would be delivered again and again. This is done in the same way and at the same moment whether the message is kept, is over a limit, or comes from someone refused or blocked, so that the acknowledgement tells nothing. An app that sees an acknowledgement for its own message stops sending it again, and shows the person nothing.
2. Send **no receipt** (type 2) yet.
3. Show it apart from the conversations, under "Requests": the name, the first characters of the identity, a warning if someone accepted has the same name ("This is a different person"), and the text as plain text without links that can be pressed. For a voice message, a file, a picture or a Wi-Fi password show only the kind and the size. Do not download, play, open or preview anything, and do not show `thumb`.
4. No ringing. At most one silent notification for each person, without the content.
5. A call from a stranger does not ring and gets no answer of any kind, neither `ringing` nor `reject` nor `busy`. The caller's app ends it after 45 seconds as "no answer". It appears inside the request as a missed call. Ignore `ptt` from a stranger. The recording that follows is an ordinary message and falls under this rule.

**Limits:** 50 people, and of each the first 5 messages. Identities cost nothing, so at most 35 of the 50 may be newcomers, meaning people whose card this device got less than a day ago. When those places are taken, a further newcomer replaces the oldest one, and someone known for longer also replaces a newcomer when all 50 are taken. What does not fit is taken from the network and dropped, without a receipt later. An app may also limit the space that all requests take together, but not below 1 MB. A request is deleted after 30 days. The requests screen says how many were dropped.

**The answer:**

- **Accept:** the person is accepted, the messages move into a conversation, and their receipts go out now.
- **Refuse:** delete the request and drop what this person sends later in private.
- **Block:** the same as refuse, and also hide what the person writes in the public room.
- Writing to a refused person lifts the refusal. Someone blocked must be unblocked first.
- The settings show the refused and the blocked in one list, and each can be undone. After that the person is a stranger again, or accepted if they were before.

**With `nobody`,** messages and calls from strangers are taken from the network and dropped, and no request appears.

**The sender is told nothing.** Pending, refused, blocked and `nobody` look the same: the message stays at "stored on the server", because no receipt comes. Do not send an error or a hint. The sender's app may say under any first message to a new person: "They will see this as a request. 'Received' appears once they accept." This does not hide everything: someone who sees the other person connected and gets no receipt can guess that they were not accepted, and someone who reads the acknowledgements on the network knows that the device took the message.

A block by the owner of a server is something else: it closes that server to a person, for everyone there.

### Hidden mode

A person can turn on hidden mode: they write and call, and nobody can discover them. It hides from discovery and not from the people they contact, nor from whoever runs a server. It is off until the person turns it on.

**On servers:**

- A server that knows hidden mode has `"hide":1` in `hello`. The app then adds `"hide":true` to `auth`. While connected it can send `{"t":"hide","on":true|false}`.
- If `hello` lacks it, the server is older and would list the person. A hidden app does not log in there by itself: it says so and lets the person choose.
- The server does not send a hidden person's card in `members`, does not write it to the log that neighbours copy, and leaves the person out of `presence`, of `area` and of what it tells neighbours and radios. `path` and call signals to a hidden person are answered with `not_online`, exactly as for someone who is away.
- When a person turns the mode on, nothing announces it. Whoever has their card already keeps it and sees them as away. Neighbours forget a card after 30 days.

**What a hidden person sends:**

- Because servers do not hand out the card, the app puts it inside the encrypted text: `"card":{...}` as an extra field in type 1 and type 2, and in `offer` and `accept`. Whoever receives it checks its signature, that its `signKey` is the sender of the envelope, and that its `ts` is not older than the card they have. Then they keep it with the conversation. Every app from draft 10 must read this field, also when it is not hidden itself.
- The receiver sees the name and the identity as with anyone else, and message requests, refusing and blocking apply in the same way. There is no anonymous sending.
- Do not write to the public room while hidden, because that shows the identity to everyone. Offer to leave hidden mode first.

**How answers come back:**

- Messages wait on the servers as usual. A server accepts an envelope for someone it does not know if that person has written to its sender and the message is still held there (`keepDays`). Whoever has the card from before can always write through a server that still knows it.
- A call **from** a hidden person works in both directions: servers remember the way back for 60 seconds after each frame.
- A call **to** a hidden person: the caller is told `not_online` as if they were away. The signal is still passed on when both are on the same server, so the hidden person's app can show a missed call, without ringing and without answering. The person may call back.

**Without a server:** a hidden phone advertises nothing: no Bluetooth advertising, no `_lockdownpeer`, no Wi-Fi Direct or Aware, no name and no lasting identifier. It accepts no direct links, opens none by itself and does not ask others to carry its mail, because each link begins with the card. So it does not pass on other people's mail either. It may listen and may ask for servers, because that question holds only a random number. If the person connects to one particular phone or computer themselves, that device sees who they are: say so first.

**Say this when the person turns it on:** "Others will not find you on the radar or in the member list, and you will look away to people who know you. People you write to or call see your name. The owner of the server still sees you in the member list and in its records, and servers see who you write to. Your phone will not pass on other people's messages while hidden."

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

`{"product":"android|server|messages","edition":"public","version":"1.2.3","code":n,"at":ms,"notes":"...","files":[{"name","system","arch","size","sha256"}]}`

- `code` grows with every release: Android's `versionCode`, or 1.2.3 as 1002003 for the server and for `messages`, the program for writing from a computer. Never go back to a lower one. `android` has exactly one file.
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

**The server** installs only when its owner presses the button on the control page. It unpacks the new program beside the present one, runs it once with `-version`, closes, and renames it into the same place, so firewall rules and the automatic start stay valid. If the new one does not come up within 90 seconds, the earlier one is put back. The earlier one is kept until the new one has run for 10 minutes; if the new one is started more than 4 times without getting that far, the earlier one comes back by itself. A version must therefore keep what the version before it can read until those 10 minutes are over (0.7.0 does this with a copy). After that, going back from 0.7.0 to an earlier version is not possible.

## 7. What a server keeps on its disk

From 0.7.0 the database (`server2.db`) is encrypted. Before that it was not.

- Every value is sealed with AES-256-GCM, a new random 96-bit nonce for each write, and its place (table and key) as associated data, so that a value moved elsewhere does not open. Ids of people and servers inside keys are encrypted so that the same id gives the same bytes. That includes names, settings with the join code, network key and Wi-Fi password, the public room, the server's own keys and certificate, all logs, and who has mail from whom.
- **Not encrypted:** the number and size of entries, positions in the logs, message ids, the names and sizes of uploaded files (their content is encrypted by the sender, and the names are random), the update files, `app.apk`, the technical log files `server.log` and `server.log.1` to `.4`, and the list of this program's own errors, `problems.json`.
- **The technical log** of the last 5 starts is kept, each at most 1 MiB and none longer than 30 days. It holds addresses and short ids, stays on this computer, and is never a part of a report. Before 0.13.0 it began anew at each start.
- **`problems.json`** holds only codes, classes and numbers of errors, and functions of the program with file and line: at most 50 entries, for 30 days. When the program crashes, Go writes the raw text to `crash.txt`, which can hold parts of the memory. The next start reads the functions and lines from it and deletes it before anything else.
- **The key** is in `data.key`. On Windows it is protected by the user account (DPAPI): someone who copies the folder, or takes the disk without knowing the Windows password, cannot open it. On macOS and Linux it is a plain file that only the user can read. There it protects a copy of the database alone, and **not** someone who takes the whole folder or the whole computer. Full-disk encryption does that.
- It never protects against a program or a person who is already signed in as this user, because the server has to start by itself after a power cut.
- **If the key is lost,** or the folder is moved to another Windows account, the server stops with a message and changes nothing. It never makes a new identity on top of data that is there. The control page shows a recovery code of 56 characters. Written into `recovery.txt` in the folder, it restores the key. Once the data has opened, the server writes over that file and deletes it, because it would open the data for anyone who copies the folder.
- **Moving old data:** the first start copies `server.db` into a new file, syncs it, and only then gives it its name, so a power cut leaves the old data as it was. The old file stays for the first 10 minutes for the way back, then it is written over and deleted. On an SSD, parts of it can survive that.

## 8. Known security limits

- Whoever has the update key can offer a program to every device. It is kept outside the code. Losing it means that people must install the next version by hand.
- An update that a device refuses is not reported to anyone.
- The join rule protects one server, not the neighbourhood. Whoever joins through an open server cannot enter a server with a code, but can still read and write the public room that all linked servers share, and can write to its members.
- A server sees who writes to or calls whom, and when. It does not see private content. Its owner can turn on a record of calls and devices (section 3). The server program tells members, but a changed program could record without telling them.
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

## 9. Help requests

New in draft 11. No phone app has tried it yet. Test values are in `test-vectors.json`: `requests` holds envelopes in the order in which they arrive, with the state that counts after each one (`current`), bodies that must be shown as plain text (`plainText`), and unusual bodies that every reader must take alike (`accepted`). `offer` and `offerOff` are private envelopes from Alice to Bob.

A person publishes a public request. Everyone on the network sees it, sorted by how urgent it is. Someone offers help in private, the two talk, and the person who asked closes the request.

Categories (`c`), in order of urgency:

| Order | `c` | Meaning | A state counts as current for |
|---|---|---|---|
| 1 | `rescue` | Rescue | 24 h |
| 2 | `medical` | Medical | 24 h |
| 3 | `water` | Water | 48 h |
| 4 | `food` | Food | 48 h |
| 5 | `help` | Help | 48 h |
| 6 | `general` | General | 72 h |

The envelope itself always has a lifetime of **7 days**, for every state. The table says how long a state counts as current, reckoned from its creation time, or from the time when it arrived on this device or server if that is earlier. A date ahead of the clock is not refused for that, and it gains neither time nor a better place. Order in a list follows the same time. Which state replaces which is decided by the creation time as written, with one exception on servers and phones: between two states of which both or neither have ended, one dated more than a day ahead never replaces one that is not, and always gives way to it, whatever their `v`. Such a copy exists when a server whose clock is ahead got one with its own time ("Time" below).

`rescue` and `medical` are called **urgent** below. An unknown category is shown as `general` with its text.

**A request reaches everyone, without permission**. It does not pass through message requests, and "Who can write to me?" has no effect on it, `nobody` included. The app offers no switch that stops requests from arriving or from being listed. Only the sound can be changed ("Requests on phones").

### The request

A request is an ordinary public-room envelope (type 3), so it is signed, copied to every server and carried by every path that exists today. Its body is a `text` message with one more field:

```
{"k":"text",
 "text":"Rescue, 3 people\nHouse 14, third street\nThe stairs fell, we are on the second floor",
 "req":{"r":"9f2c51aa07be4d13","v":1,"c":"rescue","s":"open","n":3,"g":"24.71362,46.67530,20"}}
```

- `text` has up to three lines: a heading written by the sender's app in its own language, the place, the details. The place may be empty; then its line is empty. New apps draw the heading themselves from `req` and show only lines 2 and 3.
- **Why `text`:** apps and servers from before this addition show it as a normal room message and send it by slow radio. A call for rescue must not depend on everybody having updated.
- `r`: 16 hex characters, random. A request is known by (sender's signing key, `r`), never by `r` alone.
- `v`: starts at 1 and grows by one with every state.
- `s`: `open`, `helped` (somebody told the owner that they are coming), `done`, `cancelled`.
- `e`: with `helped` only, the minutes until that person said they would arrive, 1 to 240. Missing means 30.
- `n`: number of people, 1 to 999, optional.
- `g`: latitude, longitude, accuracy in metres. Optional, and only after the person pressed the location button for this request. WGS 84, five decimals.
- **Names and values are taken exactly as written here,** upper and lower case included, so that servers and apps never read one request in two ways. `REQ`, `Req` or `Text` are unknown fields, also beside the right one. When a name appears twice in one object, the last one counts. `c` and `s` are compared with the lists above and never used to look something up by name (`constructor`, `__proto__`).
- `v`, `n` and `e` are whole numbers and written without a point or exponent. A reader takes every JSON number by its value, so `1.0` and `1e0` are 1, because a browser cannot tell them apart. `1.5`, `true` and `"1"` break the rule.
- `g` holds plain decimal numbers with an optional minus sign (`^-?[0-9]+(\.[0-9]+)?$`): no exponent, no hexadecimal, no plus sign.
- Limits: place 80 bytes, details 240 bytes, whole body **500 bytes** of UTF-8. With the envelope that is 665 bytes, or 3 LoRa packets. No links are pressable. No file, picture or voice.

Receivers drop a `req` that breaks a limit and show the message as plain text. They remove control and direction characters from `text`, take no more than three lines, and check that `g` holds three numbers in range. Place and details are always drawn as the words of the person who wrote them, so that nobody can imitate a line of the app such as "Help has arrived".

#### States

Each state is a **complete copy** that replaces the earlier ones, so it does not matter in which order they arrive or which one was lost.

- A signed final state (`done`, `cancelled`) wins over every state that is not final, **whatever their `v`**, and nothing after it counts. The same account can be on two devices, and a `done` with a smaller `v` must still close the request.
- Otherwise the larger `v` wins, then the later creation time, then the smaller envelope id. `v` is at most 1000.
- Only the owner's key can change a request, because the key is part of its name. A state signed by someone else is a different request.
- If the need returns after a final state, publish a new request.
- A final state carries no place and no details. Its `text` is one line, for example "Rescue: finished".
- Keep the key of a finished request for 8 days, until the last envelope of it has expired, so that an old copy does not bring it back. At most 20 finished ones for each person; when space runs out, those of newcomers go first.
- When a request ends, apps delete its place, position and details and keep category, name and times. Servers keep the earlier envelopes until `keepDays` as with any room message. Tell the person before publishing that it cannot be taken back.

#### Time

- **Check the clock before publishing.** A phone whose clock is more than 8 days behind has its call refused today by servers and by phones. An empty battery without internet is enough for that. **The phone's own clock counts** as long as it is later than the day the app was built. One phone nearby with a wrong date must not spoil a call from a phone whose clock is right. The time of phones nearby is used only if the own clock is earlier than the build day, or if at least 3 known people agree on another time. When the app takes a time other than its own, it shows it to the person before publishing. With nothing to compare with and a date before the build day, it asks for the date and time.
- **If a server answers `expired` or `bad_time`,** the clock of that server may be the wrong one. While the phone's own clock is later than the build day, the original envelope stays as it is and goes on by Bluetooth and to every other server. The app seals a second envelope of the same state (same `v`), with that server's `now`, for **that server alone**, and does not use its time for anything after that. It shows the person the time it used. Only if the own clock is earlier than the build day does the server's time replace it.
- After three quarters of the lifetime the owner's app asks "Do you still need this?". "Yes" publishes the next `v` with a new lifetime.
- **Without an answer an urgent request does not disappear.** Someone who does not answer may be unable to. It moves to "No news since {time}" and stays there for 7 days after its last state. The other categories leave the list when their lifetime ends.
- An urgent request that is already past its lifetime when it first arrives is shown in the same place, with the sender's time, and without an alarm. Clocks can be wrong, so it is never dropped in silence.

### Offering help

"I can help" sends an ordinary **private** envelope (type 1) to the owner:

`{"k":"offer","r":"9f2c51aa07be4d13","s":"on","eta":10,"text":"I have a ladder"}`

- `eta` in minutes, optional. `text` at most 200 characters. `s:"off"` withdraws the offer.
- Offers are private, for two reasons. A public "I am helping" could be faked to keep others away from someone in danger. And who goes where is nobody else's business.
- So **only the owner's `helped` state** tells the neighbourhood that help is on its way. Until then everyone keeps seeing "Nobody confirmed yet". If the owner cannot press, more people offer than needed, which is the safer mistake.
- `helped` means "somebody said they are coming", never "help has arrived", and the screens use those words. It does not hide the request and does not stop offers.
- After `e` minutes the owner's app asks "Did anyone arrive?". "No" publishes `open`. Without an answer every app shows the request as "Nobody confirmed that help arrived" and sorts it with the open ones again. A false promise therefore calms the neighbours for a limited time only.

#### With message requests and blocking (section 4)

- An `offer` that names one of **my own** requests, which is open, helped, or ended less than 2 hours ago, does not wait under "Requests" of section 4. It is shown in the help request itself, at once. This also holds with `nobody`. After the end it arrives without a sound.
- **No receipt** goes out for an offer from somebody I have not accepted. A receipt would come for everybody except the blocked and the refused, and so tell them. The screen of the one who offers says "sent", never "received".
- It does not make the sender accepted. Until I answer, only `offer` is let through. Their other messages follow the normal rule. When I write to them they are accepted, by the rule that exists.
- Someone I blocked or refused stays so: their offer is taken from the network and dropped, with the same acknowledgement as always.
- When the request ends, the app asks "Whom do you want to keep in your chats?". Nobody is chosen at first. A person who became accepted only because I answered them about this request becomes a stranger again unless I choose them.
- The other way round, a person **to whom I offered help** is accepted on my device only until their request ends or runs out, or I withdraw the offer. If I still have an offer standing on another open request of the same person, it lasts until that one is over too. Then they are again what they were before, a stranger, refused or blocked. Whoever I write to after the end is accepted for good, by the rule that exists. The browser page of server 0.8.0 does not do this yet: there they stay accepted.
- One offer from each person; a newer one from them replaces their own. Offers do not push each other out, because the one pushed out may be the real rescuer: keep up to 200 names, and the text of the first 30. When the 200 are full, somebody I accepted, then somebody known for more than a day, takes the place of a newcomer. The list shows them in that order too.
- **Sound for offers** to an urgent request: one ring for each person, and after 3 rings from newcomers the rest of the newcomers raise a silent count. Offers to other categories are silent notifications. A newcomer's offer is marked "New on this network".

#### With hidden mode

- A hidden person cannot publish a request, because it shows who they are. The app offers: "Leave hidden mode and publish". It does not turn hidden mode on again by itself.
- Somebody who turns hidden mode on while a request of theirs is open is told that it still shows their name and place, and is offered to finish it first.
- A hidden person can offer help. The card goes inside the encrypted text as in section 4, and only the owner of the request sees them.

### Requests on servers

Server 0.7.0 and earlier pass requests on as they are, but keep only the last 2000 room messages, so a busy room can push a call for rescue out. From 0.8.0:

1. **`"req":1` in `hello`** says that the server knows this section. A phone that knows it then puts `"req":1` in `auth`, **and only then**: servers before 0.8.0 use that name for a text and refuse the login. Such a phone still publishes its requests there, as the room messages they are.
2. **A store of its own.** The newest state of every request stays in the room until it runs out, however many messages follow, and every phone gets it as an ordinary `room` message, also one that knows only draft 10. An urgent request stays 8 days from its creation, another one as long as its state counts, a final state 8 days. A state that was replaced is no longer handed out. A server keeps at most 3 unfinished requests of one person and 500 in all, and 20 finished ones of one person and 2000 in all. These hold for a request that was open here before too: when it ends it needs a place among the finished ones, and without one it leaves the store. A fourth one replaces the oldest of the same person, and one that is not urgent never replaces one that is.
3. **When 500 are reached:** newcomers give way before people known for more than a day. An urgent request replaces a newcomer's that is not urgent, one from somebody known also replaces an urgent one of a newcomer, and then one of somebody known that is not urgent. Among newcomers the newest one of whichever neighbouring server or address brought most of them goes. Newcomers that come through one neighbouring server hold at most 125 places, and so do newcomers behind one address of this server. A request that finds no place is still passed on and shown as an ordinary room message.
4. **Order.** To a phone with `"req":1` the server sends `{"t":"urgent","env":b64}` ahead of everything that waits: after `ready` and before the cards, the mail and the room, and later whenever a new one arrives. It sends the newest state of each urgent request that has not ended and that this phone has not yet read past in the room, at most 200, preceded by a `members` page without `seq` that holds the cards of their senders. `urgent` has no `seq` either. The same envelope comes again as `room`, and phones ignore repeats as always. Calls keep their place on the link.
5. **Between servers** `{"t":"urgent","list":[entries]}` carries the log entries of urgent requests ahead of the logs, at most 200 after linking and then each new one at once. An entry is the same as in `entries`, with its signature. The receiver passes on what is new to it. The entry comes again in its log, where it is stored as usual. Servers before 0.8.0 ignore this message.
6. **An allowance of its own.** 12 states an hour from one sender, 3 of them for new requests, do not count against the message limits, so that somebody who chatted a lot can still call for help. The last 3 of the 12 are kept for states that end a request. Newcomers behind one address share 60 an hour, and people known for more than a day are outside that. Beyond the allowance a request counts as an ordinary room message. If it is refused as one (`slow_down`), the app keeps trying and shows "Not sent yet". What comes from phones, Bluetooth and radios is counted together. What neighbours pass on was counted there and is not counted again.
7. **Slow radios.** An urgent request up to 700 bytes goes before private mail, from the 8 percent share. Urgent requests take at most half of that share, and newcomers at most half of that half. Turns go round by the server that stored the request, not by identity. At most 2 new states an hour from one sender; the newest state waits and is not thrown away, and a final state is outside this limit if the opening went out on this radio or was confirmed there. An end whose opening is not known there is sent last, after the repeats. If no device confirmed having received it, it is sent again at most 3 times, 10 minutes apart, but only once every waiting request has been sent. The other categories use the 2 percent share, ahead of plain text. Calculated, not measured: about 6.5 seconds of air for one request with the usual LoRa setting, so 44 an hour would fill the whole 8 percent.
8. **How far it got.** `{"t":"reach","id":envelope id,"servers":n}` to the owner's phone, at most every 10 seconds and only when `n` changed. `n` counts this server and the directly linked servers that announced having it (`have`), not those further away and not those before 0.8.0, which do not tell the server a log comes from how much of it they have. A server whose owner hid the request does not count itself. Only the server on which the state was written can count. The app writes "Copied to n computers" and beside it that this does not mean anyone has read it. A neighbour could announce it falsely.
9. **The owner of a server** gets a page with the requests, and can hide one or block a person **on this server only**. Hidden means: not handed to phones here. It is still copied to neighbours, so that one house cannot silence a call for help for the whole neighbourhood. The page says this. Hiding goes into the security log.
10. **A person whom the server has blocked** is refused there for requests too (`blocked`, `blocked_sender`). Their app says "This server refused your request" and at once tries Bluetooth, other phones and other servers, without being asked.

**Every limited list that gives priority** (the 200 on connection, the 200 that a phone carries, the share of a slow radio) takes requests that have not ended first. The end of a request gets priority only where its opening is known in the same place. Otherwise invented ends would fill the list.

### Requests on phones

- **Alarm.** Urgent: own sound and vibration. `water`, `food`, `help`: silent notification. `general`: none. The person can set each category to sound or silent, and never to "off". Ask the system for no more than it allows; the phone's own silent mode wins unless the person changes that in the phone's settings.
- One alarm for each request, at its **first urgent state**: a request that turns from `food` into `medical` rings then. People known for more than a day can ring 3 different requests an hour, newcomers one.
- Three separate allowances, so that false calls do not silence real ones: people I accepted always ring; people known for more than a day have 5 alarms in 10 minutes; newcomers have 5 of their own. Past it, silent notifications with a count. Everything still appears in the list.
- An alarm shows category, place and name. On a locked screen it follows the phone's setting for private content.
- **At most 3 open requests** of one person are shown, the newest ones; an urgent one is never pushed out by one that is not.
- A known newcomer (card received less than a day ago) is marked "New on this network". Not hidden: in a disaster most people are new. Within one category, people known for longer come before newcomers.
- The room shows a request as one line that opens it, only for its first state.
- **Bluetooth and direct links:** offer urgent requests first in `HAVE`. A relaying phone keeps the newest state of urgent requests even when its store for strangers is full, up to 200, at most 3 of one sender. Newcomers give way first.
- "Hide this request" works on this device only, for one request.
- **A request from someone I blocked**: an urgent one is listed without any alarm, showing only category and place, with "You blocked this person". The details open when pressed. The other categories from that person are not shown. An app that drops envelopes of blocked people before reading them has to make this one exception: read a type 3 envelope far enough to see an urgent `req`, at most 3 open ones of that person, and carry those for others like any urgent request.
- The browser page cannot read the position, because browsers allow that only on secure pages, and it can ring only while it is open. It offers the written place.

### What help requests do not do

- It does not contact an ambulance, the civil defence or any authority, and it cannot know whether somebody comes.
- Anyone can publish a false request. A signature proves which identity wrote it, not that it is true, and identities cost nothing. Whoever made many a day earlier counts as known. On the first day of a network everybody is new. There is no complete remedy for this.
- Whoever holds the network key, or runs a server, can hold a request back from phones that depend on that server.
- The place in a public request is visible to everybody on the network and to every server, and stays in their storage until it expires.
- A phone whose app is closed by the system gets no alarm.

## 10. Several devices of one person: servers

Not released. Draft 12 describes it as a whole. This section says what a server does.

`hello` has `"dev":1`. An app that knows this section answers `"dev":1` in `auth`, and gets lists of devices.

### Logging in

- `auth` may hold `"devs":{"list":{...},"cards":[...]}`, the newest list the app has, with the cards of those in it. **A linked device should always send it, with the card of the account:** the server may never have heard of the person. A server that has a newer list goes by its own.
- `auth` may hold `"devsAfter"`, the last `seq` the app got.
- The join rule counts for the person. If the person was let in here before, their devices need no code. If a device enters with the code, the person has been let in.
- `ready` has the id of the device. In `members`, `presence`, `area` and the page of the owner only the person appears. `presence` is on while any device is connected.

### Lists

- `{"t":"devs","list":[{"list":{...},"cards":[...]}],"seq":n}` after `members` and on every change. A list that stands without `seq` answers an old one. The app checks everything itself.
- `{"t":"devs.get","id":hex64}` asks for the list of one person. The answer is `devs` with that `id` and without `seq`. Its `list` is empty if the server has none, or if the person is hidden.
- `{"t":"devs.put","list":{...},"cards":[...]}` publishes a list, or newer cards with the same list. Only a device in the list may send it. The answer is `{"t":"devs.ok","n":n}` or an error:

| Code | Meaning |
|---|---|
| `bad_devs` | Malformed or wrongly signed, a card that does not belong to the list, or a list older than 35 days |
| `old_devs` | The server has a newer list. It sends it right after this error. |
| `is_account` | A device in the list is a person of its own on this server, and there is no statement that joins the two accounts. Send the statement first. This does not apply to a device that is in the saved list already. |
| `slow_down` | More than 10 changes of a list in a day, or 20 new cards |

- `device_removed` closes the connection of a device that is no longer in the list. The mail that waited for it is erased. The app must not try again by itself with this identity.
- A device sends its new card with `devs.put` or by logging in again.
- With several devices a connection may send 600 envelopes at once and then 5 a second. The other limits are charged to the device and to the person.

### Hidden mode

The person is hidden while any device asks for it, with `"hide":true` in `auth` or by `hide`. The server remembers this for each device, so every device has to turn it off. The list of a hidden person stays on this server and goes only to their own devices.

### The meeting place

A new device sends `"link":1` in `auth` with its own identity and needs no code. The server answers `{"t":"ready","id":...,"name":...,"link":1}` and stores nothing. Any frame other than those below ends the connection.

- `{"t":"link.open","r":"8 characters","w":"new"}` from it, and `"w":"has"` from the first device of the person, on its ordinary connection. The characters are `ABCDEFGHJKMNPQRSTUVWXYZ23456789`.
- Answer: `{"t":"link.open","r":"...","met":false}`. When the second one comes, both get it with `"met":true`.
- `{"t":"link","data":b64}`, at most 64 KiB, and 4 MiB in one place.
- `{"t":"link.end","why":"..."}` from either side, and from the server with `time`, `left`, `closed`, `too_much` or `bad_request`. `why` is up to 40 letters a to z and `_`.
- Errors: `link_busy`, `link_full`, `not_primary` (only the first device can link), `slow_down`, `bad_request`. After an error the server closes a connection with `"link":1`.
- One address can have 5 connections with `"link":1` at a time.
- A place closes after 2 minutes without a second device and 10 minutes after it came. A connection with `"link":1` has 30 seconds to name its place.

### Joining two accounts

- `{"t":"merge.put","merge":{"from","to","ts","sigFrom","sigTo"}}` from a device of either account. Both must have published a list before, which may be empty. **First the statement, then the list of `to` that names `from`.** The consent of `from` in that list has the `ts` of the statement: if the statement is stopped, consents up to that time do not count. Stopping: `{"t":"merge.stop","stop":{"from","to","ts","by","sig"}}`.
- The answer is `{"t":"merge.ok"}` or an error: `bad_merge`, `no_devs`, `merge_circle` (`from` or `to` already belongs to another account), `is_merged` (it was carried out), `merge_stopped` (this statement was stopped long ago; sign a new one), `hidden` (one of the two asks not to be found; the statement would go to everyone, so both have to be visible when it is made), `unknown_merge` (a stop for a statement that this server does not have), `slow_down` (10 statements in a day from one person, 5 open ones for one account). Stops have no limit of their own.
- Apps get statements and stops in `"merges":[{"merge":{...}},{"stop":{...}}]`, next to `list` and `cards` in `devs`, for both accounts.
- A server waits 72 hours after it first saw the statement. It counts only the time during which it is running, by a clock that nobody can set, and looks every 10 minutes. On a computer that is switched off at night it takes more days, and two servers can finish at different times. Then it joins the accounts when exactly one statement for `from` stands and the list of `to` names it. Before that nothing changes: `from` stays a person and logs in as one.
- From then on `from` is a device of `to` for limits, blocks and the join rule, for good. If either was blocked, both are. Mail for `from` still arrives. Its card and its presence stay visible under the old id to apps without `"dev":1`, and its presence to all.
- If `from` leaves the list later, it can no longer log in, and does not become a person again. Limits then count for it alone, and blocks still for both.

### Between servers

An entry of kind `devs` has `d` = `{"list":{...},"cards":[...]}` as text, at most 32 KiB. It counts only if the card of the account is known. For two lists the newer one counts, and for each device the card with the larger `ts`. If two accounts name one device, the later consent counts. The entry is written again after 3 days when a device logs in. The card of a linked device is written as `member` only when the device writes in the public room.

An entry of kind `merge` has `d` = `{"merge":{...}}` or `{"stop":{...}}`. It is written again together with the list.
