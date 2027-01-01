# Lockdown Chat for iPhone

By Abdullah sm.

Neighbourhood chat without internet: through a home server over Wi-Fi, and phone to phone over Bluetooth or on the same router (there also calls, photos and files), also one without internet, with other iPhones and with the Android app. Native Swift and SwiftUI. The only library from elsewhere is SQLCipher, which encrypts the database. iOS 26 or later, because the post-quantum encryption (X-Wing) comes from Apple's CryptoKit.

- `Core/`: protocol, encryption, storage, relay engine and server client. A Swift package without screens.
- `App/`: screens, Bluetooth, discovery and the Keychain.
- `UITests/`: uses the whole app on a simulated iPhone with the real server.

## Build

A Mac with Xcode 26 or later. Open `LockdownChat.xcodeproj`, choose your team under Signing & Capabilities, and run. If the identifier `chat.lockdown.app` is taken, change it to one of your own.

```
cd ios/Core && swift test
LOCKDOWN_SERVER=/path/lockdown-server swift test    # with the real server
```

GitHub Actions builds an unsigned `LockdownChat-unsigned.ipa` for each change. An iPhone runs it only after it is signed with an Apple Account. With a free account the signature lasts 7 days, and renewing it needs the internet.

## What works

Joining by code, by address or from the list of computers found on the Wi-Fi, the neighbourhood room, encrypted private chats with receipts, safety numbers, message requests from people who are new to you, blocking, hidden mode, a call history, the radar, passing messages on over Bluetooth and on the same router, voice messages, photos, videos and files up to 25 MB, voice and video calls that step down to voice or text when the network weakens, and voice that is heard as it is said, if the listener allowed it.

Calls, photos and files go through the home servers, not from phone to phone.

## What lies on the phone

The database is encrypted with a random key in the Keychain that never leaves this phone. Each file stays encrypted with its own key, which only the database holds, and is opened in memory. A readable copy exists only while you choose a file to send or hand one to another app. The database can be opened while the phone is locked, once it was unlocked after starting, because messages also arrive then.

## The lock of the app

Optional, in Settings: a number of 6 digits or more, and Face ID or Touch ID on top of it. It keeps somebody who holds the unlocked phone out of the app. It is not more encryption. The app goes on receiving while it is locked, and notifications then show no names and no text. The number is kept only as a salted, slow hash inside the encrypted database. After five wrong numbers there are waits that grow to an hour. A forgotten number cannot be recovered.

## Limits of the iPhone

- Apps cannot list nearby Wi-Fi networks, so the radar shows Bluetooth devices and the home computers on your own Wi-Fi.
- The system pauses the app soon after you leave it. Messages then wait on the home server. Bluetooth can wake the app, but other phones may not see it while it is in the background.
- Calls ring only while the app is open or just after you leave it. Ringing a closed app needs Apple's push service, and so the internet.

## Status

Tried on a simulated iPhone with the real server. Not tried on a real phone: Face ID and Touch ID, Bluetooth, the camera, the microphone and the sound of a call.

## Other languages

The app follows the language of the phone, and a button in its Settings opens the page where the phone changes it. Texts are in `App/Resources/en.lproj`, with the legal pages in `legal.json` and everything that is counted in `Localizable.stringsdict`. To add a language, add another folder such as `es.lproj` beside it and name it under `knownRegions` in the project. `Tests/languages.py` lists what is missing.
