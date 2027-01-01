# Lockdown Chat server

This source builds two programs. **Lockdown Server** is the server of a house, for Windows, macOS and Linux. **Lockdown Chat** is the app for writing from a computer, for Windows only so far; it has [its own section](#lockdown-chat-for-windows). Either one works without the other.

The server stores and delivers messages for nearby phones without internet, and joins the other servers of a neighbourhood into one network. Its control page opens in the computer's own browser.

## Start

| System | File | Steps |
|---|---|---|
| Windows 10 or 11 | `lockdown-server-windows.zip` | Extract all, then open the program. If SmartScreen warns you, choose More info, then Run anyway. When the firewall asks, allow **private** networks. |
| Windows on ARM | `lockdown-server-windows-arm.zip` | The same. |
| Mac with an Apple chip | `lockdown-server-mac-apple.tar.gz` | Extract and open. If macOS blocks it: System Settings, Privacy & Security, Open Anyway. |
| Mac with an Intel chip | `lockdown-server-mac-intel.tar.gz` | The same. |
| Linux | `lockdown-server-linux.tar.gz` | Extract, then run `./lockdown-server-linux`. |
| Raspberry Pi, 64-bit | `lockdown-server-raspberry64.tar.gz` | As on Linux. |
| Raspberry Pi, 32-bit | `lockdown-server-raspberry32.tar.gz` | As on Linux. |

Official downloads are on this repository's Releases page only. The warnings appear because the files are not signed with a developer certificate. Compare each file with `SHA256SUMS.txt`.

On Windows the program has no window. The control page opens in the browser, and the server keeps running after you close it. To open the page again, start the program again. To stop the server, use "Stop server" on the page.

## First try

1. Put the computer and the phones on the same Wi-Fi. It does not need internet.
2. Scan the QR code on the control page with a phone's camera, or type the address in its browser.
3. Enter a name and start.

The server also broadcasts its name and address on its networks, and over Bluetooth while that is on, so that phones with the app find it by themselves. For browsers it answers to a name that stays the same, such as `http://lockdown-3fa2c1.local`, which most phones can open. The control page shows it. You can hide the name, or turn all broadcasting off, under "Settings". A name can be copied, so someone who joins without the code should compare the check number there with the one on their phone.

If the address does not open on a phone:

- Turn mobile data off for a moment. Some phones leave a Wi-Fi network that has no internet.
- Check that Windows treats the network as private and that the firewall allows the program, for UDP too.
- Turn off AP isolation in the router, and do not use its guest network.

## Wi-Fi, cable, Bluetooth and radio

The server answers on every cable and Wi-Fi network the computer is connected to, at the same time. The control page can also do the following, if the owner presses the button. Phones cannot reach these controls.

| | Windows | Linux (NetworkManager) | macOS |
|---|---|---|---|
| Show nearby networks | Yes. Windows 11 may ask for location permission | Yes | No |
| Connect to a network | Yes | Yes | By typing its name |
| Broadcast a network without a router | If the Wi-Fi card supports Wi-Fi Direct | If the card supports it | No |
| Exchange messages with nearby phones by Bluetooth | Yes, needs Bluetooth LE | Yes, needs BlueZ | No |
| LoRa radio with Meshtastic, on USB or the network | Yes | Yes | Yes |
| Two-way radio through a KISS modem, such as Dire Wolf | Yes | Yes | Yes |

Bluetooth is off until you turn it on. It carries messages and not calls or files.

All of these work at the same time, and the server is the bridge between them: a message that arrives by one goes on by the others, once. The control page shows for each whether it works, is off, or needs a device.

**LoRa and two-way radio** need extra hardware: a LoRa radio with the Meshtastic firmware and its region set, or a two-way radio with a KISS modem (for example the free Dire Wolf program and a sound cable). Add them on the page "Connections", under "LoRa" or "Two-way radio". Nothing is sent by radio before you do. They are very slow, so they carry short messages only:

- A private message goes by radio when the person is on none of the linked computers. If that person was never heard by radio, it waits 10 minutes first.
- Short messages of the public room go too, in a small share of the time. When the room is busy, most of them stay on the network.
- Voice messages, video, pictures and files stay on Wi-Fi and cable. The short notice about a file in a private chat can arrive by radio before the file itself can be opened.
- A Wi-Fi password that you share in a private chat is a short message too, and goes by radio encrypted.
- Names, keys and public messages can be read by anyone in range. Private messages stay encrypted, but others can see who sends to whom.

On Linux, a radio on USB needs your user in the group `dialout` (on some systems `uucp`).

**One Wi-Fi card** usually cannot be on a network and broadcast its own at the same time. Use a cable for one of the two, or a second Wi-Fi card.

The browser page sends text and files, shares a Wi-Fi password with one person if you choose to, and plays voice messages, sound and video that others send. Use it on a network you trust: it has no encryption between the browser and the server's page, so whoever controls the network could change it. It cannot record or call, because browsers block the microphone on a page without a trusted certificate. An upload that breaks off goes on from where it stopped.

**Not yet tried on real hardware:** Wi-Fi control, broadcasting and Bluetooth were tested with simulations only. LoRa was tested against a program built on the official Meshtastic library, and packet radio with two Dire Wolf modems joined by sound, without radios.

## Help requests

Anyone on the network can ask for help: rescue, medical, water, food, help or general. A request is public. It reaches everyone without permission, on every linked computer, and goes ahead of ordinary messages. Whoever can help presses "I can help", and only the person who asked sees that offer.

- **It does not reach an ambulance, the fire service or any authority**, and nobody can promise that someone comes.
- The page "Requests" of the control page lists them, the most urgent first. You can hide one, or block the person who wrote it, on your own server only. The rest of the neighbourhood still sees it.
- A false request is possible. The limits are 3 open requests for one person, and a shared allowance for people new to the network.
- "Copied to 4 computers" counts this server and the servers linked directly to it that have version 0.8.0 or later. It does not say that anyone has read it.
- The chat page in the browser can ring only while it is open. Phones with an app from before help requests show them as messages in the public room.

## Join the servers of a neighbourhood

1. On the first server's control page, open "Neighbours", then "My neighbour wants to join me", and copy the key.
2. On every other computer, enter it on the same page under "I want to join my neighbour".
3. Computers on one network find each other. If one does not appear, enter its address under "A computer does not appear?".
4. Give every server at least two neighbours, so that the neighbourhood does not split when one is switched off.

The computers must be able to reach each other: by routers, repeaters, cables or outdoor antennas between the houses.

## Keep it running

"Start with the computer and keep it awake", under "Settings", is off until you turn it on. It adds the program to your own sign-in list and holds off idle sleep. Turning it off removes both. After a power cut the program starts when someone signs in. Closing a laptop's lid can still put it to sleep.

Reserve the computer's address in the router's settings (DHCP). If the address changes, people who use the browser page cannot open their accounts at the new address. Their way back is the account text, which they must save **before** the change under "Move my account", or the old address: give it back to the computer and the accounts return.

"Only people with the join code" protects one computer. Someone who joined through another computer needs this code here too. The public room is shared by all linked computers, so an open computer lets its people read and write there.

## Options

`-data folder` `-port 7480` `-tls-port 7443` `-keep-days 7` `-no-browser` `-port80=false` `-discovery=false`

The data folder is `%AppData%\LockdownChatServer` on Windows, `~/Library/Application Support/LockdownChatServer` on macOS and `~/.config/LockdownChatServer` on Linux. It holds the server's keys. Do not send it to anyone.

## Lockdown Chat for Windows

This is a program of its own: `lockdown-chat-windows.zip`, or `lockdown-chat-windows-arm.zip` for Windows on ARM. Extract it to a folder that stays, then open the program. It has an account on this computer, opens in the browser on this computer only, and keeps its data in `%AppData%\LockdownChat`, apart from the server's.

- **On the same computer as Lockdown Server** both run at once, and either one can be closed or deleted without the other. The computer has one Bluetooth and one hotspot. While the server runs they belong to it, and it passes the messages on. When it is closed, Lockdown Chat uses them itself.
- **From 0.11.0 or earlier**, where one program did both: start Lockdown Chat once. It closes the messages in the earlier program and takes over the account and the messages. Nothing is copied or lost. If the messages are locked, unlock and close them first. Until you do this, the server program still opens them.
- **Updates** come from the server it is connected to. Or close it and put the new file in place of the old one. Each program takes only its own updates.

- **Calls and voice messages** need a browser that can encode sound and pictures itself, such as Chrome or Edge, and a server. They do not go over Bluetooth.
- **Several devices:** "My account" links up to four more devices to an account. Messages arrive on all of them. A phone can be linked when its app offers it.
- **Joining two accounts** of one person counts after at least three days, and until then either device can stop it.

## Security

The "Security" page of the control page has these things, for this computer only:

- **The lock of the control page** is off until you turn it on. Choose a PIN or a password, and add face or fingerprint if you like; either one opens the page. The page locks by itself when it is not used, and while it is locked the server keeps running. Face and fingerprint work through Windows Hello or Touch ID, at the address `http://localhost`, not on Linux. After five wrong attempts you have to wait, longer each time. If you forget the PIN, the recovery code opens the page and turns the lock off. The lock keeps other people at this computer out of the page. It does not stop someone who uses your own account and changes the program's files.
- **The security log** is always on: who joined, blocks, refused logins, changed rules, linked computers and updates. Entries are erased after 30 days.
- **Calls and devices** is off until you turn it on: who called whom, when, for how long, voice or video, and the IP address, MAC address, model, system and app version of each login. Members are told in the app and must agree before they connect. Apps from before this version connect without being recorded, so the list is never complete. Calls and messages themselves are never recorded, and the server cannot read them.
- **Stored data** is encrypted. On Windows the key is tied to your Windows account. **Write the recovery code down**: you need it after Windows is installed again, or on another computer. On macOS and Linux the key is a file in the data folder, so use the system's own disk encryption against theft.

To move the server to another computer: stop it, copy the whole data folder, and start the program there. From Windows, first put the recovery code in a text file named `recovery.txt` in the copied folder. The program deletes that file once the data has opened. Never run both copies at the same time.

When you update from 0.6.0 or earlier, the first start encrypts the old data. For 10 minutes you can still go back to the earlier version. After that the unencrypted file is erased, and earlier versions no longer start with this data.

## Offer the Android app

To offer it to phones without internet, name its file `app.apk` and put it next to the program, or in the data folder. The file in the data folder is used first.

## Build

You need Go 1.27.5 or later. Nothing else is needed: the pages and the bundled browser code are in the repository.

```
./build.sh              # every system, into dist/
go test -short ./...    # without the simulation of 50 servers
go test ./...
```

- Browser crypto, only if you change it: `cd webcrypto && npm ci && npm run build`. `go test` compares it with the Go code.
- The link with the Android app's own code: see `dev/kotlin-link`.
- Protocol: `docs/PROTOCOL.md`.
- Languages: the pages open in the language of the browser, and a menu changes it. To add a language, add one file `web/lang/<code>.json` such as `web/lang/es.json` and build again:
  `{"name": "Español", "dir": "ltr", "text": {"Join": "Entrar"}}`. Use `"dir": "rtl"` for right-to-left languages. The keys are the English texts of the pages, and a missing one stays in English. A text with a count has one key for each plural form of the language, such as `"{0} people|one"` and `"{0} people|other"`, with the names that `Intl.PluralRules` uses. `go test -run TestLanguage .` lists what a file lacks. Translated legal pages go in `web/legal/<code>/`.

## Updates

A server passes new versions of itself, of Lockdown Chat for Windows and of the Android app to linked servers and to phones, without internet. To bring one in, download `lockdown-update-….zip` anywhere, then use **Add an update file** under "Settings", or put it next to the program before starting it. One house is enough for the whole neighbourhood. Installing always needs the owner's click.

The program never looks for updates on the internet.

## When something goes wrong

The server and the apps note their own errors: a code, the class and number of the error, and the place in the program. The text of an error is left out, because it can hold names and addresses. "Settings" > **Problem reports** shows what the apps of members sent, and lets you make a report about the server itself. You see the whole content before it is kept.

Reports stay on this computer. Only if you turn on **Send reports to lockdown.chat when there is internet** does the server pass them on, at most 20 a day. That is the only time it contacts the internet by itself: your internet provider can then see that your home contacts lockdown.chat, and the site and its carrier, Cloudflare, see your internet address.

The technical logs of the last 5 starts are in the data folder (`server.log`, `server.log.1` and so on), none older than 30 days. They hold addresses and are never sent.

Making an update (the private key is not in this repository):

```
sh build.sh
go run ./tools/release sign -key release.key -product server -version 1.2.3 -notes "What is new" -out server.release.json dist/lockdown-server-*
go run ./tools/release sign -key release.key -product messages -version 1.2.3 -notes "What is new" -out messages.release.json dist/lockdown-chat-windows*.zip
go run ./tools/release sign -key release.key -product android -version 1.2.3 -code 7 -out android.release.json lockdown-chat-1.2.3.apk
go run ./tools/release bundle -out lockdown-update-1.2.3.zip -dir FOLDER_WITH_THE_FILES server.release.json android.release.json
go run ./tools/release check lockdown-update-1.2.3.zip
```

Put the release of Lockdown Chat in a file of its own, such as `lockdown-chat-update-1.2.3.zip`: servers up to 0.11 refuse a file with a product that they do not know.

A fork has to put its own public key in `releases/keys.go`: `go run ./tools/release keygen -out FOLDER` makes a pair.

## Privacy and terms

The pages in `web/legal` are part of the program, and the control page and chat page link to them.

## License

Copyright 2026 Abdullah sm. GPL-3.0. Licenses of the bundled components are in `LICENSES.txt`. The fonts are under the SIL Open Font License, included beside them.
