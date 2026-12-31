<!-- server 0.10.1 -->
**Privacy fixes. Everyone who runs an earlier version should update:**

- The server no longer announces the name of the computer on the local network.
- The chat page in the browser removes the place, time and device from pictures before it sends them. When it cannot, and for videos, it asks first. GIF files and other files are sent as they are.
- Pictures already sent from the chat page with earlier versions still contain these details.

**Before you update:** the first start encrypts your stored data. For 10 minutes you can still go back to 0.6.0. After that the unencrypted data is erased, and earlier versions no longer start with it. If you may want to go back later, stop the server and copy its data folder first. That copy is not encrypted, so keep it safe. If you go back to 0.6.0, messages and members that were added while 0.10.1 ran are not there, and they do not return when you update again. A browser may also miss a few public messages that arrive next.

New since version 0.6.0 (the versions between were not published):

- **Messages from a computer.** The same program can also be used to write to people, with an account of its own. On a computer without a server it opens for messages at the first start. Next to a server, press "Open messages" in the settings of the control page. The two run separately, each with its own data. There are no calls from the computer yet, and an account works on one device at a time.
- **Help requests:** rescue, medical, water, food, help and general, in the browser page. A request reaches everyone on the neighbourhood network, goes ahead of ordinary messages, and stays listed until it is finished or runs out. Offers of help are private. **Requests do not reach ambulance, fire or any other official service.**
- The control page has a Requests page, where the owner can hide a request on this server.
- **A lock for the control page**, off until you turn it on: a PIN or a password, and face or fingerprint if you like (not on Linux). The server keeps running while the page is locked, and the recovery code opens it if you forget. The lock keeps other people at this computer out of the page. It does not stop someone who uses your own account and changes the program's files.
- The control page opens at `http://localhost` instead of `http://127.0.0.1`.
- On Windows, no other program can take the server's port on this computer.
- **Message requests.** In the browser page, the first message from someone new waits until you accept, refuse or block. "Who can write to me?" lets you choose who reaches you.
- **Hidden mode.** While it is on, you are not in the member list and you look away to others. People you write to see your name, and the server owner still sees you. It does not make you anonymous.
- **Security page.** A log of who joined, blocks, refused logins and changed rules, kept for 30 days.
- **Record of calls and devices.** Off until the server owner turns it on. It keeps who called whom, when, and the address and device details of each connection. Members are told first, and those who do not agree are not connected. It never holds messages or the sound or picture of calls. Apps that do not know about it connect without being recorded, so the list may be incomplete.
- **Stored data is encrypted.** Write down the recovery code from the Security page. On Windows you need it after Windows is installed again, or on another computer. On macOS and Linux the key is a file in the data folder, so also use the system's own disk encryption.
- A fix for a rare fault that could end the server program when a message arrived while its data file was growing. Version 0.6.0 has this fault too.
- Fixes for repeated messages, and an updated privacy policy.

To update, stop the server, put the new program in place of the old one, and start it. The first start can take a while if you have a lot of stored data.

The Android app has no public download yet. Phones use the chat page in their browser.

**This is an experimental pre-release.** This version was not tried on a real Windows computer. It was tested with 50 servers and 500 simulated phones on one Linux computer, and in Chromium. Messages, a picture, a help request and the lock were tried between simulated computers in Chromium on Linux. Updating from 0.6.0 with a small set of test data kept the data on Linux, and so did going back within the first minutes. On one real Windows computer, test data was kept from 0.6.0 to 0.7.0 and from 0.7.0 to 0.8.0, and a rescue request went through to its end. Not tested: Bluetooth and Wi-Fi search from the computer, the messages program with real phones, Firefox, real Windows Hello and Touch ID, a real Mac, Safari, linked servers in real houses, help requests on a phone, and real Bluetooth, hotspot, LoRa or two-way radio hardware. No independent expert has reviewed the encryption. Do not rely on it where exposure of your messages would put you or others in danger.

A join code protects one computer only. The public room is shared by all linked computers, so anyone who joins through an open computer can read and write there.

| System | File |
|---|---|
| Windows 10 or 11 | `lockdown-server-windows.zip` |
| Windows on ARM | `lockdown-server-windows-arm.zip` |
| Mac with an Apple chip | `lockdown-server-mac-apple.tar.gz` |
| Mac with an Intel chip | `lockdown-server-mac-intel.tar.gz` |
| Linux | `lockdown-server-linux.tar.gz` |
| Raspberry Pi, 64-bit | `lockdown-server-raspberry64.tar.gz` |
| Raspberry Pi, 32-bit | `lockdown-server-raspberry32.tar.gz` |

The files are not signed with a developer certificate, so Windows and macOS show a warning. Compare your file with `SHA256SUMS.txt`. Setup steps are in the [server guide](https://github.com/Abdullahsm366/lockdown-chat/blob/main/server/README.md).

Copyright 2026 Abdullah sm. GPL-3.0.
