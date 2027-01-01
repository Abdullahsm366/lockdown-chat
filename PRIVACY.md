# Privacy Policy

This policy describes what the Lockdown Chat app for Android (version 0.10) and iPhone (version 0.6), the local server program Lockdown Server (version 0.14), the messaging program Lockdown Chat for Windows (version 0.14) and the chat page that the server opens in a browser actually do. Publisher: Abdullah sm. Effective date: the day this version is published.

## In short

- The app and the local server never send the publisher your messages, your name or your contacts. There is no advertising and no tracking. The one thing that can reach the publisher is a report about a problem in the program, with the model and system of the device, and only if you agree to send it and the server owner lets it through.
- Private messages are encrypted between you and the recipient. The neighborhood room is not secret: everyone on the network can read it.
- A request for help is public too, with your name and the place you write. It cannot be taken back.
- Messages are kept on neighborhood servers for 7 days by default, and these servers copy them to each other.
- A server owner can turn on a record of who calls whom and from which device, without the content. An app that knows about this record tells you before you join, and nothing is recorded about people whose app did not tell them.
- Your name is visible to people around you and to neighborhood members, and your phone passes on other people's messages unless you turn that off.
- No independent expert has reviewed the encryption yet. Do not rely on it alone if exposure of your messages would put you or others in danger.

## What reaches the publisher

The app asks for no phone number, email or password, and sends us no data except the problem reports described below, if you agree to them. It connects to the local servers you choose, to other servers of the same neighborhood network when you move between them, and over Bluetooth to nearby phones with the app and to neighborhood computers you agree to join. On Android it also connects to devices with the app on the same Wi-Fi, and in the extra ways that you turn on, and on iPhone to phones with the app on the same Wi-Fi. The two programs for computers, Lockdown Server and Lockdown Chat, send us nothing else either. If you write to us yourself, we receive what you wrote and, if you write by email, your email address. Email is not protected by the app's encryption and passes through email providers.

The project's website is separate from the app and the server. What the website receives is described in the website section of the privacy page there.

Sites you download the app from, such as GitHub, have their own policies.

## What is kept on your phone

- Your identity: keys that the app creates on your phone, and the name you type. It does not have to be your real name.
- Your messages, the names and public keys of people the app has learned about, and the people you accepted, refused or blocked.
- If you use one account on several devices, the list of your devices with their names and public keys.
- A list of your last 1,000 calls: the person, the time, the length, the result, and whether it was voice or video. It is on your phone only. You can delete one line or all of them. Deleting a chat also deletes that person's calls from it.
- The servers you added: their name, address, join code and Wi-Fi network name.
- The certificate fingerprints of other servers in the same neighborhood, to check them when you move around, and your answer about each computer that asked to connect over Bluetooth.
- Voice messages, and the photos, videos and files that you send or download, in the app's private storage.
- The last Wi-Fi network you chose to share from the app, with its password.
- On Android, the random number of each live push-to-talk message you heard, for 5 days, so that it does not play twice.
- On Android, which extra ways to connect you turned on, the LoRa device or radio modem you chose, and the call sign you typed.
- Encrypted or public messages that your phone carries for others for a limited time.

From version 0.4 on Android and version 0.3 on iPhone, the app encrypts what it keeps: its database with a random key that the phone's system protects, and each file with its own key.

- This does not help if someone gets into your unlocked phone and opens the app.
- When you open a file in another app or hand it to one, or prepare a file to send, a readable copy exists for a while. On Android, a copy handed to another app is deleted within about two hours while the app is running, or when the app next starts. What you save to your gallery or folders is no longer protected by the app.
- On Android, if the data of an earlier version cannot be encrypted when you update, it stays as it was and the settings tell you. After a successful update the old unencrypted data is deleted, but traces may remain in the phone's storage until they are overwritten.

From version 0.8 the Android app can show you a recovery code of 56 characters. It is your account: whoever has it can write in your name and open private messages that reach them, on another device. The app makes the code from your key when it shows it. It does not store the written code or send it to anyone. Only the main device shows it, and it does not open the lock of the app. The code brings back your account, not your messages. What applies on an iPhone is in its own section below.

The app does not back up its data to the cloud, and does not delete your messages from your phone automatically, except message requests.

## Your name and the radar

- Your phone broadcasts a Bluetooth signal that holds a random code, not your name. When a phone with the app connects to it, the two exchange names and public keys automatically. This exchange itself is not encrypted.
- People around you see your name on their radar with your signal strength, from which they may estimate how close you are.
- Turning off "Show my name to people nearby" stops this Bluetooth signal and its connections. It does not hide your name from the server you connect to, and does not stop the extra ways to connect that you turned on yourself.
- When you connect to a server, your name reaches every member of the neighborhood network, and they can tell that you are connected.
- Your card (your name and public key) can travel with your messages to the phones that carry them, and stays stored there.
- The radar shows the names of surrounding Wi-Fi networks and Bluetooth devices as those devices broadcast them. They are displayed, not stored.

## Hidden mode

Hidden mode needs server version 0.7 or later, and an app or chat page that offers it, such as the Android app from version 0.4 and the iPhone app from version 0.3. It is off until you turn it on. It makes you hard to discover. It does not make you anonymous. An older server would show you to everyone, so the app asks you before it connects to one.

- While it is on, you do not appear in the member list, as connected, or on the radar, and your server does not copy your name and public key to neighboring servers. To people who know you, you look away.
- People you write to or call see your name and identity.
- The server owner still sees you in their list and records, and servers can see whom you write to.
- People who already have your name and public key keep them. Neighboring servers that have them forget them after about 30 days.
- While hidden, the app does not use Bluetooth or any extra way to connect, does not pass on other people's messages, and does not let you write in the neighborhood room. Your name and public key travel inside your encrypted messages.
- Calls to you do not ring, and may appear as missed. You can still call others.

## The neighborhood room is not secret

Room messages are signed by their sender but not encrypted. They can be read by every member, by everyone who runs a server on the network, by the phones that pass them on, and by people who join later while the messages are still kept. The same applies to files sent there. Do not post anything you would not want everyone to know.

## Help and rescue requests

The Android app from version 0.5, the iPhone app from version 0.4 and the chat page of servers from version 0.8 let you publish a request: rescue, medical, water, food, help or general. Earlier versions show other people's requests as ordinary room messages.

- A request is public and not encrypted. Its type, the number of people, the place, the details and your name can be read by everyone on the network, by everyone who runs a server on it, and by the phones that pass it on. If a server or a phone sends by radio, anyone in range can read it too, and range can extend well beyond the neighborhood.
- It reaches everyone without asking them, including people who chose to receive no one new.
- It cannot be taken back once published. Write only what a helper needs to reach you.
- Your phone's position is never added by itself. The app looks for it only when you press the location button in the form of a request, for a minute and a half at most, and adds it to that request alone, to about one meter, with its accuracy. It does not keep it for another request. If you publish, everyone who can read the request can read your position. The chat page cannot read it.
- When you end a request, the chat page and the apps that know requests delete its place and details. Earlier messages of that request stay on servers until their period ends, and stay in apps that show requests as ordinary messages.
- The app keeps requests and offers of help encrypted on your phone. When a phone learns that a request ended, it deletes the place, the position and the details. The rest, such as the type, the name, the times and the offers, is deleted about 8 days later. A request that nobody ended is deleted within about 8 days of its last update. If the list of requests is full, a further one appears as an ordinary room message, and its place and details then stay in the chat like any message.
- If you answer someone's offer of help, they can write to you and call you. When the request ends, they need your acceptance again unless you choose to keep them. If you offer help, the person who asked can write to you and call you until their request ends, and after it only if you choose to keep them or write to them again.
- If passing on messages is turned on, the app also passes on rescue and medical requests from people you blocked. It lists them without a sound.
- An offer of help is private. It is encrypted to the person who asked, and holds your arrival time and a short text if you write them. Servers can see who wrote to whom and when, as with any private message.
- You see how many servers near you report a copy of your request, not who read it.
- A server owner sees the requests, and can hide one or block a person on their own server only. Neighboring servers still get the request.

## Private messages

The content of a private message is encrypted on your device and opened on the recipient's device. Servers and phones in between cannot read it.

However, whoever carries the message can see the identity of the sender and the recipient, the time it was sent and its approximate size, and an identity can be linked to a name. So "who messaged whom, and when" is not hidden from server owners or from those who pass the message on.

A name does not prove who someone is. Compare the "safety number" face to face to be sure. Anyone who gets into your unlocked phone, or the recipient's, can read the messages stored on it.

## Message requests

Message requests are in the Android app from version 0.4, in the iPhone app from version 0.3 and in the chat page of servers from version 0.7.

- If someone you have not written to, called or accepted writes to you, their message waits as a request. You accept, refuse or block, or choose to receive no one new. A request is deleted after 30 days.
- Until you accept, calls from that person do not ring and their files are not downloaded.
- The lists of people you accepted, refused or blocked stay on that phone or in that browser, or on the devices linked to one account. The server does not get them in a form it can read, and the other person is not told. They see only that the message was not marked as received, and may guess the reason.

## Calls and voice messages

- Voice and video calls are encrypted between the two devices and pass through the neighborhood's servers. The servers cannot hear or see them, but whoever runs them can know who calls whom, when, and roughly how much data passes.
- From version 0.7 of the Android app and version 0.4.5 of the iPhone app, a call or push-to-talk between two phones on the same Wi-Fi can go straight from one to the other. If either phone is connected to a server, the signals of the call go there too. Whoever runs the server can then still know who calls whom and when, and a record of calls that is turned on may include the call. If neither is connected to a server, no server learns of the call.
- The app does not record the sound or picture of calls and the server does not store them. A server owner can turn on a record of who called whom and when, described below. The other person may record with other means.
- If a call is not answered, a missed-call notice may stay in the chat. It is kept and copied like any private message.
- A voice message is recorded only while you record it in the app, and is kept in the chat. In a private chat it is encrypted. In the neighborhood room everyone can hear it.

## Push-to-talk

Push-to-talk starts with version 0.3 of the Android app and version 0.2 of the iPhone app. The microphone opens only when you press the button. It closes when you finish, cancel or leave the app, and at the time limit.

- Your voice goes to the one person you chose, encrypted between the two phones, through the neighborhood's servers or straight between the two phones as described above. The servers cannot hear it, but whoever runs them can know who talks to whom and when.
- Unless you cancel, the recording is then sent and kept like any voice message. If you cancel, it is not sent, but what the other person already heard live cannot be taken back.
- Someone's voice plays by itself only if you allowed that person. It can then play while the app is not on screen, but not while the app is locked unless you allow that, and people near your phone may hear it. It does not play when your phone is on silent.
- Your phone stores whom you allowed, whether you muted all voice, and whether you talk with two taps. Others are not told that you muted them.

## Finding servers on your Wi-Fi

From version 0.3, the Android app asks on your Wi-Fi network which servers are there, while the radar is open or while it is not connected to a server. If none is found, it asks the addresses near its own on the network one by one.

- The question holds a random number, not your name or identity. Others on that network can see that a phone at your local address is looking for Lockdown Chat servers.
- Servers that you have not joined are shown and not stored.

## Photos, videos and files

- When you choose "photo" or "video", the app makes it smaller if it is large, and removes the hidden data about the place and the device before sending. It is sent under a general name, such as photo.jpg. What appears in the picture itself is sent.
- When you choose "file", it is sent exactly as it is, with its name and any hidden data in it.
- Each file is encrypted with its own key before it is uploaded to the server or given to another phone. In a private chat only the recipient gets the key. In the neighborhood room the key is in the public message, so everyone on the network can open the file.
- In private chats, pictures of up to 1 MB from people you accepted, wrote to or called download to your phone automatically. Anything else, and everything in the neighborhood room, downloads only when you tap it, apart from a small preview inside the message and what the next lines describe.
- From version 0.7 of the Android app and version 0.4.5 of the iPhone app, a photo, video or file in a private chat can go straight to the other phone on the same Wi-Fi, when the two cannot use a server. No copy goes to a server then. The encrypted file stays on the sender's phone, which gives it only to the person it was sent to, until the sender deletes the message. After that it cannot be downloaded any more, but a copy that already arrived stays.
- Files that come this way download by themselves, whatever their kind, if they are from people you accepted, wrote to or called. The limits are 25 MB for a file, and 100 MB from one person and 500 MB from everyone in a day. What is over the limit waits until you tap it. On Android it may also download by itself on a later day that has room for it.
- Received files stay in the app's private storage. They go to your phone's gallery or folders only if you press Save, and to another app only if you open them with it.

## Sharing a Wi-Fi password

You can send a Wi-Fi name and password in a private chat, from the app or from the chat page in a browser. The app can also show them as a QR code, or read them from a picture of a code that you choose. Nothing is sent until you press the button for it, and neither offers it in the neighborhood room.

- In a private chat they are encrypted like any private message, and servers keep them in that encrypted form for the same period.
- They stay readable in the chat history on both sides. The recipient can pass them on, and you cannot take them back. To stop the password from working, change it in your router.
- Anyone who scans or photographs the QR code gets the password.
- When you send them or show the code, the app remembers that network to save you typing. It stays on your phone, even after you delete the chat, until you press "Forget this network", share another network or clear the app's data.
- If you join a network that someone shared with you, the app hands its name and password to Android, which may save them.

## What a neighborhood server keeps, and for how long

- Messages and delivery receipts: 7 days from their arrival at each server, even if the recipient received them earlier. Private messages are kept encrypted; room messages are readable. Voice messages are treated the same way as text messages.
- Help requests: the server keeps the latest state of each one separately. Rescue and medical requests stay for 8 days from their last update, water, food and help for 48 hours, and general ones for 72 hours. An ended request stays for 8 days without its place and details. The messages that carried the request are also kept like any room message, 7 days by default. If the server owner shortens that period, the latest state still stays for the times given here.
- Photos, videos and files: 7 days from upload. A copy fetched by another server is kept for 7 days from its arrival there.
- Unfinished uploads: if sending a file is interrupted, the encrypted part that arrived stays on the server so that sending can continue. After two hours it can no longer be continued, and the program deletes it in its next cleanup, which runs every hour while the server is on.
- Name, public key and last-seen time: about 30 days after the person was last seen on the network.
- Whether this server let the person in: with their name, for the same 30 days.
- The list of a person's devices with their public keys, if there are several: as long as the person's name and public key. A statement that joins two accounts stays longer, as described below.
- Blocked people: until the server owner removes the block.
- Security log: 30 days, on every server. It shows its owner who joined, who was blocked and unblocked, refused logins and refused computers with the network address (IP) they came from, linked computers, changed rules, updates, and help requests that the owner hid or showed again, with their type and the name of the person who asked. It shows when the devices of a person changed and when two accounts are being joined, with the name. It also shows changes to the lock of the control page, and wrong attempts to open it, without what was typed. It is not copied to neighboring servers. The owner can erase it at any time, and a line then says that it was erased.
- Problem reports: up to 90 days, at most 500 of them, as described below, without who sent them. They are not copied to neighboring servers.

The server owner can make the 7-day period shorter or longer. When it ends, the program deletes the data from its database, but traces may remain on the disk until they are overwritten.

The server owner sees members' names, who is connected and when they were last seen. The program uses your device's network address to connect and to prevent flooding. It stores the address in the security log, when a login or a computer is refused, and in the record described below. An address can also appear in the technical log, as part of an error.

What the server stores in its database is encrypted on the computer's disk. This does not hide it from the server owner. On Windows, the owner's Windows account protects the key. On Mac and Linux, the key is a file in the same folder, so whoever takes the whole computer or copies the whole folder can open the data. The control page shows the owner a recovery code. Anyone who has this code and the folder can open the data. Private messages have their own encryption as well, and the server does not have its key.

Not encrypted are the number and size of entries, the size of uploaded files, whose content the sender encrypted, technical log files of the last five times the program ran, each deleted at the latest about 30 days after its last entry, and small files that say how the program works, one of them with the place of the program on the computer. That place may contain the name of your Windows account. The technical log stays on the computer. It holds errors, which may contain network addresses, parts of the identity numbers of servers, and names of folders. When a server is updated from a version before 0.7, the old unencrypted data stays for about 10 minutes and is then overwritten and deleted. Parts of it can survive on an SSD.

## The record of calls and devices

A server owner can turn on a record of calls and devices. It is off until they do. While it is on, the server keeps for 30 days:

- For each call: who called whom, when, for how long, and whether it was voice or video. The server works this out from the traffic, so it can be wrong.
- For each connection: the time, the network address (IP), the device's hardware address (MAC) if the network shows it, and the device's model, system and app version. Phones usually show each Wi-Fi network a random hardware address.

It does not include private messages or anything that was said, shown or written. The server cannot read or hear that.

- Before you join such a server, or when its owner turns the record on, the app tells you and you choose whether to go on. If you do not agree, you are not connected to that server. Only if you agree does the app send your device's model, system and app version for this record. A problem report also names them, but you decide about it separately, and the server does not store who sent it.
- Nothing is recorded about people whose app did not tell them, such as earlier versions of the app. In a call with someone who agreed, "someone else" stands in their place.
- Only the server owner sees the record, on the control page of their computer. It is not copied to neighboring servers. The owner can erase it at any time.
- This describes the official version. A server changed by someone else could keep a record without telling you.

## Copies between neighborhood servers

Neighborhood servers copy their records to each other so that the network keeps working if one of them goes off. A single message, text or voice, private or public, may therefore be on every computer in the neighborhood network, along with members' cards. Files and videos are copied only to servers they are requested from or pass through.

Each server counts the period from when its own copy arrived, so a copy may remain on one server after it was deleted from another.

## What a server announces about itself

A server announces itself from the start, so that phones and other servers can find it. It never announces a member's name or a message.

- To everyone on its local network, every few seconds: the server's name, its local addresses, fixed local names made from its identity number, such as lockdown-a1b2c3.local, that number, the fingerprint of its certificate, whether joining is open, and a short tag that servers of the same neighborhood share.
- To everyone in Bluetooth range, only while the owner has Bluetooth turned on: the server's name and address, part of its identity number, and whether joining is open.
- If the computer broadcasts its own Wi-Fi network, the program suggests the server's name as the network name. Everyone in range can see a network's name.

People who have not joined can see all of this, so a server owner who does not want to be recognized should not use a family name or a house number as the server's name. The owner can hide the name or stop these announcements in the settings on the control page. After that, someone on the network who already knows the server's address can still open it and see its identity number and fingerprint, and its name unless it is hidden. Members and linked servers always see the name. The network name is changed separately.

## Nearby computers over Bluetooth

A server owner can turn on Bluetooth on their computer. It is off until they do. While it is on:

- The computer looks for nearby phones with the app and contacts them. If you have not added that server, the app asks you once whether to join, and does not give the computer your name before you agree. It remembers your answer.
- If you agree, or if you added that server earlier, your phone and the computer exchange names and public keys, encrypted messages, and room messages.
- If the server also lets you in, you become a member, and your name and public key spread to the neighborhood's servers. If joining it is open to anyone, the same can happen to people whose cards your phone carries.
- The server owner sees the names of the phones connected to the computer over Bluetooth.
- To stop these Bluetooth connections, turn off "Show my name to people nearby".

## LoRa and two-way radio on a server

A server owner can attach a LoRa device or a two-way radio to their computer. Nothing is sent this way until they do. While it is attached:

- The server sends by radio short private messages, including a shared Wi-Fi password, for people who are not connected to the network at the time, some short text messages from the neighborhood room, help requests with their place and details, and names with public keys when another device asks for them. Voice messages, videos and files are not sent by radio.
- Anyone in range with a suitable receiver can read the room messages, names and public keys, and can see who sends to whom and when. Range can extend well beyond the neighborhood. The content of private messages stays encrypted.
- What is sent by radio can be recorded and kept by strangers, and the 7-day period does not apply to their copies.
- A two-way radio also sends the owner's call sign with every packet, which may identify the owner.
- What the server receives by radio is stored and copied like any other message.
- The server stores the device's address and the call sign in its settings until the owner removes the radio.

You cannot choose from the app or the chat page whether a server sends your message by radio. Ask the server owner if this matters to you.

## Extra ways to connect in the Android app

From version 0.3, the Android app can also connect in other ways. All of them are off until you turn them on, except the one over the same network, which the next section describes from version 0.6. The app remembers the ones that run by themselves, and the LoRa device or radio modem you chose, and uses them again the next time it runs. The hotspot, touching phones, sound, a radio by cable and carrying by hand start only when you start them.

- Directly over the same network, Wi-Fi Direct, Wi-Fi Aware, long range Bluetooth: the phone announces a random number, not your name. A phone with the app that connects then gets your name and public key, and the two exchange messages, as with normal Bluetooth. Over the same network, Wi-Fi Direct, Wi-Fi Aware and the phone hotspot, two phones with version 0.7 also exchange calls, photos and files, and encrypt the connection as the next section describes.
- Wi-Fi Direct also opens a small network on your phone and announces its password, so any device in range can join it. The app's private messages stay encrypted there.
- Classic Bluetooth: the app tries phones you paired before. If you press the button that makes your phone visible, everyone in range can see your phone's Bluetooth name for about two minutes.
- Phone hotspot: the code on the screen holds the name and password of a network that your phone opens. Anyone who scans or photographs it can join while it is open.
- Touching two phones (NFC): works only while its screen is open. The two phones exchange names, public keys and messages.
- LoRa, two-way radio and sound: these send text only, yours and the text your phone carries for others, including a shared Wi-Fi password in its encrypted form. Anyone who receives the signal can read names, public keys and room messages, can see who writes to whom and when, and can keep a copy. The content of private messages stays encrypted. LoRa and radio can reach well beyond the neighborhood. A two-way radio also sends your call sign, which may identify you.
- Carrying messages by hand: a file you save holds the messages your phone carries, yours and other people's, with names and public keys. Codes on the screen hold the messages for one person and your own room messages. Whoever gets the file or films the codes can read the names and room messages and see who writes to whom and when, but not the content of private messages. The app cannot delete a file you saved outside it.

While LoRa, a two-way radio or sound is on, your text messages go that way by themselves. A private message waits about a minute first if there is a faster way to the person, and is not sent this way if it arrives by then. Your room messages always go. To prevent this, turn it off.

## Phones on the same Wi-Fi on Android

From version 0.6 the Android app connects directly to other devices with Lockdown Chat on the same Wi-Fi or cable network, without a server. After a new installation this is on from the start, while "Show my name to people nearby" is on. If you update from an earlier version, the app asks you once first. Think of it before you join a network that strangers use, such as in a café, a hotel or at work.

- The app announces a random number on that network, not your name or identity. Others on the network can see that a phone at your local address uses Lockdown Chat.
- Devices with the app connect by themselves, without asking you, and exchange names and public keys. The public key is your lasting identity in the app. So everyone on that network who has the app can learn your name and recognize you later.
- With another phone that has version 0.7 of the Android app or version 0.4.5 of the iPhone app, or later, the connection itself is encrypted. Someone who watches the network can see that two devices exchange data, when and how much, and may guess from this that it is a call. They cannot see the names or the content. This hides nothing from people on the network who have the app: they can still learn your name, as described above.
- With an earlier version or a computer, the connection is not encrypted itself. Someone who watches the network may then read the names, public keys, room messages and help requests that pass over it, and see who writes to whom and when. Someone who interferes with the network may be able to cause the same between phones that could encrypt it. The content of private messages and of voice messages in private chats stays encrypted.
- It carries messages, voice messages, push-to-talk recordings and help requests, and other people's too if passing on messages is turned on. Only an encrypted connection also carries calls, live push-to-talk, photos, videos and files, and only between the two phones themselves, never for others.
- It stops when you turn off its own switch, turn on hidden mode, or stop all sending and receiving. Turning off "Show my name to people nearby" stops it too, unless you turned its own switch on yourself.

## The lock of the Android app

From version 0.6 of the Android app you can lock it with a number of 6 to 12 digits, and also open it with a fingerprint or face that Android counts as strong. The lock is off until you turn it on. The app sends nothing about it to anyone.

- The number itself is not stored. The app stores a value calculated from it, from which it cannot be read directly, in its encrypted database on your phone, with the number of wrong attempts since the last right one and how long to wait before the next.
- Android checks the fingerprint or face itself. The app never receives a fingerprint or a picture of your face. It keeps a key in the phone's key store that works only after Android's own check, and erases it when you turn this or the lock off.
- While the lock is on, notifications show no names and no text, only the kind, such as a message, a call or a request for rescue, and the list of recent apps does not show what was open. While the app is locked, messages and calls still arrive and you can answer a call. The call screen does not show the caller's name while the app is locked. Voices of push-to-talk do not play by themselves then, unless you allow it.
- Whoever holds the unlocked phone can send a rescue or medical request in your name from the lock page. Everyone on the network can read it. The app adds no place or position to it. If you were in hidden mode or had stopped sending, the app says so and ends that before it sends. When you open the app, it tells you that a request went out.
- The lock is not more encryption. It keeps someone who holds your unlocked phone out of the app.
- If you forget the number and the fingerprint or face does not work, nobody can open the app, including the publisher. You would have to delete it, and with it your messages and your identity.

## Your phone passes on other people's messages

- This feature is on from the start. Your phone carries other people's messages for up to 7 days, up to about 2,000 messages or 16 MB.
- Your phone can read only the public ones. In the same way, other people's phones carry your messages.
- Your phone automatically allows phones connected to it directly, over Bluetooth, the same Wi-Fi or an extra way you turned on, to collect your encrypted mail from the server and bring it to you. The permission lasts one hour at most and is renewed while they stay connected. They cannot read private messages.
- To stop carrying messages for others: Settings, then "Relay messages for others". Your phone stops accepting new messages to pass on; those it already carries stay until they are delivered or expire.

## Problem reports

This part applies to versions whose settings have a part called "Problem reports". Earlier versions send no reports. The chat page that a server opens in a browser sends none either.

What is recorded: when something in the program fails or it seems to have closed by itself, it writes this down on your device. On phones, the app also takes from the system why it closed or stopped responding. Of that it keeps only the kind, numbers and the places in the code. The list holds at most 50 problems from the last 30 days. It holds only the kind of information listed below, in the program's private storage, but not encrypted by the program. It is kept even if you choose not to send anything. Erasing the account in the program deletes it, along with waiting reports, the list of sent ones and the technical logs. On a computer, after a crash, a raw description of it also lies unencrypted in the program's folder until the next start. It may contain parts of what the program was working on. It is not sent. On Android, the text of an error may also stay for a while in the phone's own system log, which ordinary apps cannot read. The app does not send it either.

What a report contains:

- The problem: its day without the time, its kind, a code from a fixed list, a number, how often it happened, and the places in the program's code where it happened.
- The app and its version, the maker and model of the device, its type of processor, and the name and version of the system.
- A random number, new for each report and not made from your device or account.
- A note, only if you type one. It goes as you wrote it, so do not write names, addresses or anything private in it.

The program does not put into a report your messages, file names, the names of people, servers, networks or devices, identities, keys, join codes, network addresses, your place, your phone number or the technical log.

When it is sent:

- At first the program asks. You see the exact content on the screen, and nothing goes until you press Send.
- You can turn on automatic sending yourself. Then at most one report a day goes without showing you each one, and without a note. You can also choose not to send. Then a report goes only if you make and send one yourself.
- It goes over the encrypted connection to one local server only: the one the screen named when you agreed, or the one you were connected to when you turned on automatic sending. If that server is out of reach, the report waits on your device, encrypted, for up to 30 days. It does not go to another server unless you agree again. If no server can take a report when you write it, you can save it, on iPhone only your note. It then stays on your device, encrypted, until you send or delete it, on Android for 30 days at most, and the program asks you again before it goes.
- Choosing not to send deletes the reports that wait or are saved. Nothing goes while you have stopped all sending and receiving.
- After sending, your device keeps the number of the report, the day and the server for 90 days, so that you can ask for its deletion.

Who can read it:

- The owner of that server. The server keeps the report encrypted for up to 90 days, less if the space for reports is full, with the day it came. It does not store who sent it or from which address. To limit repeated sending, it counts each person's reports for a day in its working memory only. In a small home the model of the device may still show whose it is, and so may your note. The report is not copied to neighboring servers.
- The publisher, only if the server owner has turned on sending to lockdown.chat and you left the switch for the website on. Only the publisher can open the reports there. They are not shown to the public. The website keeps them for 90 days, less if their space is full. It deletes older ones the next time something is sent to it or the publisher opens the page for them. The recovery history of its database at Cloudflare keeps them for up to 30 days more.

For the server owner: sending to lockdown.chat is off until you turn it on. It is the only time the server program contacts the internet by itself. Then your internet provider can see that your home contacts lockdown.chat. lockdown.chat and Cloudflare, which carries the website, see the internet address of your home, and Cloudflare could read the reports. The website does not store that address with the report. To limit repeated sending, it keeps codes derived from the address, apart from the report. They change every day. The server also makes reports about its own problems, with the model and system of the computer, and you make the same choice for them. They are saved in the same list on your computer and go to the website only while sending is on.

A report cannot be taken back once sent. The publisher cannot tell which report is yours. You can write to the publisher with its number, which the program shows, and ask to have it deleted from the website. On a server, its owner can delete it.

## Updates

Neither the app nor the server contacts GitHub or the publisher to look for updates. What this section says about the app starts with version 0.3 of the Android app; earlier versions, and the iPhone app, are updated by installing the new file yourself. Someone downloads the update file and adds it to a server, and the neighborhood passes it on.

- Linked servers copy update files to each other automatically. Each keeps a full copy of the latest version of the Android app, the server and Lockdown Chat for Windows on its disk, about 80 MB, even if its owner does not install it.
- The app asks its server for the latest version when it connects and then every hour. The question does not contain your version or your identity, only a random number that changes each time the app starts.
- If your phone has a newer version of the app than the server, it gives the server the app file automatically. The server can then tell that your phone has that version. The file holds nothing personal.
- Updates that are not signed with the publisher's key are refused. A server owner can still offer phones an app file that they put on the server themselves, and the server does not check that one.
- Nothing is installed without consent. On a computer the owner presses a button. On a phone the update downloads only after you tap it, and Android then asks you.
- "Send the app to a nearby phone" shares the app file only, without your data.

## Android permissions

- Nearby devices, nearby Wi-Fi devices and local network: to find phones and servers and connect to them. The app asks for nearby Wi-Fi devices only when you turn on a way that needs it.
- Location: Android requires it to list surrounding Wi-Fi networks, and for Bluetooth search and direct Wi-Fi connections on older versions. The app reads your position only when you press the location button in a request for help, as described above. Listing networks and searching for devices does not read, store or send it.
- NFC: only while the screen for touching two phones is open. Android does not ask you about this one.
- Camera: for video calls, and to read QR codes. The app does not save this picture. To take a photo or video to send, the app opens your phone's camera app.
- Microphone: during a call, while you record a voice message, while you use push-to-talk, and while you have turned on messages by sound or a two-way radio by cable. In those last two the app listens for the signal of other devices, does not record or save speech, and stops when you leave the app. Not at any other time.
- Installing apps: only to install an update of this app after you tap it. Android asks for this permission then, and asks you again before it installs.
- Starting with the phone: if you allowed someone's voice to play by itself, the app reminds you after a restart to open it. It does not open the microphone.
- Fingerprint or face: only if you turn on the lock of the app and choose this, or when the app asks for the lock of the phone, as the next line describes. Android does the check.
- Lock of the phone: before the app shows the recovery code, links a device or joins accounts, it asks for its own lock or, if that is off, for the lock of the phone. The app learns only whether the check succeeded. If both locks are off, it does not show the code, but links and joins without asking.
- Notifications: to alert you. The text of a private message, or the name of the person calling, may appear in the notification, and so may the type, place and details of a request for help with the name of the person who asked, or what someone wrote when offering you help; you control this in your phone's settings, and the lock of the app leaves only the kind. A shared Wi-Fi password does not appear in it.

## The iPhone app

What this policy says about the app applies to the iPhone app too, except as follows.

- This version cannot share Wi-Fi passwords. If someone sends you one, the app says that it cannot open it.
- Push-to-talk and voice messages use the same button. In a private chat, what you say goes out live while you record, if the other person is connected. If you discard the recording or leave the app, it is not sent, but what the other person already heard cannot be taken back. In the neighborhood room nothing goes out live.
- Someone's voice plays by itself only while the app is on screen.
- Pictures of up to 1 MB download automatically only in private chats, and only from people you have written to.
- Calls ring only while the app is open or shortly after you leave it. A call that has begun goes on when you leave the app, and the microphone stays on until the call ends or you mute it.
- Your private keys are kept in the iPhone's Keychain for that phone only. They do not move to another phone with a backup.
- From version 0.4.6 the app can show you a recovery code of 56 characters. It is your account: whoever has it can write in your name and open private messages that reach them, on another device. Before it shows the code, links a device or joins accounts, the app asks for its own lock or, if that is off, for the lock of the iPhone. On an iPhone without a passcode and with the app's lock off, it asks for nothing. The code does not open the app's lock, and only the main device shows it. The app does not store the written code or send it to anyone. The code brings back your account, not your messages.
- While the phone is on and was unlocked once since it started, the system lets the app open its encrypted database even when the phone is locked.
- Your messages and the files in the app are left out of iCloud and computer backups. The system adds its own protection after a restart until you first unlock the phone.
- Permissions: Bluetooth and the local network, to find phones and servers and connect to them; the camera, to read the code of a server or of a device you link, for video calls, and to take a photo or video that you choose to send; the microphone, during a call, while you record a voice message, and for sound in a video you take; adding to Photos, only when you save a picture or video there; and notifications, which the phone creates itself without a notification service on the internet. The text of a private message, or the name of the person calling, may appear in them.
- When you pick from your photos, the app receives only what you picked and cannot see the rest of your library.
- Location: the app asks for it only when you press the location button in a request for help. It does not read it at any other time, and does not remember that you pressed the button.
- An alarm for a request for help may show its type, its place and the name of the person who asked, also on a locked screen if your settings allow it. The iPhone pauses the app soon after you leave it, and then a request that comes over Wi-Fi gives no alarm until you open the app again.
- The app does not use mobile data to reach a server.
- iPhones do not let apps list nearby Wi-Fi networks, so the radar shows only Bluetooth devices, and the servers and phones with the app on your own Wi-Fi.
- Deleting the app deletes your messages and the files in it. The iPhone may keep your old keys in the Keychain. If you install the app again, it erases them when it first opens and creates a new identity.

## Phones on the same Wi-Fi on iPhone

From version 0.4.4 the iPhone app connects directly to other phones with the app on the same Wi-Fi network, without a server. This is on from the start, while you let people nearby see your name. After an update from an earlier version, the app tells you once and lets you turn it off. Think of it before you join a Wi-Fi network that strangers use.

- The app announces a random number on that network, not your name or identity. The number changes when this way starts again. The iPhone may add its own local name, which it makes from the name of the phone in its settings. If your name is in it and you do not want it seen, change the name of the phone. Others on the network can see that a phone at your local address uses Lockdown Chat.
- Phones with the app connect by themselves, without asking you, and exchange names and public keys. So everyone on that network who has the app can learn your name.
- From version 0.4.5, the connection itself is encrypted with another phone that has the same version or version 0.7 of the Android app, or later. Someone who watches the network can see that two devices exchange data, when and how much, and may guess from this that it is a call. They cannot see the names or the content. This hides nothing from people on the network who have the app: they can still learn your name.
- With an earlier version or a computer, the connection is not encrypted itself. Someone who watches the network may then read the names, public keys, room messages and help requests that pass over it, and see who writes to whom and when. Someone who interferes with the network may be able to cause the same between phones that could encrypt it. The content of private messages and voice messages in private chats stays encrypted.
- It carries messages, voice messages and help requests, and other people's too if passing on messages is turned on. Only an encrypted connection also carries calls, live push-to-talk, photos, videos and files, and only between the two phones themselves, never for others.
- It stops when you turn off its own switch or "Show my name to people nearby", turn on hidden mode, or stop all sending and receiving.

## The lock of the iPhone app

From version 0.4.3 of the iPhone app you can lock it with a number, and also open it with Face ID, Touch ID or Optic ID. The lock is off until you turn it on. The app sends nothing about it to anyone.

- The number itself is not stored. The app stores a value calculated from it, from which it cannot be read directly, in its encrypted database on your phone, with the number of wrong attempts since the last right one.
- The iPhone checks the face or fingerprint itself. The app never receives a picture of your face or your fingerprint. It keeps a random value in the Keychain that the iPhone hands over only after its own check, and erases it when you turn this or the lock off.
- While the lock is on, notifications show no names and no text, only the kind, such as a message, a call or a request for rescue. While the app is locked, messages and calls still arrive and you can answer a call. The call screen does not show the caller's name while the app is locked.
- Whoever holds the unlocked phone can send a rescue or medical request in your name from the lock page, and can add the phone's position to it. Everyone on the network can read it. If you were in hidden mode or had stopped sending, this ends when the request goes out. When you open the app, it tells you about the request and what it changed.
- The lock is not more encryption. It keeps someone who holds your unlocked phone out of the app.
- If you forget the number and the face or fingerprint does not work, nobody can open the app, including the publisher. You would have to delete it, and with it your messages and your identity.

## Messages on a computer

From version 0.12 there are two separate programs for computers: Lockdown Server, the server for others, and Lockdown Chat, the messaging program for one person, for Windows only so far. This section is about messaging. It also applies to versions 0.10 and 0.11, where one program did both. What this policy says about messages, the neighborhood room, requests, servers and the record of calls and devices applies here too. Photos, files and calls from the computer need a server. They do not go over Bluetooth or directly between devices.

What stays on the computer:

- Your account is in the program and not in the browser: your keys, your name, the people the program has learned about with their public keys, the people you accepted, refused or blocked, your messages and voice messages, a line in the chat for each call with its time, length and result, requests and offers of help, message requests for 30 days, the servers you joined with their addresses and join codes, and messages carried for others.
- The program does not delete messages by age. It keeps up to 20,000 private messages with people you write to and 2,000 with others, and up to 5,000 room messages from people you write to and 2,000 from others. Beyond that, older ones are deleted. This version has no button that deletes a chat, a message or an account that is in use. Deleting the program itself does not delete what it stored. To delete everything, close the program and delete its folder, called LockdownChat, from the settings folder of your account on the computer. On Windows this is %AppData%\LockdownChat. The server keeps its data apart, in LockdownChatServer, and deleting one program or its folder does not touch the other.
- This is stored encrypted. On Windows, your Windows account protects the key. On Mac and Linux, the key is a file in the same folder, so whoever copies the whole folder can read everything.
- Not encrypted are a few small files: what this computer is used for, where the program is on the computer, how the browser reaches the program, technical logs of the last five times the program ran, each deleted at the latest about 30 days after its last entry, and update files. They hold no messages and not your name in Lockdown Chat. The place of the program may contain the name of your Windows account, and the technical logs hold errors, which may contain network addresses, parts of the identity numbers of servers, and names of folders. The logs stay on the computer.
- When you first start Lockdown Chat on a computer where version 0.10 or 0.11 has your messages, it closes them there and goes on with the same account and messages, in the same folder. No copy is made elsewhere.
- The program does not save photos and files that you receive. It fetches them again from the server when you open them. A copy stays on the computer only if you save it from the browser.
- The recovery code is your account. Whoever has the code of the main device can write in your name and open private messages that reach them, on any computer, and can open the lock of the program on this one. On a linked device the code opens only the lock.

The page in the browser:

- Only a browser on the same computer can open the page, and only after the program itself opened it there. The browser keeps a key that lets that tab in, until you close the tab or the program, and remembers your language. It does not store your account or your messages.
- Anyone who uses your account on the computer can open the page, unless you turn on the lock. The lock works like the lock of the control page described below, and is off until you turn it on.
- If you allow notices from the browser, they may show the name of the person who asks for help and the place. For messages they say only that one arrived. For a call they show who is calling, unless the page is locked.

Calls and voice messages:

- The browser opens the microphone and the camera, after you allow it there. The microphone is open while you record a voice message, and from the moment you call or answer until the call ends. The camera is open only in a video call, and closes while no picture is sent.
- Calls are encrypted between the two devices and pass through the neighborhood's servers. The program does not record them.
- If a call comes and no page is open, the program opens the browser, and on Windows plays a sound. Whoever is at the computer then sees the page, unless the lock is on.
- A voice message to someone with several devices may also go to them as an encrypted file through the server.

What people around you can see:

- Without a server, the program connects directly to devices with Lockdown Chat on the same network and over Bluetooth. Both ways are on from the start. The devices connect by themselves, without asking you, and exchange names and public keys. So everyone on that network who has the app can learn your name. Turn this off before you join a network that strangers use.
- If Lockdown Server runs on the same computer, Lockdown Chat asks it every two seconds whether it uses the Bluetooth, and leaves the Bluetooth to it then. This stays inside the computer.
- On the network, the program announces a random number that changes each time this way starts. The announcement also carries its local address, but not your name or the name of the computer.
- These direct connections are not encrypted themselves. Someone who watches the network may read names, public keys, room messages and help requests, and see who writes to whom and when. The content of private messages stays encrypted.
- The program passes on other people's messages, up to 2,000 messages or 24 MB, for up to 7 days. It also lets devices connected to it directly collect your encrypted mail from the server and bring it to you, for up to an hour at a time. This version has no separate switch for passing on.
- Each way has its own switch. Hidden mode ends the direct connections, and so does stopping all sending and receiving.
- The program asks the network which servers are there, with a random number and not your name. It joins one only when you choose it. That server then gets your name and public key. It gets the type of your system and the version of the program only if it keeps the record of calls and devices and you agreed, or in a problem report that you agreed to send.
- The radar shows nearby Wi-Fi networks and Bluetooth devices. The program looks for Wi-Fi networks only while the radar is open, and stores neither.

Before it sends a JPEG, PNG or WebP picture, the page draws it again, which leaves out the hidden data about the place, the time and the device. Everything else, such as GIF and HEIC pictures, videos and documents, is sent as it is, with any hidden data in it. For pictures and videos the page tells you so before you send. The name of the file is always sent.

Updates: Lockdown Chat asks the server it is connected to for a newer version when it connects and then every half hour. The question does not contain your name, your identity or your version. Nothing is downloaded or installed until you ask for it, and an update that is not signed with the publisher's key is refused.

Starting with the computer: on Windows, the program sets itself to start when you sign in, as soon as you create an account, so that messages arrive while the browser is closed. You can turn this off in "My account".

Shortcuts: on Windows, each of the two programs puts one shortcut in the Start menu and one on the desktop when it first starts. You can delete them, and they do not come back.

If you join a Wi-Fi network or broadcast one from the program, the same applies as in "Control of the server computer" below.

## Several devices, and joining two accounts

The messaging program for computers from version 0.11, the Android app from version 0.8 and the iPhone app from version 0.4.6 can use one account on several devices: a main one and up to four more. This needs a server with version 0.11 or later, and both devices must be on the same server when you link them.

- Each device has its own private keys. The main device signs the list of the others. You link a device by typing a code and digits that the two devices show, and they talk to each other through the server, encrypted.
- A linked device can read your new messages and write in your name. Link only a device that is yours. Every device of the account shows when one was added.
- The servers of the network and everyone on it who has a program that knows several devices can learn how many devices your account has, and their public keys. In hidden mode only your server, your own devices and the people you write to get the list. Your server sees which of your devices are connected. Someone who writes to you or calls you can find out which of them can be reached.
- The name of a device is made of its system and the name of the computer. For an Android phone it is the kind of phone, and for an iPhone only "iPhone". It goes encrypted and only to your own devices.
- Your devices tell each other, encrypted, what you sent, received and read, whom you accepted, refused or blocked, your name, who may write to you, and that hidden mode was turned on. You turn hidden mode off on each device separately.
- Old messages go to a new device only if you allow it on the main device, for the last 30 days or for everything, and only in the first 7 days after linking. They travel as encrypted files through the server, and stay there as long as other files do. An iPhone neither sends nor receives old messages this way.
- When you remove a device, it gets nothing new. If it is connected, the program or app there also erases the account, its messages and its files. If not, what is on it stays until someone erases it there. Nothing can reach a device that is switched off or that someone has changed.

You can also join two accounts of yours into one.

- Both accounts sign a statement. It is public: it goes to all servers of the network and to the apps of the people who know the accounts. It shows that the two belong to the same person, also if you stop it later.
- It counts after at least 72 hours. Servers count only the time they are running, so it can take longer. Until then you can stop it from either account. After that it cannot be undone.
- People then see one person and one conversation. If either account was blocked by someone, the joined one is.
- Joining cannot begin while one of the two accounts is in hidden mode.
- A server keeps the statement for as long as it knows one of the accounts, and at least 400 days after they were joined, so that the old one does not come back as a separate person.

## The chat page in a browser

This section is about the page that a server gives to other people's browsers, not about the messaging program described above.

- The page comes from the server over an unencrypted connection (http). Someone who controls the network may see room messages and names, and could change the page itself, and then take your keys, read your private messages and write as you.
- The browser ties your account to the server's address, such as 192.168.1.10. On another network, a computer with the same address could read the account and messages stored in your browser.
- The page keeps your keys and your last 1,500 messages, including voice messages you received, message requests and Wi-Fi passwords shared in private chats, in the browser's storage without additional encryption. Do not use it on someone else's device.
- It also keeps help requests, offers of help and your choice of sound for them, in the same way.
- "Move my account" shows a text that holds your private keys and the lists of people you accepted, refused or blocked, so that you can paste it into the page of another server. The page does not send this text to any server. Anyone who gets it can read your private messages that reach them and write in your name, so do not send it to anyone. It stays in your device's clipboard if you copy it.
- Before it sends a picture, the page draws it again, which leaves out the hidden data about the place, the time and the device. If the browser cannot do that, the page asks you before it sends the picture as it is. Videos are sent as they are, after a notice that they may contain the place where they were taken. GIF pictures and other files are sent as they are, without a notice. The name of the file is sent too.
- Clearing the site's data in the browser deletes your identity and messages there.

If the server owner adds the Wi-Fi password to the QR code, everyone who scans the code can read it.

## Control of the server computer

This part concerns the server owner. These actions happen only when the owner asks for them on the control page, except the last one.

- Searching for networks: the results appear on the control page and the program does not store them. Windows may ask for location permission, because it treats nearby networks as a location. The program does not read the computer's location.
- Joining a network: the program hands the password to the operating system, which may save it. The program does not save it.
- Broadcasting a network: the program holds its name and password while it is running and does not write them to its database. On Linux the system keeps them until the network is stopped. They also appear in the QR code, so everyone who scans it can read them.
- The Wi-Fi name and password that the owner types in the server settings are different: they are stored in the server's database, encrypted as described above, until the owner removes them.
- Keeping the server running: this option is off at first. When the owner turns it on, the program starts when they sign in to the computer and holds off automatic sleep. Turning it off undoes both.
- The server stores its own last local addresses, to warn the owner when the address changes.

## The lock of the control page

This part concerns the server owner. From version 0.9 the owner can lock the control page with a PIN or a password, and add a face or fingerprint check. The lock is off until the owner turns it on. All of this stays on the owner's computer. It is not sent to members, to neighboring servers or to the publisher.

- The program does not store the PIN or password itself. It stores a value calculated from it, from which it cannot be read directly, in the encrypted database.
- The face or fingerprint check is done by the computer's own system. The program never receives a fingerprint or a picture of a face. It stores only a public key, its number and a counter. The matching secret key stays with the system or the browser, under the server's name. Some systems and browsers may copy such keys to the owner's account with their maker, depending on their settings.
- The program also stores how many wrong attempts were made since the last right one, and until when it makes the next one wait.
- While the page is open, the browser keeps a temporary key in that tab. It stops working when the page is locked, when it has not been used for the time the owner chose, or when the program restarts.
- Turning the lock off erases the stored value and the public keys from the program's database. The key in the system or the browser stays until the owner deletes it there.
- The recovery code opens the page and turns the lock off, so whoever has this code can do that at this computer. The publisher cannot open the lock.
- The lock covers the control page only. The server goes on working while the page is locked. It does not stop someone who uses the owner's account on the computer and changes the program or its files.

## Deletion, and what cannot be deleted

- What you can delete in the messaging program on a computer is described in its own section above.
- You can delete any private chat from your phone, along with its files in the app. Copies you saved to your phone stay. This version has no button that deletes only the room's messages.
- Deleting from your phone does not delete the message from the recipient's phone or from servers, and does not stop a message that has not arrived yet. A message cannot be taken back once sent.
- Uninstalling the app or clearing its data deletes your identity, messages and files in the app from your phone. They cannot be recovered. From version 0.8 on Android and version 0.4.6 on iPhone, a recovery code that you wrote down before brings back the account, without the messages.
- Blocking someone works only on the phone or browser where you did it, and on the devices linked to the same account. A block by a server owner works on that server only, not on the rest of the neighborhood.
- The publisher cannot delete or recover the data in the app or on local servers because the publisher does not have it. The exception is a problem report that reached the website, as described above. What is on a server is deleted when its period ends; for anything else, ask the server owner.

## People who run a server

The server owner, not the publisher, controls the data kept on their device, how long it is kept, whether to record calls and devices, whether problem reports go on to the publisher, and who can join. They are responsible for protecting it and for complying with their country's rules about it.

## Open source and modified copies

The code of the app and the server is published for anyone to review: https://github.com/Abdullahsm366/lockdown-chat. This policy describes the official versions only. A copy changed by someone else may behave differently.

## Changes and contact

If what the program does with data changes, we will update this policy with the new version. The text inside your copy applies to that copy.

Contact: contactme@lockdown.chat, or https://github.com/Abdullahsm366/lockdown-chat/issues (a public page that anyone can read, so do not post private information there).
