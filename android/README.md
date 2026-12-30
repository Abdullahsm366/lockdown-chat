# Lockdown Chat for Android

By Abdullah sm.

Neighbourhood chat without internet: through a home server over Wi-Fi, and phone to phone over Bluetooth. Native Kotlin and Jetpack Compose. No Google Play services.

- `core/`: protocol, crypto, relay engine and server client. Plain Kotlin, no Android.
- `app/`: Bluetooth, Wi-Fi, storage and UI.
- `docs/BLE-LINK.md`: the phone-to-phone link.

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

The repository is English. Another language can be added in `local/`, which is ignored by git: `local/res/values-xx/strings.xml`, `local/assets/legal-xx.json` and tests in `local/test`.

## Status

Tested on real phones: not yet. See the release notes for what was checked.
