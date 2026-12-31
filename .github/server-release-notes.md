<!-- server 0.7.0 -->
**Before you update:** the first start encrypts your stored data. For 10 minutes you can still go back to 0.6.0. After that the unencrypted data is erased, and earlier versions no longer start with it. If you may want to go back later, stop the server and copy its data folder first. That copy is not encrypted, so keep it safe. After you go back to older data, a browser may miss a few public messages that arrive next.

New since version 0.6.0:

- **Message requests.** In the browser page, the first message from someone new waits until you accept, refuse or block. "Who can write to me?" lets you choose who reaches you.
- **Hidden mode.** While it is on, you are not in the member list and you look away to others. People you write to see your name, and the server owner still sees you. It does not make you anonymous.
- **Security page.** A log of who joined, blocks, refused logins and changed rules, kept for 30 days.
- **Record of calls and devices.** Off until the server owner turns it on. It keeps who called whom, when, and the address and device details of each connection. Members are told first, and those who do not agree are not connected. It never holds messages or the sound or picture of calls. Apps that do not know about it connect without being recorded, so the list may be incomplete.
- **Stored data is encrypted.** Write down the recovery code from the Security page. On Windows you need it after Windows is installed again, or on another computer. On macOS and Linux the key is a file in the data folder, so also use the system's own disk encryption.
- Updated privacy policy.

Known problem: if Bluetooth is turned on but the computer's adapter is not ready, the log file repeats "scan stopped" every few seconds. Turn Bluetooth off on the Connections page to stop it.

To update, stop the server, put the new program in place of the old one, and start it. The first start can take a while if you have a lot of stored data.

The Android app has no public download yet. Phones use the chat page in their browser.

**This is an experimental pre-release.** It was tested by simulation on Linux, and moving data from 0.6.0 was tested on Linux, under Wine, and with a copy of the data on one real Windows computer. Members and waiting messages were kept, and the recovery code opened the data. It has not been tried on a real macOS computer, or with real Bluetooth, hotspot, LoRa or two-way radio hardware. No independent expert has reviewed the encryption. Do not rely on it where exposure of your messages would put you or others in danger.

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
