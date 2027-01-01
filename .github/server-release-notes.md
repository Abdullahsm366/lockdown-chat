<!-- server 0.14.0 -->
**New in 0.14.0: Arabic and French, beside English.** Lockdown Server, Lockdown Chat for Windows and the chat page in the browser now come in three languages, in one download.

- The pages open in the language of your browser or computer. A menu on the pages changes it.
- Arabic pages run from right to left. Counted words, dates and the texts for screen readers are translated too.
- The privacy policy and the terms of use are in all three languages. The English text is the binding one.
- On a narrow phone, the tabs of the control page no longer break in the middle of a word.
- The table of files in the server guide shows correctly again, thanks to fortdreep-maker. More tests for finding devices on a Mac, thanks to SaltGardenia.

Nothing changed in how messages, accounts or linked servers work. Servers and apps of version 0.13.0 and 0.14.0 work together.

**If you still have 0.6.0, update.** It lacks privacy fixes that came with 0.13.0. Before you update, stop the server and copy its data folder to a safe place, because after 10 minutes you can no longer go back. Read the [notes of 0.13.0](https://github.com/Abdullahsm366/lockdown-chat/releases/tag/server-v0.13.0) first.

To update, stop the server, put the new program in place of the old one, with the same folder and file name, and start it. Or use the file `lockdown-update-0.14.0.zip` under "Settings", "Updates" on the control page.

**This is an experimental pre-release.** The control page, the page for joining, the legal pages and the first screens of Lockdown Chat were opened in each language in Chromium on Linux, in a wide and a narrow window. They have not been tried on real phones yet, and nobody outside the project has read the translations. If a sentence reads badly, please [tell us](https://github.com/Abdullahsm366/lockdown-chat/issues). The project's owner ran 0.13.0 on a real Windows computer and reports that it works, without details of single features. Not tested, or not confirmed on real devices: a real Mac, Safari, Firefox, linked servers in real houses, and real Bluetooth, hotspot, LoRa or two-way radio hardware. No independent expert has reviewed the encryption. Do not rely on it where exposure of your messages would put you or others in danger.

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
