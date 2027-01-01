<!-- server 0.13.0 -->
**Privacy fixes. Everyone who runs an earlier version should update:**

- The server no longer announces the name of the computer on the local network.
- The chat page in the browser removes the place, time and device from pictures before it sends them. When it cannot, and for videos, it asks first. GIF files and other files are sent as they are.
- Pictures already sent from the chat page with earlier versions still contain these details.

**Before you update:** the first start encrypts your stored data. For 10 minutes you can still go back to 0.6.0. After that the unencrypted data is erased, and earlier versions no longer start with it. If you may want to go back later, stop the server and copy its data folder first. That copy is not encrypted, so keep it safe. If you go back to 0.6.0, messages and members that were added while 0.13.0 ran are not there, and they do not return when you update again. A browser may also miss a few public messages that arrive next.

New since version 0.6.0 (the versions between were not published):

- **Lockdown Chat for Windows: messages from a computer.** A program of its own, with an account of its own. It works with or without a server, and next to Lockdown Server on the same computer. Either one can be closed or deleted without the other. On Mac and Linux only the server is available for now.
- **Calls and voice messages from the computer**, with sound or picture, through a server. They need a browser that can encode sound and pictures itself, such as Chrome or Edge.
- **One account on several computers.** Link up to four more under "My account". Each has keys of its own, and new messages arrive on all of them. A phone needs the Android app 0.8.0 or the iPhone app 0.4.6 or later, and neither has a public download yet.
- **Joining two accounts of one person.** It counts after at least three days during which the server runs, and until then either device can stop it. It cannot be undone.
- **Help requests:** rescue, medical, water, food, help and general, in the browser page. A request reaches everyone on the neighbourhood network, goes ahead of ordinary messages, and stays listed until it is finished or runs out. Offers of help are private. **Requests do not reach ambulance, fire or any other official service.**
- The control page has a Requests page, where the owner can hide a request on this server.
- **A lock for the control page**, off until you turn it on: a PIN or a password, and face or fingerprint if you like (not on Linux). The server keeps running while the page is locked, and the recovery code opens it if you forget. The lock keeps other people at this computer out of the page. It does not stop someone who uses your own account and changes the program's files.
- **Problem reports.** The programs note their own errors: a code, the kind and number of the error, and the place in the program, never its text. A crash is told about at the next start. In Lockdown Chat you see the whole report before you send it to the owner of your server, unless you choose to send automatically. The owner reads and deletes reports under "Settings". **The server passes reports on to lockdown.chat only if its owner turns that on.** That is the only time it contacts the internet by itself, and the site, its carrier Cloudflare and your internet provider can see it.
- The technical logs of the last 5 starts stay on the computer, none older than 30 days. They are never sent.
- The control page opens at `http://localhost` instead of `http://127.0.0.1`.
- On Windows, no other program can take the server's port on this computer.
- **Message requests.** In the browser page, the first message from someone new waits until you accept, refuse or block. "Who can write to me?" lets you choose who reaches you.
- **Hidden mode.** While it is on, you are not in the member list and you look away to others. People you write to see your name, and the server owner still sees you. It does not make you anonymous.
- **Security page.** A log of who joined, blocks, refused logins and changed rules, kept for 30 days.
- **Record of calls and devices.** Off until the server owner turns it on. It keeps who called whom, when, and the address and device details of each connection. Members are told first, and those who do not agree are not connected. It never holds messages or the sound or picture of calls. Apps that do not know about it connect without being recorded, so the list may be incomplete.
- **Stored data is encrypted.** Write down the recovery code from the Security page. On Windows you need it after Windows is installed again, or on another computer. On macOS and Linux the key is a file in the data folder, so also use the system's own disk encryption.
- A fix for a rare fault that could end the server program when a message arrived while its data file was growing. Version 0.6.0 has this fault too.
- Linked neighbourhood servers with an earlier version keep working, but do not know about linked devices.
- Fixes for repeated messages, and an updated privacy policy.

To update, stop the server, put the new program in place of the old one, and start it. The first start can take a while if you have a lot of stored data.

Keep the same folder and file name. If you put the new program in another folder and "Start with the computer and keep it awake" was on, turn it off and on again under "Settings". Otherwise the old program is the one that starts at the next sign-in, it cannot open the encrypted data, and the server stays off.

The Android app has no public download yet. Phones use the chat page in their browser.

**This is an experimental pre-release.** The project's owner runs Lockdown Server and Lockdown Chat 0.13.0 on a real Windows computer and reports that they work. The report is general, so single features are not confirmed. It was also tested with 50 servers and 500 simulated phones on one Linux computer, and in Chromium. Messages, a picture, a help request and the lock were tried between simulated computers in Chromium on Linux. Linking, joining accounts and calls were tested between simulated computers, not with a real microphone and camera. Updating from 0.6.0 with a small set of test data kept the data on Linux, and so did going back within the first minutes. On one real Windows computer, test data was kept from 0.6.0 to 0.7.0 and from 0.7.0 to 0.8.0, and a rescue request went through to its end. Not tested, or not confirmed on real devices: Bluetooth and Wi-Fi search from the computer, the messages program with real phones, linking on real computers, Firefox, real Windows Hello and Touch ID, a real Mac, Safari, linked servers in real houses, help requests on a phone, and real Bluetooth, hotspot, LoRa or two-way radio hardware. One problem report from an Android phone reached the website through the owner's server. No independent expert has reviewed the encryption. Do not rely on it where exposure of your messages would put you or others in danger.

A join code protects one computer only. The public room is shared by all linked computers, so anyone who joins through an open computer can read and write there.

| System | Lockdown Server | Lockdown Chat |
|---|---|---|
| Windows 10 or 11 | `lockdown-server-windows.zip` | `lockdown-chat-windows.zip` |
| Windows on ARM | `lockdown-server-windows-arm.zip` | `lockdown-chat-windows-arm.zip` |
| Mac with an Apple chip | `lockdown-server-mac-apple.tar.gz` | |
| Mac with an Intel chip | `lockdown-server-mac-intel.tar.gz` | |
| Linux | `lockdown-server-linux.tar.gz` | |
| Raspberry Pi, 64-bit | `lockdown-server-raspberry64.tar.gz` | |
| Raspberry Pi, 32-bit | `lockdown-server-raspberry32.tar.gz` | |

The files are not signed with a developer certificate, so Windows and macOS show a warning. Compare your file with `SHA256SUMS.txt`. Setup steps are in the [server guide](https://github.com/Abdullahsm366/lockdown-chat/blob/main/server/README.md).

Copyright 2026 Abdullah sm. GPL-3.0.
