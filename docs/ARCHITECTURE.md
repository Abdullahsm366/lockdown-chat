# Architecture and user journeys

By Abdullah sm. Status on 30 December 2026: server 0.3.0, Android app 0.1.0 (in development).

Lockdown Chat lets a neighbourhood keep talking when the internet is down. Every house can run a server, and no central server exists whose failure would stop the rest. It is not ready for everyday use: nothing has been tried on real phones, real Wi-Fi or real Bluetooth, and the known gaps are listed below.

## The system

![Servers in houses linked to each other, phones reaching them by Wi-Fi or Bluetooth](img/system.png)

| Part | Responsible for | Cannot do | Status |
|---|---|---|---|
| House server | Storing, delivering and copying messages, relaying call data | Read private messages | Written; tested in a simulation of 50 servers and 500 users |
| Android app | Identity, encryption, relaying between Bluetooth and servers | Calls and files, so far | Written; not tried on a phone |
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

A call is not stored. Both people must be on Wi-Fi at the same moment. When the path weakens, video stops first, then audio, and chat remains. Only the relaying inside the server is built today; the call screen and call encryption in the app are not. The browser page cannot make calls, because browsers block the microphone on a page without a trusted certificate. Calls do not travel over Bluetooth.

## User journeys

![Six journeys, each step marked as working, working with a gap, or breaking](img/journeys.png)

## Known gaps

### Reproduced by running the Android core against the server

These results come from the Android source of 30 December 2026, 19:26 UTC. Later versions may already have fixed some of them. The server is the updated 0.3.0 of the same evening (protocol draft 7); the 62-member, join code and slow-server tests were run again on it.

| What happens | Cause | Fix belongs to |
|---|---|---|
| With 62 members the phone never connects; with 46 it does | The server sends members in pages; the app expects a number that only the last page carries | Android |
| A file sent to an Android user shows "Received" to the sender and nothing to the recipient | The app confirms a type it cannot display | Android |
| If the recipient's clock is two days slow, the message is lost for good | The app rejects it and does not ask again once the clock is right | Android |
| If the server's clock is two days slow, messages stay on the phone. The server now warns its owner. It accepts such messages once at least three recent senders, and more than half of them, are over a day ahead of it | The server refuses times far from its own clock | Eased in the server |
| After 8 days a message is no longer sent but still shows "Saved" | There is no "Not delivered" state | Android |

### Found by reading the code, not run

- **Moving between houses:** the phone connects by itself only to servers it has saved.
- **Browser page:** the account is tied to the computer's address. To stay the same person at another house, they copy an account text from the old page to the new one. If the computer's address has already changed, the old page no longer opens, so the text must be copied before that. The messages shown on the old page do not move.
- **Blocking:** it applies to one server and changes that server's join code, so a printed code stops working for new people.
- **Removing a computer:** it needs a new network key on every server.
- **Joining:** each server decides who may join it. The neighbourhood room is shared, so a person who joined through an open server can read it.
- **Copied data folder:** two computers with a copy of the same server folder share one identity and cannot link. The server warns its owner when it notices this.
- **Joining rush:** a server accepts up to 600 new people per hour from one address, so a router that hides many phones behind one address no longer blocks them after 40.
- **Power cuts:** an optional setting starts the server with the computer, but only after someone signs in. It is off until the owner turns it on.
- **Updates without internet:** each owner adds the app file by hand. Servers do not pass it on, and phones cannot tell that a newer version exists.

### Fixed on 30 December 2026

A server protected by a join code used to accept, without the code, a stranger who had joined through an open neighbour. The same test against the updated server now refuses that person.

## What comes next

![Five stages, each with a condition to meet before the next](img/roadmap.png)

1. **Fix what breaks a journey.** Every fault above is reproduced in a test, then passes.
2. **One real house.** A computer, two Android phones and an iPhone. Every message arrives after each device is switched off and on.
3. **Three houses.** Fixed addresses, outdoor access points and measured range. A person stays the same person after moving between houses.
4. **Calls and updates.** Calls at three levels in the app, and updates without internet.
5. **The whole neighbourhood.** Growth towards 50 computers, then a full day without internet.
