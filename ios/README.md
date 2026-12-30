# Lockdown Chat for iPhone

By Abdullah sm.

Neighbourhood chat without internet: through a home server over Wi-Fi, and phone to phone over Bluetooth with other iPhones and with the Android app. Native Swift and SwiftUI. No third-party libraries. iOS 26 or later, because the post-quantum encryption (X-Wing) comes from Apple's CryptoKit.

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

Joining by code, by address or from the list of computers found on the Wi-Fi, the neighbourhood room, encrypted private chats with receipts, safety numbers, blocking, the radar, and passing messages on over Bluetooth.

Not yet: calls, push-to-talk, voice messages, photos and files. A file or voice message from someone else is shown as something this version cannot open.

## Limits of the iPhone

- Apps cannot list nearby Wi-Fi networks, so the radar shows Bluetooth devices and the home computers on your own Wi-Fi.
- The system pauses the app soon after you leave it. Messages then wait on the home server. Bluetooth can wake the app, but other phones may not see it while it is in the background.

## Status

Bluetooth has not been tried on real phones, only its protocol in simulation.

## Other languages

Texts are in `App/Resources/en.lproj`. Add another folder such as `fr.lproj` beside it. The language can then be chosen in the phone's Settings.
