<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="brand/latin-on-dark.svg">
    <img src="brand/latin-on-light.svg" alt="Lockdown Chat" width="360">
  </picture>
</p>

Chat with the people around you when the internet is down. Home computers running the server link a neighbourhood into one network, and nearby phones join it over Wi-Fi. Phones with the Android app also pass messages to each other over Bluetooth. With extra hardware, servers and the app can also send short messages over LoRa or two-way radio. There is no central server and no account. The programs speak English, Arabic and French.

> **Early, experimental software.** No independent expert has reviewed the encryption. Do not rely on it where exposure of your messages would put you or others in danger.
>
> **Built with AI.** See the [AI declaration](AI-DECLARATION.md).

## What is here

| Folder | Contents |
|---|---|
| [`server/`](server/) | The home server, written in Go. Controlled from the browser. The same code also builds Lockdown Chat for Windows, a separate program for writing to people from a computer. |
| [`android/`](android/) | The Android app, written in Kotlin with Jetpack Compose. Android 8 or later. |
| [`docs/USER-GUIDE.md`](docs/USER-GUIDE.md) | The user guide: setup, linking houses, boosters and fixing problems. Also in [Arabic](docs/USER-GUIDE.ar.md) and [French](docs/USER-GUIDE.fr.md). |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | How the system fits together, known gaps and what comes next. |
| [`server/docs/PROTOCOL.md`](server/docs/PROTOCOL.md) | The protocol, with test vectors, for anyone writing a compatible app. |

The iPhone app is in development on the `iphone-app` branch and has no public download yet. Until then an iPhone, or any phone without the app, uses the chat page that the server opens in its browser. Calls work between Android apps and Lockdown Chat for Windows, not from the browser page of a phone.

## Status

The code here is server 0.14.0, Lockdown Chat for Windows 0.14.0 and the Android app 0.10.0. They add Arabic and French to the versions before them. Official builds are on the [Releases](../../releases) page.

| Tested | How |
|---|---|
| Neighbourhood network | Simulation of 50 servers and 500 users on one Linux computer |
| Chat and control pages | Chromium, in English, Arabic and French |
| Windows build | Under Wine. Several versions, including 0.6.0, also ran on one real Windows computer, and its data was kept when it moved from 0.5.1 to 0.6.0. A copy of that data was kept when it moved from 0.6.0 to 0.7.0, and the recovery code opened it. Test data was kept from 0.7.0 to 0.8.0, and a rescue request went through to its end. The project's owner ran the server and Lockdown Chat 0.13.0 on a real Windows computer and reports that they work, without details of single features. Two browsers on it exchanged messages in 0.5.1, and one phone connected to 0.3.2 through a router |
| Bluetooth exchange with phones | Simulation, against the Android app's own code |
| Android app | Automated tests with server 0.14.0, in all three languages. On an emulator, with earlier versions: messages, files, a voice call, linking with a computer, the recovery code, and the update from 0.8.0 to 0.9.0. The project's owner tried 0.8.0 on their own devices and reports that it works, without details of single features. With 0.9.0 the owner reports that a message, a voice call and a video call between two phones worked through the server, and a problem report reached the website through the owner's server |
| Extra ways to connect in the app (Wi-Fi Direct, Wi-Fi Aware, NFC, LoRa, sound and others) | Simulation, and some between two emulators |
| Updates without internet | Between linked servers on Linux, and on one real Windows computer from 0.5.0 to 0.5.1 and from 0.7.0 to 0.8.0 |
| LoRa and two-way radio | A program built on the official Meshtastic library, and two Dire Wolf modems joined by sound, without radios |
| Wi-Fi control on Linux | With a stand-in for the `nmcli` command |

**Not tested yet:** the Arabic and French versions on real phones, any version on a real Mac, a real neighbourhood of linked houses, real Bluetooth, hotspot, LoRa or two-way radio hardware, and Safari. Single features of the Android app and of Lockdown Chat for Windows are not confirmed one by one on real devices. An earlier version of the app worked directly between two real phones.

## How messages are protected

- Private messages are encrypted from sender to recipient with HPKE, using X-Wing (X25519 + ML-KEM-768) and AES-256-GCM. Encryption keys change every week.
- Every message is signed with Ed25519.
- The neighbourhood room is signed but **not encrypted**. Everyone on the network can read it.
- Servers and phones that pass a private message on cannot read it, but they can see who sent it, to whom, when, and roughly how large it is.
- The browser page is served over plain `http`. Someone who controls the network could change it.
- Names are not verified. Compare safety numbers face to face.

## Download

Official builds are published only on the [Releases](../../releases) page, with SHA-256 checksums. The project is not in any app store.

## Languages

English, Arabic and French. Each program follows the language of the device, and a menu changes it. Translations of the server pages are in `server/web/lang`, and of the Android app in `android/app/src/main/res/values-xx`. The README in each folder says how to add a language. The English legal texts are the binding ones.

## Build

Server (Go 1.27.5 or later):

```sh
cd server
go test ./...
sh build.sh          # every system, into server/dist
```

Android (JDK 21, Android SDK 37.2):

```sh
cd android
./gradlew test assembleDebug
```

## Your responsibility

Rules on radio use, encryption and communication differ between countries. Each person who uses, runs or distributes this software is responsible for following the rules where they are.

## Support

Lockdown Chat is free. If it helps you, you can support its development through [GitHub Sponsors](https://github.com/sponsors/Abdullahsm366).

## Author and licence

Created by Abdullah sm. Copyright (C) 2026 Abdullah sm.

Released under [GPL-3.0](LICENSE). Bundled fonts (Alexandria, Vazirmatn) are under the SIL Open Font License 1.1. Third-party libraries keep their own licences, listed in [`server/LICENSES.txt`](server/LICENSES.txt) and [`licenses.txt`](android/app/src/main/assets/licenses.txt) in the app.

See also the [privacy policy](PRIVACY.md) and [terms of use](TERMS.md). To report a security problem, see [SECURITY.md](SECURITY.md).
