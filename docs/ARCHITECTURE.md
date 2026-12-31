# Architecture and user journeys

By Abdullah sm. Status on 31 December 2026: this describes the code of server 0.7.0 and of the Android app 0.4.0. The help requests of server 0.8.0 are described in the [protocol](../server/docs/PROTOCOL.md), and what later versions add in the [user guide](USER-GUIDE.md). Official builds are on the Releases page.

Lockdown Chat lets a neighbourhood keep talking when the internet is down. Every house can run a server, and no central server exists whose failure would stop the rest. It is not ready for everyday use. The apps have hardly been tried on real phones, no neighbourhood of real houses has been linked, and the known gaps are listed below.

## The system

![Servers in houses linked to each other, phones reaching them by Wi-Fi or Bluetooth](img/system.png)

| Part | Responsible for | Cannot do | Status |
|---|---|---|---|
| House server | Storing, delivering and copying messages, relaying call data, passing on updates | Read private messages | Tested in a simulation of 50 servers and 500 users. Several versions up to 0.8.0 ran on one real Windows computer |
| Android app | Identity, encryption, chat, files, calls, relaying between Bluetooth and servers | Read the private messages it passes on for others | Version 0.4.0 was tried on an Android 15 emulator. An earlier version worked directly between two real phones |
| Browser page | Chat and files for people without the app, including iPhone owners | Calls, recording, Bluetooth, running with the screen locked | Tried in Chromium, not in Safari |
| Router and access points | The path between houses and to phones | Take part in encryption | One phone has connected through a real router. No range measurement |
| LoRa and two-way radio, optional | Short messages when there is no other path | Files, voice and calls | Tried against simulated devices, without radios |
| iPhone app | The same as the Android app, as far as iOS allows | | In development on the branch `iphone-app`; not tried on a real iPhone, no download |

### Who holds which key

| Key | Where it lives | If it is lost or leaked |
|---|---|---|
| Personal identity | That person's phone only; no backup | A lost phone means a new identity, and old messages cannot be opened |
| Encryption key | The phone; replaced every 7 days and erased 30 days after replacement | Someone who breaks into the phone can open recorded messages from about the last 37 days |
| Network key | Every server; one shared key | A holder can join with a server, but cannot read private messages |
| Server certificate | The computer | If its data is lost, phones stop trusting it until they scan its code again |
| Key of the app's stored data | The phone's Android Keystore | The messages stored on that phone cannot be opened without it |
| Key of the server's stored data | On Windows, tied to the owner's Windows account, with a recovery code. On macOS and Linux, a file in the data folder | Without the key or the code, the stored data cannot be opened. On macOS and Linux, a thief of the whole folder has the key too |

The neighbourhood room is signed but not secret: everyone on the network can read it. The encryption has not been reviewed by an independent expert.

## How a message travels

![Message steps from the sender's phone to a confirmed receipt](img/message.png)

A message is stored at each stop until the recipient is reached, for up to 7 days.

A first private message from someone new waits as a request until the recipient accepts it. The sender sees "Received" only after that. A call from someone new does not ring. This is decided on the recipient's own device, in the Android app and in the browser page, and no server learns the choice. Each person can also let everyone in, or no one new.

In hidden mode a person is left out of the member list and cannot write in the public room. The people they write to see their name, and the server's owner still sees them. It does not make anyone anonymous.

A server's owner can turn on a record of calls and devices: who called whom, when, and from which device. It is off at first, holds no messages or call sound, and is erased after 30 days. The app and the browser page tell members first, and those who do not agree are not connected. Older apps that do not know about the record connect without being recorded.

A call is not stored. Both people need the app and a connection to the servers at the same moment. When the path weakens, video stops first, then audio, and chat remains. Calls have run between app code and a real server on a computer. On an emulator, a voice call came back after the phone changed network and server. Sound quality has not been judged, because the emulator does not carry call sound. The browser page cannot make calls, because browsers block the microphone on a page without a trusted certificate. Calls do not travel over Bluetooth, LoRa or two-way radio.

## User journeys

![Six journeys, each step marked as working, working with a gap, or breaking](img/journeys.png)

## Known gaps

### Still open

- **Little field trial:** an earlier version of the Android app worked directly between two real phones; version 0.4.0 has not been tried on a real phone. Which direct link those phones used was not noted, so real Bluetooth still counts as untried. Real links between houses, LoRa and radio hardware, Macs and Safari have not been tried either. One phone has reached server 0.3.2 through a real router, without the internet being cut.
- **Two apps together:** no test has joined the Android and iPhone apps yet.
- **Private groups:** there is one public room and private chats between two people. There are no private groups.
- **Lost phone:** the Android app cannot move or back up an identity.
- **Browser page:** the account is tied to the computer's address. To stay the same person at another house, they copy an account text from the old page to the new one. If the computer's address has already changed, the old page no longer opens, so the text must be copied before that. The messages shown on the old page do not move.
- **Joining:** each server decides who may join it. The neighbourhood room is shared, so a person who joined through an open server can read and write in it.
- **Blocking:** it applies to one server and changes that server's join code, so a printed code stops working for new people.
- **Removing a computer:** it needs a new network key on every server.
- **Slow server clock:** if the server's clock is two days slow, messages stay on the phone. The server warns its owner, and accepts such messages once at least three people it already knows, and more than half of those who sent recently, are over a day ahead of it.
- **Copied data folder:** two computers with a copy of the same server folder share one identity and cannot link. The server warns its owner when it notices this.
- **Power cuts:** an optional setting starts the server with the computer, but only after someone signs in. It is off until the owner turns it on.
- **First installation:** updates pass between linked servers and to phones without internet, but the first copy of the server or the app has to be brought in by hand.

### Found by running the parts together, now fixed

Each fault was first reproduced by running the Android core against the real server on a computer. The first four were run again on 31 December 2026, with the code of Android app 0.4.0 and server 0.7.0, and pass. The last two were checked by reading the code.

| What used to happen | Now |
|---|---|
| With 62 members the phone never connected | It connects |
| A file sent to an Android user showed "Received" to the sender and nothing to the recipient | The file appears. A type the app does not know shows a line that says so |
| If the recipient's clock was two days slow, the message was lost for good | It arrives once the clock is right |
| A server protected by a join code accepted, without the code, a stranger who had joined through an open neighbour | That person is refused |
| After 7 days an undelivered message still showed "Saved" | It is marked as not delivered |
| The phone connected by itself only to servers it had saved | It also connects to servers of the same neighbourhood that it finds nearby, when a trusted server has vouched for them |

## What comes next

![Five stages, each with a condition to meet before the next](img/roadmap.png)

1. **Fix what breaks a journey.** Done on 30 December 2026 for the faults listed above.
2. **One real house.** A computer, two Android phones and an iPhone. Every message arrives after each device is switched off and on.
3. **Three houses.** Fixed addresses, outdoor access points and measured range. A person stays the same person after moving between houses.
4. **Calls and updates.** Both are built. This stage tries them between real phones and houses, and measures when a call should drop from video to voice.
5. **The whole neighbourhood.** Growth towards 50 computers, then a full day without internet.
