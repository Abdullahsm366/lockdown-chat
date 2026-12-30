<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="brand/latin-on-dark.svg">
    <img src="brand/latin-on-light.svg" alt="Lockdown Chat" width="360">
  </picture>
</p>

Chat with the people around you when the internet is down. Home computers running the server link a neighbourhood into one network, and nearby phones join it over Wi-Fi. There is no central server and no account.

> **Early, experimental software.** No independent expert has reviewed the encryption. Do not rely on it where exposure of your messages would put you or others in danger.

## What is here

| Folder | Contents |
|---|---|
| [`server/`](server/) | The home server, written in Go. One program, controlled from the browser. |
| [`docs/USER-GUIDE.md`](docs/USER-GUIDE.md) | The user guide: setup, linking houses, boosters and fixing problems. |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | How the system fits together, known gaps and what comes next. |
| [`server/docs/PROTOCOL.md`](server/docs/PROTOCOL.md) | The protocol, with test vectors, for anyone writing a compatible app. |

The Android app (Kotlin) is in development and will be added here as `android/`. There is no iPhone app yet. Until then, phones use the chat page that the server opens in their browser.

## Status

Server 0.3.0.

| Tested | How |
|---|---|
| Neighbourhood network | Simulation of 50 servers and 500 users on one Linux computer |
| Chat and control pages | Chromium |
| Windows build | Under Wine, not on real Windows |
| Bluetooth exchange with phones | Simulation, against the Android app's own code |
| Wi-Fi control on Linux | With a stand-in for the `nmcli` command |

**Not tested yet:** real Windows or macOS computers, real phones, real Wi-Fi, Bluetooth or hotspot hardware, and Safari.

## How messages are protected

- Private messages are encrypted from sender to recipient with HPKE, using X-Wing (X25519 + ML-KEM-768) and AES-256-GCM. Encryption keys change every week.
- Every message is signed with Ed25519.
- The neighbourhood room is signed but **not encrypted**. Everyone on the network can read it.
- Servers and phones that pass a private message on cannot read it, but they can see who sent it, to whom, when, and roughly how large it is.
- The browser page is served over plain `http`. Someone who controls the network could change it.
- Names are not verified. Compare safety numbers face to face.

## Download

Official builds are published only on the [Releases](../../releases) page, with SHA-256 checksums. The project is not in any app store. If there is no release yet, build from source.

## Build

Server (Go 1.27.5 or later):

```sh
cd server
go test ./...
sh build.sh          # every system, into server/dist
```

## Your responsibility

Rules on radio use, encryption and communication differ between countries. Each person who uses, runs or distributes this software is responsible for following the rules where they are.

## Author and licence

Created by Abdullah sm. Copyright (C) 2026 Abdullah sm.

Released under [GPL-3.0](LICENSE). Bundled fonts (Alexandria, Vazirmatn) are under the SIL Open Font License 1.1. Third-party libraries keep their own licences, listed in [`server/LICENSES.txt`](server/LICENSES.txt).

See also the [privacy policy](PRIVACY.md) and [terms of use](TERMS.md). To report a security problem, see [SECURITY.md](SECURITY.md).
