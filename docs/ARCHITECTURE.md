# Architecture and user journeys

By Abdullah sm. Status on 30 December 2026: server 0.3.0, Android app 0.1.0 (in development).

Lockdown Chat lets a neighbourhood keep talking when the internet is down. Every house can run a server, and no central server exists whose failure would stop the rest. It is not ready for everyday use: nothing has been tried on real phones, real Wi-Fi or real Bluetooth, and the known gaps are listed below.

## The system

![Servers in houses linked to each other, phones reaching them by Wi-Fi or Bluetooth](img/system.png)

| Part | Responsible for | Cannot do | Status |
|---|---|---|---|
| House server | Storing, delivering and copying messages, relaying call data | Read private messages | Written; tested in a simulation of 50 servers and 500 users |
| Android app | Identity, encryption, relaying between Bluetooth and servers | Make calls or open files, so far | Written; tried on an emulator, not on a phone |
| Browser page | Chat and files for people without the app, including iPhone owners | Calls, Bluetooth, running with the screen locked | Tried in Chromium, not in Safari |
| Router and access points | The path between houses and to phones | Take part in encryption | No field trial or range measurement |
| iPhone app | | | Not started |

### Who holds which key

| Key | Where it lives | If it is lost or leaked |
|---|---|---|
| Personal identity | That person's phone only; no backup | A lost phone means a new identity, and old messages cannot be opened |
| Encryption key | The phone; replaced every 7 days and erased 30 days after replacement | Someone who breaks into the phone can open recorded messages from about the last 37 days |
| Network key | Every server; one shared key | A holder can join with a server, but cannot read private messages |
| Server certificate | The computer | If its data is lost, phones stop trusting it until they scan its code again |

The neighbourhood room is signed but not secret: everyone on the network can read it. The encryption has not been reviewed by an independent expert.

## How a message travels

![Message steps from the sender's phone to a confirmed receipt](img/message.png)

A message is stored at each stop until the recipient is reached, for up to 7 days.

A call is not stored. Both people must be on Wi-Fi at the same moment. When the path weakens, video stops first, then audio, and chat remains. The relaying inside the server and the call engine with its encryption are built and tested on a computer. The app does not yet have the microphone, camera and call screens. The browser page cannot make calls, because browsers block the microphone on a page without a trusted certificate. Calls do not travel over Bluetooth.

## User journeys

![Six journeys, each step marked as working, working with a gap, or breaking](img/journeys.png)

## Known gaps

### Still open

- **No field trial:** nothing has run on a real phone, or over real Wi-Fi or Bluetooth. The Android app has been tried on an Android 15 emulator only.
- **Calls:** the call engine and its encryption are tested, but the app has no microphone, camera or call screens yet.
- **Files in the Android app:** the app tells the recipient that a message of an unsupported type arrived. It cannot open the file.
- **Browser page:** the account is tied to the computer's address. To stay the same person at another house, they copy an account text from the old page to the new one. If the computer's address has already changed, the old page no longer opens, so the text must be copied before that. The messages shown on the old page do not move.
- **Joining:** each server decides who may join it. The neighbourhood room is shared, so a person who joined through an open server can read it.
- **Blocking:** it applies to one server and changes that server's join code, so a printed code stops working for new people.
- **Removing a computer:** it needs a new network key on every server.
- **Slow server clock:** if the server's clock is two days slow, messages stay on the phone. The server warns its owner, and accepts such messages once at least three recent senders, and more than half of them, are over a day ahead of it.
- **Copied data folder:** two computers with a copy of the same server folder share one identity and cannot link. The server warns its owner when it notices this.
- **Power cuts:** an optional setting starts the server with the computer, but only after someone signs in. It is off until the owner turns it on.
- **Updates without internet:** each owner adds the app file by hand. Servers do not pass it on, and phones cannot tell that a newer version exists.

### Found by running the parts together, now fixed

Each fault was first reproduced by running the Android core against the real server on a computer. The first four were run again on 30 December 2026 and pass. The last two were checked by reading the code.

| What used to happen | Now |
|---|---|
| With 62 members the phone never connected | It connects |
| A file sent to an Android user showed "Received" to the sender and nothing to the recipient | The recipient sees that a message of an unsupported type arrived |
| If the recipient's clock was two days slow, the message was lost for good | It arrives once the clock is right |
| A server protected by a join code accepted, without the code, a stranger who had joined through an open neighbour | That person is refused |
| After 7 days an undelivered message still showed "Saved" | It is marked as not delivered |
| The phone connected by itself only to servers it had saved | It also connects to servers of the same neighbourhood that it finds nearby, when a trusted server has vouched for them |

## What comes next

![Five stages, each with a condition to meet before the next](img/roadmap.png)

1. **Fix what breaks a journey.** Done on 30 December 2026 for the faults listed above.
2. **One real house.** A computer, two Android phones and an iPhone. Every message arrives after each device is switched off and on.
3. **Three houses.** Fixed addresses, outdoor access points and measured range. A person stays the same person after moving between houses.
4. **Calls and updates.** Calls at three levels in the app, and updates without internet.
5. **The whole neighbourhood.** Growth towards 50 computers, then a full day without internet.
