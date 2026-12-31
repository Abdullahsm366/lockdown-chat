# Architecture and user journeys

By Abdullah sm. Status on 31 December 2026: this describes the code of server 0.12.0, Lockdown Chat for Windows 0.12.0 and the Android app 0.8.0. How to use each part is in the [user guide](USER-GUIDE.md), and the exact formats are in the [protocol](../server/docs/PROTOCOL.md). Official builds are on the Releases page.

Lockdown Chat lets a neighbourhood keep talking when the internet is down. Every house can run a server, and no central server exists whose failure would stop the rest. It is not ready for everyday use. The project's owner tried these versions on their own devices and reports that they work, without details of single features. No neighbourhood of real houses has been linked, and the known gaps are listed below.

## The system

![Servers in houses linked to each other, phones and Windows computers reaching them by Wi-Fi, cable or Bluetooth](img/system.png)

| Part | Responsible for | Cannot do | Status |
|---|---|---|---|
| House server | Storing, delivering and copying messages, relaying call data, passing on updates | Read private messages | Tested in a simulation of 50 servers and 500 users. Several versions up to 0.8.0 ran on one real Windows computer, and the owner reports that 0.12.0 works |
| Lockdown Chat for Windows | A program of its own for writing from a computer: identity, encryption, chat, voice messages, files, calls and linked devices | Calls and files without a server, LoRa and two-way radio | Tried between simulated computers and under Wine. The owner reports that 0.12.0 works, without details |
| Android app | Identity, encryption, chat, files, calls, linked devices, relaying between nearby phones and servers | Read the private messages it passes on for others | Version 0.8.0 was tried on an emulator. The owner reports that it works, without details. An earlier version worked directly between two real phones |
| Browser page | Chat, files and help requests for people without the app, including iPhone owners | Calls, recording, Bluetooth, running with the screen locked | Tried in Chromium, not in Safari |
| Router and access points | The path between houses and to phones | Take part in encryption | One phone has connected through a real router. No range measurement |
| LoRa and two-way radio, optional | Short messages when there is no other path | Files, voice and calls | Tried against simulated devices, without radios |
| iPhone app | The same as the Android app, as far as iOS allows | | In development on the branch `iphone-app`; not tried on a real iPhone, no download |

On Windows, the server and Lockdown Chat are two programs. Each has its own file, data and updates, and either one can be closed or deleted without the other. Both can run on one computer, where Bluetooth and the computer's own Wi-Fi belong to the server while it runs. On Mac and Linux only the server is available.

### Who holds which key

| Key | Where it lives | If it is lost or leaked |
|---|---|---|
| Personal identity | The person's main device. A recovery code of 56 letters and digits, written on paper, can bring it back in the Android app and in Lockdown Chat. The browser page has an account text instead | With the code, a new device is the same person again, without the old messages. Without it, the account is lost with the main device. Whoever has the code can read new messages and write as that person |
| Key of a linked device | That device only. An account can have a main device and up to four more | The main device removes it, and nothing new reaches it. What is already on it can stay there |
| Encryption key | Each device has its own; replaced every 7 days and erased 30 days after replacement | Someone who breaks into the device can open recorded messages from about the last 37 days |
| Network key | Every server; one shared key | A holder can join with a server, but cannot read private messages |
| Server certificate | The computer | If its data is lost, phones stop trusting it until they scan its code again |
| Key of the app's stored data | The phone's Android Keystore. For Lockdown Chat, tied to the person's Windows account | The messages stored on that device cannot be opened without it |
| Key of the server's stored data | On Windows, tied to the owner's Windows account, with a recovery code. On macOS and Linux, a file in the data folder | Without the key or the code, the stored data cannot be opened. On macOS and Linux, a thief of the whole folder has the key too |

The neighbourhood room is signed but not secret: everyone on the network can read it. The encryption has not been reviewed by an independent expert.

## How a message travels

![Message steps from the sender's phone to a confirmed receipt](img/message.png)

A message is stored at each stop until the recipient is reached, for up to 7 days.

A first private message from someone new waits as a request until the recipient accepts it. The sender sees "Received" only after that. A call from someone new does not ring. This is decided on the recipient's own device, in the apps and in the browser page, and no server learns the choice. Each person can also let everyone in, or no one new.

In hidden mode a person is left out of the member list and cannot write in the public room. The people they write to see their name, and the server's owner still sees them. It does not make anyone anonymous.

A server's owner can turn on a record of calls and devices: who called whom, when, and from which device. It is off at first, holds no messages or call sound, and is erased after 30 days. The apps and the browser page tell members first, and those who do not agree are not connected. Older apps that do not know about the record connect without being recorded.

### Without a server

Two Android phones on the same Wi-Fi, on the hotspot of one of them, or joined by Wi-Fi Direct can exchange messages, calls, pictures and files directly, without a computer. Over Bluetooth, phones exchange messages and short voice messages, not calls or files. A Windows computer reaches people on the same network with messages and voice messages. Each way to connect has its own switch in the app, and one button stops all sending and receiving.

### Calls

A call is not stored, so both people have to be reachable at the same moment. Calls work between Android apps and Lockdown Chat for Windows: through a server, or directly between two Android phones on the same Wi-Fi. On a computer they need a browser that can encode sound and pictures, such as Chrome or Edge. When the path weakens, video stops first, then audio, and chat remains. Calls have run between app code and a real server on a computer. On an emulator, a voice call came back after the phone changed network and server, and two emulators called each other without a server. Sound quality has not been judged. The browser page of a phone cannot make calls, because browsers block the microphone on a page without a trusted certificate. Calls do not travel over Bluetooth, LoRa or two-way radio.

### Help requests

A person can ask for rescue, medical help, water, food, help or something general. A request is public, needs nobody's approval, goes ahead of ordinary messages and stays listed until it is finished or runs out. An offer of help is private: only the person who asked sees it. Requests reach the people on this network only. **They do not reach ambulance, fire or any other official service.**

### One account on several devices

A person links a new device with a code and six digits shown on each side. Messages then reach all devices of the account, and each device has keys of its own. Someone who already has two accounts can join them into one. That takes at least three days, during which either device can stop it, and it cannot be undone afterwards. The servers and the people on them can learn how many devices an account has.

## User journeys

![Eight journeys, each step marked as working, working with a gap, or breaking](img/journeys.png)

## Known gaps

### Still open

- **Little field trial:** the owner's report on 0.12.0 and 0.8.0 is general, so single features are not confirmed on real devices. Real Bluetooth, the hotspot, links between real houses, LoRa and radio hardware, Macs, Safari and Firefox are untried or not confirmed. No full day without internet has been completed.
- **Parts not yet tried together:** no test has joined the Android and iPhone apps, or linked Android 0.8.0 with Lockdown Chat 0.12.0. Android was linked with an earlier version of the computer program. No test has let the three days of joining two accounts run out in real time.
- **Private groups:** there is one public room and private chats between two people. There are no private groups.
- **Lost device:** the recovery code brings back the account, not the messages. If the main device and its code are both lost, the account is gone, even if linked devices still work.
- **Browser page:** the account is tied to the computer's address. To stay the same person at another house, they copy an account text from the old page to the new one. If the computer's address has already changed, the old page no longer opens, so the text must be copied before that. The messages shown on the old page do not move.
- **Joining:** each server decides who may join it. The neighbourhood room is shared, so a person who joined through an open server can read and write in it.
- **Blocking:** it applies to one server and changes that server's join code, so a printed code stops working for new people.
- **Removing a computer:** it needs a new network key on every server.
- **Slow server clock:** if the server's clock is two days slow, messages stay on the phone. The server warns its owner, and accepts such messages once at least three people it already knows, and more than half of those who sent recently, are over a day ahead of it.
- **Copied data folder:** two computers with a copy of the same server folder share one identity and cannot link. The server warns its owner when it notices this.
- **Computers other than Windows:** Lockdown Chat is for Windows only so far. On Mac and Linux, people write from the browser page.
- **Power cuts:** an optional setting starts the server with the computer, but only after someone signs in. It is off until the owner turns it on.
- **First installation:** updates pass between linked servers and to phones without internet, but the first copy of the server or the app has to be brought in by hand.

### Found by running the parts together, now fixed

Each fault was first reproduced by running the Android core against the real server on a computer. The first four were run again on 31 December 2026, with the code of Android app 0.8.0 and server 0.12.0, and pass. The last two were checked by reading the code.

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
2. **One real house.** A computer, two Android phones and an iPhone, for 24 hours with the internet cut. Every message arrives, also after each device is switched off and on.
3. **Three houses.** Fixed addresses, outdoor access points and measured range. A person stays the same person after moving between houses.
4. **Calls and updates.** Both are built. This stage tries them between real phones and houses, and measures when a call should drop from video to voice.
5. **The whole neighbourhood.** Growth towards 50 computers, then a full day without internet.
