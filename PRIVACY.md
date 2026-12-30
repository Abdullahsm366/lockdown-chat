# Privacy Policy

This policy describes what the Lockdown Chat app for Android (version 0.2), the local server program (version 0.4) and the chat page that the server opens in a browser actually do. Publisher: Abdullah sm. Effective date: the day this version is published.

## In short

- The app and the local server send the publisher nothing: not your messages, your name or your contacts. They use no publisher server, no advertising and no tracking.
- Private messages are encrypted between you and the recipient. The neighborhood room is not secret: everyone on the network can read it.
- Messages are kept on neighborhood servers for 7 days by default, and these servers copy them to each other.
- Your name is visible to people around you and to neighborhood members, and your phone passes on other people's messages unless you turn that off.
- No independent expert has reviewed the encryption yet. Do not rely on it alone if exposure of your messages would put you or others in danger.

## What reaches the publisher

The app asks for no phone number, email or password, and sends us no data. It connects to the local servers you choose, to other servers of the same neighborhood network when you move between them, and over Bluetooth to nearby phones with the app and to neighborhood computers you agree to join. The local server program sends us nothing either. If you write to us yourself, we receive what you wrote.

The project's website is separate from the app and the server. What the website receives is described in the website section of the privacy page there.

Sites you download the app from, such as GitHub, have their own policies.

## What is kept on your phone

- Your identity: keys that the app creates on your phone, and the name you type. It does not have to be your real name.
- Your messages, the names and public keys of people the app has learned about, and the people you blocked.
- The servers you added: their name, address, join code and Wi-Fi network name.
- The certificate fingerprints of other servers in the same neighborhood, to check them when you move around, and your answer about each computer that asked to connect over Bluetooth.
- Voice messages, and the photos, videos and files that you send or download, in the app's private storage.
- The last Wi-Fi network you chose to share from the app, with its password.
- Encrypted or public messages that your phone carries for others for a limited time.

Private keys are stored encrypted. The app does not add its own encryption to messages, names, files or that Wi-Fi password on the phone; they are protected by your phone's lock and its system. The app does not back up its data to the cloud, and does not delete your messages from your phone automatically.

## Your name and the radar

- Your phone broadcasts a Bluetooth signal that holds a random code, not your name. When a phone with the app connects to it, the two exchange names and public keys automatically. This exchange itself is not encrypted.
- People around you see your name on their radar with your signal strength, from which they may estimate how close you are.
- Turning off "Show my name to people nearby" stops Bluetooth completely. It does not hide your name from the server you connect to.
- When you connect to a server, your name reaches every member of the neighborhood network, and they can tell that you are connected.
- Your card (your name and public key) can travel with your messages to the phones that carry them, and stays stored there.
- The radar shows the names of surrounding Wi-Fi networks and Bluetooth devices as those devices broadcast them. They are displayed, not stored.

## The neighborhood room is not secret

Room messages are signed by their sender but not encrypted. They can be read by every member, by everyone who runs a server on the network, by the phones that pass them on, and by people who join later while the messages are still kept. The same applies to files sent there. Do not post anything you would not want everyone to know.

## Private messages

The content of a private message is encrypted on your device and opened on the recipient's device. Servers and phones in between cannot read it.

However, whoever carries the message can see the identity of the sender and the recipient, the time it was sent and its approximate size, and an identity can be linked to a name. So "who messaged whom, and when" is not hidden from server owners or from those who pass the message on.

A name does not prove who someone is. Compare the "safety number" face to face to be sure. Anyone who gets into your unlocked phone, or the recipient's, can read the messages stored on it.

## Calls and voice messages

- Voice and video calls are encrypted between the two phones and pass through the neighborhood's servers. The servers cannot hear or see them, but whoever runs them can know who calls whom, when, and roughly how much data passes.
- The app does not record calls and the server does not store them. The other person may record with other means.
- If a call is not answered, a missed-call notice may stay in the chat. It is kept and copied like any private message.
- A voice message is recorded only while you record it in the app, and is kept in the chat. In a private chat it is encrypted. In the neighborhood room everyone can hear it.

## Photos, videos and files

- When you choose "photo" or "video", the app makes it smaller and removes the hidden data about the place and the device before sending. It is sent under a general name, such as photo.jpg. What appears in the picture itself is sent.
- When you choose "file", it is sent exactly as it is, with its name and any hidden data in it.
- Each file is encrypted with its own key before it is uploaded to the server. In a private chat only the recipient gets the key. In the neighborhood room the key is in the public message, so everyone on the network can open the file.
- In private chats, pictures of up to 1 MB download to your phone automatically. Anything else, and everything in the neighborhood room, downloads only when you tap it, apart from a small preview inside the message.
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
- Photos, videos and files: 7 days from upload. A copy fetched by another server is kept for 7 days from its arrival there.
- Unfinished uploads: if sending a file is interrupted, the encrypted part that arrived stays on the server so that sending can continue. After two hours it can no longer be continued, and the program deletes it in its next cleanup, which runs every hour while the server is on.
- Name, public key and last-seen time: about 30 days after the person was last seen on the network.
- Whether this server let the person in: with their name, for the same 30 days.
- Blocked people: until the server owner removes the block.

The server owner can make the 7-day period shorter or longer. When it ends, the program deletes the data from its database, but traces may remain on the disk until they are overwritten.

The server owner sees members' names, who is connected and when they were last seen. The program uses your device's network address temporarily, to connect and to prevent flooding, and does not store it in its database.

## Copies between neighborhood servers

Neighborhood servers copy their records to each other so that the network keeps working if one of them goes off. A single message, text or voice, private or public, may therefore be on every computer in the neighborhood network, along with members' cards. Files and videos are copied only to servers they are requested from or pass through.

Each server counts the period from when its own copy arrived, so a copy may remain on one server after it was deleted from another.

## Nearby computers over Bluetooth

A server owner can turn on Bluetooth on their computer. It is off until they do. While it is on:

- The computer looks for nearby phones with the app and contacts them. If you have not added that server, the app asks you once whether to join, and does not give the computer your name before you agree. It remembers your answer.
- If you agree, or if you added that server earlier, your phone and the computer exchange names and public keys, encrypted messages, and room messages.
- If the server also lets you in, you become a member, and your name and public key spread to the neighborhood's servers. If joining it is open to anyone, the same can happen to people whose cards your phone carries.
- The server owner sees the names of the phones connected to the computer over Bluetooth.
- To stop Bluetooth in the app completely, turn off "Show my name to people nearby".

## LoRa and two-way radio

A server owner can attach a LoRa device or a two-way radio to their computer. Nothing is sent this way until they do. While it is attached:

- The server sends by radio short private messages, including a shared Wi-Fi password, for people who are not connected to the network at the time, some short text messages from the neighborhood room, and names with public keys when another device asks for them. Voice messages, videos and files are not sent by radio.
- Anyone in range with a suitable receiver can read the room messages, names and public keys, and can see who sends to whom and when. Range can extend well beyond the neighborhood. The content of private messages stays encrypted.
- What is sent by radio can be recorded and kept by strangers, and the 7-day period does not apply to their copies.
- A two-way radio also sends the owner's call sign with every packet, which may identify the owner.
- What the server receives by radio is stored and copied like any other message.
- The server stores the device's address and the call sign in its settings until the owner removes the radio.

You cannot choose from the app or the chat page whether a message goes by radio. Ask the server owner if this matters to you.

## Your phone passes on other people's messages

- This feature is on from the start. Your phone carries other people's messages for up to 7 days, up to about 2,000 messages or 16 MB.
- Your phone can read only the public ones. In the same way, other people's phones carry your messages.
- Your phone automatically allows phones connected to it over Bluetooth to collect your encrypted mail from the server and bring it to you. The permission lasts one hour at most and is renewed while they stay connected. They cannot read private messages.
- To stop carrying messages for others: Settings, then "Relay messages for others". Your phone stops accepting new messages to pass on; those it already carries stay until they are delivered or expire.

## Android permissions

- Nearby devices and local network: to find phones and servers and connect to them.
- Location: Android requires it to list surrounding Wi-Fi networks, and for Bluetooth search on older versions. The app does not read, store or send your location.
- Camera: for video calls, and to read QR codes. The app does not save this picture. To take a photo or video to send, the app opens your phone's camera app.
- Microphone: during a call, and while you record a voice message. Not at any other time.
- Notifications: to alert you. The text of a private message, or the name of the person calling, may appear in the notification; you control this in your phone's settings. A shared Wi-Fi password does not appear in it.

## The chat page in a browser

- The page comes from the server over an unencrypted connection (http). Someone who controls the network may see room messages and names, and could change the page itself, and then take your keys, read your private messages and write as you.
- The browser ties your account to the server's address, such as 192.168.1.10. On another network, a computer with the same address could read the account and messages stored in your browser.
- The page keeps your keys and your last 1,500 messages, including voice messages you received and Wi-Fi passwords shared in private chats, in the browser's storage without additional encryption. Do not use it on someone else's device.
- "Move my account" shows a text that holds your private keys, so that you can paste it into the page of another server. The page does not send this text to any server. Anyone who gets it can read your private messages that reach them and write in your name, so do not send it to anyone. It stays in your device's clipboard if you copy it.
- Clearing the site's data in the browser deletes your identity and messages there.

If the server owner adds the Wi-Fi password to the QR code, everyone who scans the code can read it.

## Control of the server computer

This part concerns the server owner. These actions happen only when the owner asks for them on the control page, except the last one.

- Searching for networks: the results appear on the control page and the program does not store them. Windows may ask for location permission, because it treats nearby networks as a location. The program does not read the computer's location.
- Joining a network: the program hands the password to the operating system, which may save it. The program does not save it.
- Broadcasting a network: the program holds its name and password while it is running and does not write them to its database. On Linux the system keeps them until the network is stopped. They also appear in the QR code, so everyone who scans it can read them.
- The Wi-Fi name and password that the owner types in the server settings are different: they are stored in the server's database, without encryption, until the owner removes them.
- Keeping the server running: this option is off at first. When the owner turns it on, the program starts when they sign in to the computer and holds off automatic sleep. Turning it off undoes both.
- The server stores its own last local addresses, to warn the owner when the address changes.

## Deletion, and what cannot be deleted

- You can delete any private chat from your phone, along with its files in the app. Copies you saved to your phone stay. This version has no button that deletes only the room's messages.
- Deleting from your phone does not delete the message from the recipient's phone or from servers, and does not stop a message that has not arrived yet. A message cannot be taken back once sent.
- Uninstalling the app or clearing its data deletes your identity, messages and files in the app from your phone. They cannot be recovered.
- Blocking works on your phone only. A block by a server owner works on that server only, not on the rest of the neighborhood.
- The publisher cannot delete or recover the data in the app or on local servers because the publisher does not have it. What is on a server is deleted when its period ends; for anything else, ask the server owner.

## People who run a server

The server owner, not the publisher, controls the data kept on their device, how long it is kept and who can join. They are responsible for protecting it and for complying with their country's rules about it.

## Open source and modified copies

The code of the app and the server is published for anyone to review: https://github.com/Abdullahsm366/lockdown-chat. This policy describes the official versions only. A copy changed by someone else may behave differently.

## Changes and contact

If what the program does with data changes, we will update this policy with the new version. The text inside your copy applies to that copy.

Contact: https://github.com/Abdullahsm366/lockdown-chat/issues (a public page that anyone can read, so do not post private information there).
