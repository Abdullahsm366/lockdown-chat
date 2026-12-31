<!-- server 0.6.0 -->
**Security fixes. Everyone who runs an earlier version should update, and so should their neighbours.**

New since version 0.3.0:

- The control page is rearranged: a side menu with five short pages (Home, Members, Connections, Neighbours, Settings), and one suggested next step on the first page.
- Each way to connect is one row with its state. Turning Bluetooth on shows what it allows.
- The server announces its name and address, so phones find it. You can turn that off or hide the name.
- A lasting address for browsers, such as `http://lockdown-3fa2c1.local`.
- Updates can travel between linked servers and phones without internet. They are signed, and install only when the owner agrees. Install this version by hand; updates of this kind start with the version after it.
- One bridge for everything: cable, Wi-Fi, Bluetooth, LoRa (Meshtastic) and two-way radio (KISS modem) work at the same time, and a message that arrives by one goes on by the others. Radios carry short messages only and stay off until you add one.
- The control page no longer shows the addresses of virtual machines, and says clearly when Wi-Fi is turned off on Windows.
- You can share a Wi-Fi password with one person in a private chat.
- The browser page plays voice messages, sound and video that others send. It cannot record. An interrupted file upload continues from where it stopped.
- Updated privacy policy and terms.

The Android app has no public download yet. Phones use the chat page in their browser.

**This is an experimental pre-release.** It was tested by simulation on Linux, in Chromium, and under Wine. The previous build, 0.5.1, also ran on one real Windows computer: two browsers there exchanged messages, and earlier messages were kept. Version 0.6.0 changes the control page only. One phone connected to the earlier version 0.3.2 through a router. It has not been tried on real macOS computers, or with real Bluetooth, hotspot, LoRa or two-way radio hardware. No independent expert has reviewed the encryption. Do not rely on it where exposure of your messages would put you or others in danger.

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
