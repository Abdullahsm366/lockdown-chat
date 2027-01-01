# Lockdown Chat for Android

By Abdullah sm.

Neighbourhood chat without internet: through a home server over Wi-Fi, and phone to phone over Bluetooth and the other radios of the phone. Native Kotlin and Jetpack Compose. No Google Play services.

Anyone can publish a request for rescue, medical help, water, food or other help to everyone on the network, and others can offer to come.

- `core/`: protocol, crypto, relay engine and server client. Plain Kotlin, no Android.
- `app/`: Bluetooth, Wi-Fi, storage and UI.
- `links/`: the other ways to connect, all off until the user turns them on. `links/links` is plain Kotlin (streams, slow radios, sound modem, codes), `links/links-android` drives the radios, `links/glue` joins them to the engine.
- `docs/BLE-LINK.md`: the phone-to-phone link.
- `docs/LINKS.md`: what the other radios send.

## Build

JDK 21 and Android SDK 37.2 (`ANDROID_HOME`).

```
./gradlew assembleDebug    # trial build, signed with your own debug key
./gradlew test             # screen images are saved in app/build/shots
LOCKDOWN_SERVER=/path/lockdown-server-linux-amd64 ./gradlew :core:test    # with the real server
```

## Signing

No key lives in this repository. The release build reads it from a file outside it, and is unsigned without it:

```
LOCKDOWN_SIGNING=/path/signing.properties ./gradlew assembleRelease
# signing.properties: lockdownKeystore=/path/key.p12 and lockdownKeystorePassword=...
```

A build signed with another key does not install over the official one.

## Other languages

The app follows the language of the phone, and Settings changes it. To add a language, add `app/src/main/res/values-xx/strings.xml` and `app/src/main/assets/legal-xx.json`; the build finds them. `LanguagesTest` lists what is missing.

## Status

Tested on real phones: an earlier version worked directly between two Android phones, as its owner reports. Later versions were tried on emulators only. The radios of `links/` were only tried in simulation and on emulators, not on real LoRa, NFC, Wi-Fi Direct or two-way radio hardware. See the release notes for what was checked.
