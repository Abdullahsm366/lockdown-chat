# Lockdown Chat user guide

By Abdullah sm · Server 0.14.0, with the phone app · 1 January 2027

Lockdown Chat lets a neighbourhood keep talking when the internet is down. A computer at home runs the server, nearby phones connect to it over Wi-Fi, and the computers link to each other to form one network.

**Where to start**

- You have a computer and want to run the server: section 2.
- You only want to chat from your phone: section 6. To chat from a computer: the last part of section 6.
- You need help, or can give it: the part on help and rescue requests in section 6.
- You want to link several houses: sections 9 and 10.
- Something does not work: section 12.

## Contents

- [1. What works today](#1-what-works-today)
- [2. First start in five steps](#2-first-start-in-five-steps)
- [3. Run the server on a computer](#3-run-the-server-on-a-computer)
- [4. The control page: every option](#4-the-control-page-every-option)
- [5. Which technology to use](#5-which-technology-to-use)
- [6. Chat from a phone's browser (iPhone and Android)](#6-chat-from-a-phones-browser-iphone-and-android)
- [7. The phone app](#7-the-phone-app)
- [8. Calls](#8-calls)
- [9. Link the computers of a neighbourhood](#9-link-the-computers-of-a-neighbourhood)
- [10. Connect boosters to the computer and router](#10-connect-boosters-to-the-computer-and-router)
- [11. Prepare for a power and internet outage](#11-prepare-for-a-power-and-internet-outage)
- [12. Fix problems](#12-fix-problems)
- [13. Privacy and safety](#13-privacy-and-safety)
- [14. Limits and advanced options](#14-limits-and-advanced-options)

## 1. What works today

The software is at an early stage. This table shows what you can rely on and what still needs testing, so that you do not find out during an outage.

| Feature | State in this version |
|---|---|
| Server, and chat from a phone's browser | Works. It ran on a real Windows PC in several versions between 0.3.2 and 0.5.1. In 0.5.1 two browsers on that PC exchanged messages and the old messages were kept. Version 0.6.0 also ran on that PC, and the data from 0.5.1 was kept. Version 0.7.0 was tried on that PC with test data from 0.6.0: the members and private messages were kept after encryption and after a restart, and the recovery code opened the data. Version 0.8.0 was tried on Linux and on that PC with test data from 0.7.0: the members and messages were kept, and a rescue request went through to its end. Version 0.12.0 was tried on Linux, also with 50 servers and 500 simulated phones on one computer, and was updated from 0.6.0 with test data. The project's owner tried 0.12.0 on their own devices and 0.13.0 on a real Windows PC, and reports that both work. The report is general, so single features are not confirmed. Version 0.13.0 adds problem reports. A real phone connected to 0.3.2 through the router. Not yet tried on a real Mac, in Safari, or in a real internet outage |
| Phones finding the server by themselves, and the fixed address ending in `.local` | Built. Tried between simulated networks on Linux. The fixed address opened on a real Windows PC, from that same PC. Not tried from a real phone |
| Messages from a computer, with Lockdown Chat for Windows | First published with version 0.13.0. A program of its own, for Windows only so far. Tried on Linux between simulated computers with an imitated microphone and camera, and the Windows program under Wine. The project's owner tried 0.12.0 on their own devices and 0.13.0 on a real Windows PC, and reports that both work. The report is general, so single features are not confirmed, such as calls or Bluetooth. Version 0.13.0 adds problem reports. The last part of section 6 has the details |
| Languages | English, Arabic and French, new in version 0.14.0 of the server and of Lockdown Chat for Windows, and in the Android app 0.10.0. They follow the language of your device, and you can choose another one. Tried in a browser, in the iPhone simulator and in tests of the Android screens, not on real phones yet |
| Problem reports | New in version 0.13.0 of the server and of Lockdown Chat for Windows, and in the Android app 0.9.0. A report sent by hand from the Android app on a real phone reached the owner's server 0.13.0 and then lockdown.chat. From Lockdown Chat, reports were tried only between simulated computers on Linux. A report after a real crash has not been tried on a real device |
| Lock for the control page | New in server 0.10.1, and off until you turn it on. Tried in a browser with a simulated fingerprint reader. Not tried with real Windows Hello or Touch ID |
| Updating the server without internet | Works. Tried on Linux between two servers, and on a real Windows PC from 0.5.0 to 0.5.1 and from 0.7.0 to 0.8.0. The published file `lockdown-update-0.13.0.zip` was tried over 0.6.0 on Linux and on a simulated Windows only. Not tried on a Mac |
| Help and rescue requests | New in server 0.8.0, in the browser page. Tried on one real Windows PC and on linked servers on one computer, not in a real neighbourhood. Also in the Android app from 0.5.0, tried on an emulator |
| Linking the servers of a neighbourhood | Works. Tried in a simulation of 50 servers and 500 people, not in a real neighbourhood |
| Sending files from the browser | Works, up to 25 MB per file |
| Voice messages and push to talk | The Android app records them, and the browser page plays them. Live talking was tried between two Android emulators through the server, but not yet straight between two phones. No separate result from a real phone yet. The browser cannot record |
| Finding and joining Wi-Fi networks from the control page | The search found a network on a real Windows PC. Joining was tried in simulation only |
| Broadcasting a Wi-Fi network from the computer | Built. Tried in simulation only |
| Bluetooth on the computer | Built. Tried in simulation only |
| LoRa and two-way radio | Built for short messages only, from the computer and from the Android app, and needs an extra device. Tried with imitated devices, not real ones |
| Android app | In development. This guide describes version 0.10.0. Download it from the [Releases page](https://github.com/Abdullahsm366/lockdown-chat/releases). It was tried on an Android 15 emulator. An earlier version worked directly between two real phones. The project's owner tried 0.8.0 on their own devices and reports that it works. The report is general, so single features are not confirmed. Version 0.9.0 adds problem reports, and one sent by hand from a real phone arrived. The owner reports that messages, and voice and video calls through the server, worked with it between two real phones. Nothing else in 0.9.0 has a result from a real phone yet. Version 0.10.0 adds Arabic and French, and has no result from a real phone yet |
| Updating the Android app from the server | Built. Tried on an Android 11 emulator only |
| Extra ways to connect in the Android app | Built, and off until you turn them on. Some were tried between two emulators, and some have not yet run between two devices. Section 7 has the details |
| iPhone app | A test version, 0.6.0. Tried in the iPhone simulator, with no result from a real iPhone yet. The browser page is easier for an iPhone |
| Voice and video calls | In the Android app and in Lockdown Chat for Windows, between two people on the neighbourhood network. A voice call was tried on the emulator, and 30 seconds of video and voice outside it. The project's owner reports that voice and video calls through the server worked between two real phones with Android 0.9.0. Sound and picture quality are not recorded, and calls without a server have no result from real phones |

No independent expert has reviewed the encryption. Do not rely on this software alone if exposure of your messages would put you or others in danger.

## 2. First start in five steps

You need a computer, a Wi-Fi router and a phone. The router does not need internet.

1. Connect the computer to the router, by cable if you can.
2. Start the server program (section 3). The control page opens in the browser.
3. Connect the phone to the same Wi-Fi network.
4. With the phone's camera, scan the code under **Add a phone**.
5. Enter your name and tap **Join**.

Repeat steps 3 to 5 on a second phone, then send a message between them. If it arrives, the server is ready. Now unplug the router from the internet and try again. That is the test that matters.

## 3. Run the server on a computer

There are two programs, and each works without the other:

- **Lockdown Server** is the server of the house. It runs on every system in the table, and this section is about it.
- **Lockdown Chat** is for writing to people from a Windows computer. Its file is `lockdown-chat-windows.zip`. The last part of section 6 describes it.

Lockdown Server is a single file and needs no installation. Download the right one and extract it before opening it.

| Computer | File |
|---|---|
| Windows 10 or 11 | `lockdown-server-windows.zip` |
| Windows on ARM | `lockdown-server-windows-arm.zip` |
| Mac with an Apple chip | `lockdown-server-mac-apple.tar.gz` |
| Mac with an Intel chip | `lockdown-server-mac-intel.tar.gz` |
| Linux | `lockdown-server-linux.tar.gz` |
| Raspberry Pi, 64-bit | `lockdown-server-raspberry64.tar.gz` |
| Raspberry Pi, 32-bit | `lockdown-server-raspberry32.tar.gz` |

The system warns you at the first start because the files are not signed with a developer certificate. Before you pass the warning, check that the file came from this repository's Releases page, and compare its checksum with `SHA256SUMS.txt`.

### Windows

1. Right-click the file, choose **Extract All**, then open the program.
2. If SmartScreen appears, choose **More info**, then **Run anyway**.
3. When the firewall asks, allow the program on **private** networks. It may ask again after each update that you open from a new folder. If phones cannot connect after an update, look for this window first.
4. The control page opens in the browser. The program itself has no window. This is normal.

The first time, the program puts one shortcut in the Start menu and one on the desktop. If you delete them, they do not come back.

If Smart App Control blocks the program, there is no button to pass it. [Microsoft says](https://support.microsoft.com/en-us/topic/what-is-smart-app-control-285ea03d-fa88-4d56-882e-6698afdb7003) that a single program cannot be exempted. You can only turn the feature off in the Windows Security app. That lowers the computer's protection, so use another computer if you prefer to keep it on.

**Make the network private.** In Windows 11: Settings, Network & internet, Wi-Fi, Manage known networks, your network, then **Private** under Network profile type ([Microsoft's steps](https://support.microsoft.com/en-us/kb/4043043)).

**Stop the computer from sleeping.** In Windows 11: Settings, System, Power & battery, Screen, sleep, & hibernate timeouts. When the computer sleeps, the server stops. The option below holds off idle sleep for you, but closing a laptop's lid can still put it to sleep.

### Mac

1. Double-click the archive to extract it, then open the program.
2. If macOS blocks it, open System Settings, then Privacy & Security, scroll to Security and click **Open Anyway**. [The button stays for about an hour](https://support.apple.com/guide/mac-help/open-a-mac-app-from-an-unidentified-developer-mh40616/mac) after you try to open the program.
3. Enter your login password. The control page opens in the browser.

The program runs in a Terminal window. Leave the window open.

### Linux and Raspberry Pi

```
tar xzf lockdown-server-linux.tar.gz
./lockdown-server-linux
```

The control page opens in the browser. The server runs in the terminal, so leave it open. To stop it, press **Stop server** on the control page, or Ctrl+C in the terminal.

On a machine without a screen, add `-no-browser`. The joining code then appears in the terminal itself.

### Opening, stopping and starting automatically

- **Closing the page does not stop the server** on Windows. To stop it, press **Stop server** at the top of the control page. Messages stay saved.
- **To open the page again**, start the program again. Two copies will not run together. The page's address on the server computer is `http://localhost:7480/admin`, and since version 0.10.1 the program opens it there instead of at `127.0.0.1`.
- **To start automatically:** turn on **Start with the computer and keep it awake** on the **Settings** page, or on the **Next step** line when it is offered there. It is off at first. After a power cut the server starts when someone signs in to the computer, not before. We tried this option on Linux only.
- **The control page opens on the server computer only.** No phone can open it. To keep other people at that computer out of it too, turn on its lock (section 4).

## 4. The control page: every option

<img src="images/control-full.png" alt="The Home page" width="760">

The names and Wi-Fi networks in the pictures are examples from a test run.

The top shows the server's name, how many people are connected now, how many messages are waiting, and the **Stop server** button. Below it is a menu with seven pages:

| Page | What is on it |
|---|---|
| **Home** | The code for adding phones, a few numbers, and the state of connections and members |
| **Requests** | Help and rescue requests in the neighbourhood |
| **Members** | Who can join, and blocking a person |
| **Connections** | Cable, Wi-Fi, broadcast, Bluetooth, LoRa and two-way radio |
| **Neighbours** | Linking the computers of the neighbourhood |
| **Security** | The lock for this page, the security log, the record of calls and devices, and the recovery code |
| **Settings** | The name, start-up, updates and the check number |

### Home

The **Next step** line suggests the most useful thing still missing: connecting the computer to a network, scanning the code with a phone, installing a newer version, keeping the server running, writing down the recovery code on Windows, or linking a neighbour's computer. It disappears when nothing is missing.

**Adding a phone**

<img src="images/panel-join-code.png" alt="The code, with a join code required and the Wi-Fi saved" width="300"> <img src="images/panel-more.png" alt="The More ways window" width="300">

| Option | What it does |
|---|---|
| The square code (QR) | Opens the chat on a phone |
| The address under it | For people who cannot scan. They type it in the phone's browser exactly as shown, with `http://` |
| **Which network are the phones on?** | Appears when the computer is on more than one network. Choose the one the phones use. The code changes with it |
| **More ways** | Opens a window with the next three options |
| The fixed address, such as `http://lockdown-3fa2c1.local` | Stays the same when the numbers in the computer's address change. Some older phones cannot open it. See the note below the table |
| **Let the code connect phones to your Wi-Fi** | Open it, enter the router's Wi-Fi name and password, and press **Save Wi-Fi**. Two codes then appear: the first joins the network, the second opens the chat. Anyone who scans the code can read the password, so use a network set aside for the neighbourhood and not your private one |
| **Print as a poster** | A sheet with the code and the address, to put up at the door or a meeting place |

**Agree on one address from the start.** The browser treats the numeric address and the fixed address as two separate pages, each with its own account and messages. Stay with the one you started with, or move your account first as shown in section 6. The square code opens the numeric address.

### Requests

<img src="images/panel-requests.png" alt="The Requests page with four requests from a test run" width="620">

This page is new in version 0.8.0. It lists the open help and rescue requests of the whole neighbourhood, the most urgent first. A dot beside **Requests** in the menu means that a rescue or medical request is open. Section 6 explains how people ask and answer.

| Button | What it does |
|---|---|
| **Hide** | Phones connected to your server no longer get this request. The rest of the neighbourhood still sees it. The button then says **Show**, which brings it back |
| **Block person** | Blocks the writer on your server, as on the **Members** page |

- Only the person who asked can change the state of a request or finish it.
- Hiding and blocking are written to the security log.
- One person can have 3 open requests. People new to the network share a limited allowance.
- A false request is possible. A signature proves who wrote it, not that it is true. **New on the network** beside a name means that the person joined less than a day ago.

### Members

<img src="images/panel-people.png" alt="The Members page" width="620">

**Who can join?**

| Choice | When it fits |
|---|---|
| **Anyone on the network** | The original setting. Suits a network open to the whole neighbourhood |
| **Only people with the join code** | For a known group. The code has 12 letters and digits. People who scan the QR code do not need to type it |
| **No one new. Current members stay** | When the group is complete |

**Change the join code** cancels the old code and any printed posters. It does not remove any member.

The join code protects this computer only. Someone who joined through a neighbour's computer needs this computer's code too, while people you already let in stay. The **Public room** is shared by all linked computers, so one open computer lets its people read and write there. If you want a closed room, every computer has to use a code.

The list shows the members of the neighbourhood. A green dot means connected to this server now. Otherwise you see when the person was last seen. A search box appears once there are eight members.

**Block** stops a person on this server only. They can still use the other servers. Blocking also changes the join code, so print the poster again if you require a code. Undo it in the list **Blocked on this server**. If the person has linked several computers to one account, the block covers all of them, and the page says so before you confirm.

### Connections

<img src="images/panel-wifi-found.png" alt="The Connections page after a search for networks" width="620">

Each way to connect has one row with its state, such as **Working**, **Off** or **Needs a device**. Press a row to set it up. They all work at the same time, and what arrives by one goes on by the others, so you do not choose between them. Cable needs no setup.

What is available depends on the system:

| Ability | Windows | Linux | Mac |
|---|---|---|---|
| **Find networks** | Yes. Windows 11 may ask for location permission | Yes, with NetworkManager | No |
| Connect to a network | Yes | Yes, with NetworkManager | By typing its name |
| **Own Wi-Fi broadcast** | If the card supports Wi-Fi Direct | If the card supports it | No |
| **Bluetooth** | If it has Bluetooth LE | If it has BlueZ | No |
| **LoRa** and **Two-way radio** | Yes, with an extra device | Yes, with an extra device | Yes, with an extra device |

**Wi-Fi**

1. Open the **Wi-Fi** row and press **Find networks**. Each network is shown with its signal and protection.
2. Press **Connect** beside a network, and enter its password if asked.
3. For a hidden network, press **Connect to a hidden network, or type its name**.

Take care: joining another network takes the computer off its present one, together with every phone that relies on it. Join networks that ask for a user name, such as company networks, from the system settings.

**Own Wi-Fi broadcast**

This turns the computer itself into a Wi-Fi point, without a router. Open the row, enter a network name and a password of 8 to 63 English letters or digits, then press **Start broadcasting**. The program suggests a name that contains the server's name, and everyone in range sees it, so change it if you do not want that. The code on the **Home** page then changes to the new network by itself.

The range is short because it depends on the computer's own card. Use it as a stopgap when the router fails, not to cover a neighbourhood. Press **Stop broadcasting** to end it.

**Bluetooth**

Turn on the switch in the **Bluetooth** row to let the computer exchange messages with nearby phones that have the app, even when they are not on the Wi-Fi.

- It is off at first. The server remembers your choice.
- It carries messages, and not files or calls.
- It serves 4 phones at a time, then moves on to others.
- It does not help people who use the browser page.
- If joining is open, the app asks the phone's owner before it joins your neighbourhood. After they agree, their name spreads to its servers. You are not asked: phones can join without your permission. Choose a join code if you do not want that.

**LoRa and two-way radio**

<img src="images/panel-radio.png" alt="The LoRa row, opened" width="620">

These usually reach further than Wi-Fi but are very slow, so they carry short messages only. Use them to connect two houses that Wi-Fi cannot link. Each end needs a device attached to its server computer. People write from their phones as usual.

> **Not tried on real devices.** LoRa was tried with a program that imitates the device, and two-way radio between two servers without any transmitters. Test it yourself before you rely on it.

What you need:

- **LoRa:** a device with the Meshtastic firmware. Choose your region in it once with the Meshtastic app, or it does not transmit.
- **Two-way radio:** a radio with a KISS modem, such as the free Dire Wolf program and a sound cable.

Steps:

1. Open the **LoRa** or **Two-way radio** row and press **Add this radio**.
2. Under **Where is it plugged in?**, choose the USB port, or **On the network, by address** and then enter the device's address and port.
3. For a two-way radio, enter **Your radio call sign**. It is sent with every packet.
4. Press **Start this radio**. Nothing is sent by radio before that. Its state appears in the same row, with a **Remove** button.

What to expect:

- A private message goes by radio when the person is not connected to any linked computer. If nothing was ever heard from them by radio, it waits 10 minutes first.
- Short messages of the public room go too, but most of them stay off the radio when the room is busy.
- A distant person's name appears in the list only after something is heard from them. Start with a short message in the public room from each end.
- Files and sound stay on Wi-Fi and cable. The notice about a file in a private chat can arrive by radio before the file can be opened.
- Anyone in range can read and record names and public room messages. Private messages stay encrypted, but others can see who sends to whom.
- On Linux, your user must be in the group `dialout` to use a USB device. Some systems call it `uucp`.

### Neighbours

<img src="images/panel-neighbourhood.png" alt="The Neighbours page with its options open and two servers linked" width="620">

It shows the servers linked to yours, and how many of the neighbourhood's computers are running now. Under **Link a computer**, three options open when you press them:

| Option | What it does |
|---|---|
| **My neighbour wants to join me** | Shows the neighbourhood key, 16 letters and digits. Computers with the same key become one network |
| **I want to join my neighbour** | Enter the key from the neighbour's computer and press **Join network**. It replaces your own key |
| **A computer does not appear?** | Enter the other computer's address, such as `192.168.1.20`, and press **Link**. Your own address, to give to a neighbour, is there too |

Give the key to server owners only. Someone who has it cannot read private messages, but can flood the network or drop messages from it. The steps for linking are in section 9.

### Security

<img src="images/panel-security-on.png" alt="The Security page with the record turned on. The lock at the top is still off" width="620">

This page is new in version 0.7.0, and the lock is new in 0.10.1. What is on it stays on this computer and is not copied to neighbours.

#### Lock the control page

The lock keeps other people who use this computer out of the control page. It is off until you turn it on.

<img src="images/panel-lock-form.png" alt="Turning on the lock" width="620">

1. Open **Security**, and under **Lock the control page** turn on **PIN or password**.
2. Choose a **PIN** (at least 6 digits) or a **Password** (at least 8 characters), and type it twice.
3. Press **Show me the recovery code**, write the code on paper, keep it away from the computer, and tick the box. The lock cannot be turned on before that.
4. Press **Turn on the lock**.
5. If you like, turn on **Face or fingerprint** too. After that, either one opens the page.

<img src="images/control-locked.png" alt="The control page while it is locked" width="440">

- **While the page is locked the server keeps running** and messages arrive.
- **Lock now** locks it at once. It also locks by itself when it is not used for 15 minutes. **Lock when not used for** changes that to 5 minutes or one hour.
- **If you forget it,** press **I forgot it** on the locked page and type the recovery code. This opens the page, turns the lock off, and erases the PIN or password and the fingerprint. Then you can set a new one. Without the code there is no other way in.
- **After 5 wrong attempts** you have to wait: 30 seconds at first, then longer, up to 15 minutes. A face, a fingerprint or the recovery code still opens the page during that time. The security log notes wrong attempts.
- Changing the lock, or turning it off, asks for the PIN or password again if you typed it more than 5 minutes ago.
- **Face or fingerprint** is checked by Windows or macOS on this computer, and the server never sees or stores it. On Windows, set up Windows Hello first. Without a suitable camera or reader, Windows asks for its own PIN. It does not work on Linux.
- **What the lock does not do:** it does not stop someone who uses your own account on this computer and changes the program's files. So lock the computer too.
- If you go back to version 0.8.0, the page opens without a lock.

We tried the lock in Chromium with a simulated fingerprint reader, and with the Windows program under Wine, which runs Windows programs on Linux. Real Windows Hello, Touch ID and Safari have not been tried.

#### The logs and the recovery code

**Security log.** Always on. It shows who joined, blocks, refused logins with their IP address, changed rules, linked computers and updates. Each line is erased after 30 days. **Erase the log** erases it all now.

**Calls and devices.** Off until you turn on **Record who calls whom, and from which device**.

| List | What it shows |
|---|---|
| **Calls** | Who called whom, when, for how long, and voice or video |
| **Devices, for experts** | The IP and MAC address, model, system and app version of each connection |

- Members are told before they connect, and see a lasting sign. Someone who does not agree cannot use this server.
- What people say and write is never recorded, and the server cannot read it.
- The list is never complete. The browser page and the Android app from version 0.4.0 ask first. Older apps, such as Android 0.3.0, connect without being told, so nothing is recorded about them. A person on another server shows as "someone else".
- A MAC address or a model does not prove which phone it was. Most phones show each network an invented MAC address.

**Stored data.** Everything the server stores is encrypted on the disk.

- **On Windows** the key is tied to your Windows account. Press **Show the recovery code**, write it on paper, and keep it away from the computer. **Without it the data is lost** if Windows is installed again or the disk moves to another computer.
- **On a Mac and Linux** the key is a file in the data folder. Turn on the system's own disk encryption to protect against theft.

#### Moving the server to another computer

1. On the old Windows computer, open **Security** and write down the recovery code. On a Mac or Linux, skip this step.
2. Press **Stop server**.
3. Copy the whole data folder (its place is in section 14) to the same place on the new computer.
4. If it came from Windows, make a text file named `recovery.txt` in the copied folder, and put the code in it.
5. Start the program on the new computer. It deletes `recovery.txt` by itself once the data has opened.

Never run both copies at the same time.

#### The first start after 0.6.0 or earlier

The public versions go from 0.6.0 straight to 0.13.0, and then to 0.14.0, which adds Arabic and French. The versions between 0.6.0 and 0.13.0 were not published, so what this guide calls new in 0.7.0, 0.8.0, 0.9.0 or 0.10.1 also reaches you when you update from 0.6.0.

The first start encrypts the old data, and can take a while if there is a lot of it. **For 10 minutes** you can still go back to 0.6.0. After that the unencrypted file is erased, and earlier versions no longer start with this data. So check soon after updating that your members and messages are there.

- If you may want to go back later, stop the server and copy its data folder (section 14) before you update. That copy is not encrypted, so keep it safe.
- If you go back, the messages and members added while the new version ran are not there, and they do not return when you update again.

### Settings

<img src="images/panel-settings.png" alt="The Settings page" width="620">

| Option | What it does |
|---|---|
| **Name** | What neighbours see, such as "Corner house". Press **Save name** after changing it |
| **Let nearby phones find this server by themselves** | On at first. Announces the name you gave the server, and its address, to everyone on the network, and over Bluetooth if that is on and your computer can do it. If you turn it off, phones join by the code or by typing the address, and linked servers may need your address typed in |
| **Hide the name from people who have not joined** | They see "Lockdown Chat" instead. Press **Save name** after choosing it |
| **Start with the computer and keep it awake** | Starts the server when someone signs in, and holds off idle sleep. Off at first |
| **Updates** | The state of your version, adding an update file, and the place for the Android app's file so that phones can download it without internet (section 7). Explained below |
| **Problem reports** | Errors that the programs noted, and whether they may go on to lockdown.chat. Explained below |
| **Check number** | Twenty digits that identify your server. Anyone can copy your server's name, but not this number. Someone who joins from the app without scanning the code compares it with the one on their phone. The Android app shows it from version 0.3.0 |

Under the check number are the version, how long messages are kept, and the size of stored files.

Do not use your family name or house number as the server's name if you do not want people who have not joined to recognise you. The name is broadcast to those nearby.

### Updates

<img src="images/panel-updates.png" alt="The updates section after a newer version arrived. The number 0.6.1 is an example from a test run" width="420">

An update travels from server to server without internet, so it is enough that one house adds it. The program does not look for updates on the internet.

1. Where there is internet, download the update file from the project's Releases page. Its name starts with `lockdown-update-`. For version 0.14.0 it is `lockdown-update-0.14.0.zip`.
2. On the **Settings** page, press **Add an update file** and choose the file as it is, without extracting it.
3. The file reaches the linked servers by itself, and each owner sees a dot beside **Settings** in the menu, and on that page a button such as **Update to version 0.6.1**.
4. Each owner presses the button on their own computer. The server restarts, and phones reconnect by themselves. Messages stay saved.

- Nothing is installed until the owner presses the button, and a file without the project's signature is refused.
- If the new version does not start within 90 seconds, the earlier one comes back by itself and a message tells you so. It also comes back if the new version keeps stopping before it has run for ten minutes.
- This works from version 0.6.0, the first published version with this button. Updating from 0.6.0 with the file of 0.13.0 was tried on Linux and on a simulated Windows, not on a real Windows PC. The first start after 0.6.0 encrypts your stored data, and after 10 minutes you cannot go back to 0.6.0. To keep a way back, stop the server and copy its data folder before you update.
- If you have a version before 0.6.0, or do not want to use the file, download the latest release yourself, stop the server, put the new program in place of the old one, and start it. Your messages stay, because both use the same data folder. Keep the same folder and file name. If you put the new program in another folder and **Start with the computer and keep it awake** is on, turn it off and on again. Otherwise the old program starts at the next sign-in, it cannot open the encrypted data, and the server stays off.
- An update file can also carry the Android app, which people then download from the server's page. If you put an `app.apk` file there yourself, people get yours, unless the update brings a newer version of the app. The server passes on updates of Lockdown Chat for Windows in the same way. People with Android app 0.3.0 or later get the update inside the app (section 7). With 0.2.0 or earlier, install the new file over it by hand.

### Problem reports

When something goes wrong, Lockdown Server, Lockdown Chat for Windows and the Android app from 0.9.0 note the error on the device. A report about it helps to find the fault. It goes to the owner of the server, and from there to the project only if the owner allows it.

<img src="images/panel-reports.png" alt="Problem reports on the Settings page. The two reports are examples from a test run on Linux" width="620">

| A report holds | It does not hold |
|---|---|
| The kind of error, a code, and the place in the program where it happened | Messages, or the names of people, servers, networks and files |
| The version of the program, the system, and the maker and model of the device | Keys, join codes, network addresses or your place |
| The day, and a note if you write one | Who sent it, or the hour |

- **A report reaches the server** only after the person has seen it whole and pressed **Send**, unless they chose to send automatically. Section 6 shows how on a Windows computer, and section 7 in the Android app.
- **Reading a report:** open its line and press **Show**. The list does not say who sent it. In a small home, the model of the phone or computer can still give it away, and so can the note.
- **A report about the server itself:** press **Report a problem**, write what happened, and press **Save the report**. If the server stopped because of an error, a line at the top of the page offers this after the next start.
- **Errors of this server:** choose **Ask me**, **Send automatically** (at most one a day) or **Do not send**.
- The chat page in a phone's browser sends no reports. Android apps before 0.9.0 and iPhone apps before 0.5.0 do not send any either.

**Send reports to lockdown.chat when there is internet** is off until you turn it on.

- It is the only time the server contacts the internet by itself. Without internet, reports wait.
- Your internet provider can then see that your home contacts lockdown.chat. The website and Cloudflare, which carries it, see your internet address, and Cloudflare could read the reports.
- Only reports whose sender left **May also go to the project's website** on are passed on, at most 20 a day. Only the author of the project reads them there.

Reports stay on the server for up to 90 days, at most 500 of them. **Delete all reports** removes them from your server, but not those that already reached the website. To have one deleted there, write to contactme@lockdown.chat with its number, the `id` in the report.

### Warnings at the top of the page

| Warning | What to do |
|---|---|
| This computer's address changed | Best: give the computer its old address back by reserving it in the router (section 10), and browser users' accounts return. Otherwise print the poster again. Only people who saved their account text get their account back (section 6) |
| Some phones say it is a later day | Check this computer's date. If it is wrong, set it |
| This server stopped by mistake earlier and was started again | It runs again, and there is nothing you must do. **See the report** shows what was noted, and **Not now** hides the line |
| Another computer runs with a copy of this server's data | Stop the program there, delete its data folder, and start it again. The two cannot link, and messages can get lost |

## 5. Which technology to use

Use Wi-Fi as the base, cable wherever you can, and Bluetooth for people who are near but off the network.

| Technology | Good for | Carries today | How to turn it on |
|---|---|---|---|
| The router's Wi-Fi | The house and its surroundings | Messages, files and calls | Put the computer and phones on the same network |
| Network cable | Computer to router or repeater | Messages, files and calls | Plug it in. No setup |
| Broadcast from the computer | Emergencies without a router | Messages, files and calls | **Connections**, then **Own Wi-Fi broadcast** |
| Bluetooth on the computer | Nearby phones with the app | Messages. No files or calls | The **Bluetooth** switch under **Connections** on the control page |
| LoRa or two-way radio on the computer | Two distant houses that Wi-Fi cannot link | Short messages only, slowly | **Connections**, then **LoRa** or **Two-way radio**, with a device at each end |
| Bluetooth between phones | The app without any server | Text and voice clips. No files or calls | Works inside the app |
| Relaying | Passing a message through phones on the way | Messages | On by default in the app |

The Android app adds ways that work without a computer. All of them are off until you turn them on, except the first on a new installation. Section 7 explains them:

| Way | Good for | Carries | Needs |
|---|---|---|---|
| Wi-Fi without a computer | People on the same router | Text, voice clips, calls, pictures and files | A working router |
| Hotspot from your phone | A group nearby without a router | Text, voice clips, calls, pictures and files | Scanning a code on the screen |
| Wi-Fi Direct | Two Android phones close together | Text, voice clips, calls, pictures and files | Android 10 or later |
| Wi-Fi Aware | Two phones close together | Text, voice clips, calls, pictures and files | Android 10 or later, and support in both phones |
| Classic Bluetooth | Two Android phones close together | Text and voice clips | An earlier pairing, or picking the phone from a list |
| Long range Bluetooth | Two phones further apart | Text and voice clips | Android 10 or later, and support in both phones |
| Touching two phones (NFC) | A quick exchange face to face | Text and voice clips | NFC in both phones |
| Carrying messages by hand | A place no network reaches | File: text and voice clips. Codes: a few messages for one person | A USB stick or memory card, or a camera |
| By sound | Two phones in one room | Text only | A loudspeaker and a microphone |
| LoRa | Longer distances than Wi-Fi | Text only, slowly | A Meshtastic device on each side |
| Walkie-talkies | People who own an analog radio | Text only, slowly | An audio cable or a modem |

The software does not use UWB, SMS or satellites. SMS was left out on purpose: the permission it needs makes Google's protection block installing the app from outside the store, [in the countries where that protection is on](https://developers.google.com/android/play-protect/warning-dev-guidance).

## 6. Chat from a phone's browser (iPhone and Android)

There is nothing to install. This is the easiest way for an iPhone today. An early iPhone app is described at the end of section 7.

### Joining

<img src="images/phone-join.png" alt="The joining screen" width="260"> <img src="images/phone-list.png" alt="The list of chats" width="260">

1. Connect to the server's Wi-Fi. If the phone says the network has no internet, choose to stay on it.
2. Scan the code with the camera, or type the address in the browser.
3. Enter **Your name**. No phone number or email is asked for.
4. Enter the **Join code** if the page asks for it, then tap **Join**.
5. After the first join, the page asks you to save your account text. Tap **Save it** and copy the text to a safe place. It is your way back to your account if the page's address changes.

### Three rules that protect your browser account

Your account and messages are stored in the browser itself, not on the server. So:

- **Always use the same address.** Another address, such as a neighbour's server, gives you a new account without your old messages. To stay the same person there, move your account as shown below.
- **Do not use private browsing, and do not clear the site's data.** Either one loses the account and its messages.
- **On an iPhone, open the page every few days.** Safari deletes [a site's data after seven days of browser use without any interaction with that site](https://webkit.org/?p=10218). We have not tested this on a real iPhone.

### Moving your account to another address

You need this if you move to a neighbour's server, or if the computer's address changes. Copy the text before the change, because the old page does not open after it.

<img src="images/phone-move.png" alt="The first screen with the box for an account from another page" width="260">

1. On the old page, open **Move my account** under the list of people, then tap **Show the text** and copy it.
2. On the first screen of the new page, open **I already have an account on another page**.
3. Paste the text and tap **Use this account**.

People see the same person, with the same safety number. Old messages stay on the old page and do not move. Use the account on one page at a time.

If the address has changed and you had not saved the text, ask the server's owner to give the computer its old address back in the router. Your page and account then open as before.

> **This text is a secret.** Anyone who has it can read your new messages and write as you. Send it to no one.

### Chatting

<img src="images/phone-chat.png" alt="A private chat with a file" width="260"> <img src="images/phone-room.png" alt="The public room" width="260">

- **Public room:** everyone in the neighbourhood can read it. It is not private. Use it for announcements, such as where to find water and medicine.
- **Private chat:** tap a person's name. Messages are encrypted between the two of you. A green dot means they are connected somewhere in the neighbourhood now.
- **If they are not connected**, write as usual. The message waits on the server for seven days.
- **File:** sends a picture or file up to 25 MB. The receiver taps **Open**, then **Save**. Sound and video play inside the chat if the browser supports their format. If the connection breaks while sending, the page tries again and goes on from where it stopped, as long as it stays open.
- **What a picture says about you:** from server 0.10.1 the page removes the place, the time and the device from a picture before sending it. If it cannot, and for videos that the browser recognizes, it asks you first. GIF files and all other files are sent as they are, with everything stored inside them. Pictures sent from the page with earlier versions still contain these details.
- **Voice message:** if you receive one, tap **Play voice message**. The number beside it is its length. An iPhone needs iOS 18.4 or later, and a Mac needs macOS 15.4 or later, [according to Apple's notes](https://developer.apple.com/documentation/safari-release-notes/safari-18_4-release-notes). We have not tried this on Apple devices.
- **Wi-Fi:** this button appears in private chats only. It sends a network's name and password to that person. Fill them in and tap **Share**. Nobody else can read it, but the person can pass it on, and the only way to take it back is to change the password in your router. People who use Android app 0.2.0 see it too.

| Shown under your message | Meaning |
|---|---|
| Waiting for the server | It has not left your phone. It is sent when the connection returns and the page is open |
| Stored on the server | It reached the server. The person has not received it, or has not accepted your request yet |
| Received | It reached their device. It does not mean they read it |
| Not sent | It was refused. The reason is at the bottom of the chat |

Messages in the public room never show "Received".

### Help and rescue requests

> **A request does not reach an ambulance, the fire service or any authority.** If you can call them, call first. It reaches your neighbours on this network only, and nobody can promise that someone comes.

This is new in version 0.8.0. **Help requests** is the first line in the list of people.

<img src="images/help-pick.png" alt="The kinds of request" width="230"> <img src="images/help-form.png" alt="Writing a rescue request" width="230"> <img src="images/help-mine.png" alt="The request after publishing" width="230">

**To ask for help:**

1. Open **Help requests** and tap **Ask for help**.
2. Choose the kind: **Rescue**, **Medical**, **Water**, **Food**, **Help** or **General**.
3. Say what happened, where, and how many people. All of it is optional, but without a place nobody knows where to go.
4. Tap **Publish now**. If you are offline, the page keeps the request and sends it when the connection returns, as long as the page is open.

**Everyone on the network can read the request, the place and your name, and it cannot be taken back.** It needs nobody's approval and goes ahead of ordinary messages. Leave private health details for a private chat.

"Copied to 3 computers in the neighbourhood" counts this server and the servers linked directly to it that have version 0.8.0 or later. It does not say that anyone has read the request.

<img src="images/help-alarm.png" alt="The alarm on a neighbour&#x27;s phone" width="230"> <img src="images/help-offer.png" alt="Offering help" width="230"> <img src="images/help-offers.png" alt="The offer, as the person who asked sees it" width="230">

**To help someone:** open the request, tap **I can help**, choose when you can be there, and tap **Send offer**. Only the person who asked sees your offer. The two of you can then write to each other in private. If you did not know each other, they can write to you only until the request ends or you tap **I cannot help any more**, unless you wrote to them yourself.

**When an offer arrives:** tap **They are coming**. The neighbourhood then sees "Somebody said they are coming", and others can still offer help. If the person does not arrive, tap **Nobody came**. When it is over, tap **Finish request**. Your page and the pages of others then erase the place and details.

<img src="images/help-list.png" alt="The list, the most urgent first" width="230"> <img src="images/help-sounds.png" alt="Choosing which requests make a sound" width="230">

| Kind | How long it counts as current | Sound at first |
|---|---|---|
| Rescue, Medical | 24 hours. After that it moves to **No news** and stays for some days | On |
| Water, Food, Help | 48 hours | Off |
| General | 72 hours | Off |

- Before the time runs out, your page asks whether you still need it. Answer **Yes, I still need it** to renew it.
- **Alarm sounds**, at the bottom of the list, sets the sound for each kind. You can silence a kind, but its requests still reach you.
- **The page can ring only while it is open and the screen is on.** Tap the page once after opening it, because browsers block sound before a touch.
- **Hide this request for me** removes one request from your list only.
- If you blocked someone, their rescue and medical requests still appear, without a sound, and the details open when you tap.
- Hidden mode ends when you publish a request, because a request shows your name. You can offer help and stay hidden.
- You can have 3 open requests. A fourth replaces your oldest one, but never a rescue or medical request with one that is less urgent.
- The Android app from version 0.5.0 has these requests in its own tab (section 7). Earlier versions show them as ordinary messages in the public room.

### Checking who someone is

<img src="images/phone-verify.png" alt="The safety number after tapping Verify" width="260">

Anyone can enter any name. To be sure, tap **Verify** on both devices while you are together, and compare the safety numbers. If they match, you are writing to the right person.

### Message requests: when someone new writes to you

<img src="images/phone-request.png" alt="A request and its three buttons" width="260"> <img src="images/phone-reach.png" alt="Who can reach me" width="260">

The first message from someone you have not written to does not open a chat. It waits under **Message requests** in the list of people, with the person's name and a short code beside it. Files, pictures, voice messages and Wi-Fi passwords are not opened there. You only see what kind they are.

| Button | What happens |
|---|---|
| **Accept** | The chat opens, and the person now sees "Received" |
| **Refuse** | The request is deleted, and so is what this person sends you later in private |
| **Block** | The same, and you no longer see what they write in the public room |

Nobody is told what you chose. The sender only keeps seeing "Stored on the server". Writing to someone also accepts them. A request is deleted after 30 days.

Open **Who can reach me** under the list of people to choose:

| Option | What it does |
|---|---|
| **New people after my approval** | The original setting. They arrive as requests |
| **Everyone** | New people can write to you directly |
| **No one new** | Messages from new people are dropped, and you see no request |
| **Hidden mode** | Others do not find you in the member list, and you look away to those who know you. People you write to see your name. You cannot write in the public room while hidden |
| **Refused and blocked** | Everyone you refused or blocked, with **Undo** beside each |

Hidden mode hides you from other members, **not from the owner of the server**. The owner still sees you in the member list and in the records, and servers see who you write to.

The **Block** button at the top of a chat blocks that person on your device. It is not the same as a block by the owner of a server, which closes that server to a person.

Before version 0.8.0 this line was called **Requests**. The Android app has message requests and hidden mode too (section 7). So does the iPhone app.

### If the server keeps a record of calls

<img src="images/phone-record.png" alt="The question before you connect" width="260"> <img src="images/phone-recording.png" alt="The lasting sign" width="260">

The owner of a server can turn on a record of calls and devices (section 4). The page then tells you what is recorded and for how long, before you connect. **I agree, go on** connects you. **Leave** does not, and you cannot use that server. While you are connected, the sign **This server records calls** stays at the top. Press it to read the text again.

What you say and write is never recorded, and the server cannot read it.

### Limits of the browser page

- No notifications. Open the page to see what is new. Only help requests ring, and only while the page is open.
- No calls and no sound recording, because browsers block the microphone on a page without a trusted certificate. No Bluetooth. Calls and recording are in the Android app.
- The page reaches the phone over an unencrypted connection inside the network. Someone who controls the network could change it, and then take your keys, read your private messages and write as you. **Use it only on a network you trust.**
- The browser ties your account to the computer's address, such as 192.168.1.10. If another computer has the same address, even on another network, it could read what the browser stored for that address.
- The page keeps the last 1500 messages.

### Messages from a computer: Lockdown Chat for Windows

First published with version 0.13.0. Lockdown Chat is a program of its own for writing to people from a computer, with a large screen and a keyboard. It has an account of its own and does not need a server on that computer. It is for Windows only so far. On a Mac or Linux, open the chat page in the browser, as on a phone.

> Tried on Linux in Chromium, between simulated computers: joining, a message request, answers, a picture, a help request, the lock, calls with sound and video, voice messages, linking and a problem report. The microphone and camera were imitated. The Windows program was tried under Wine. The project's owner tried 0.12.0 on their own devices and 0.13.0 on a real Windows PC, and reports that both work. The report is general, so single features are not confirmed. Version 0.13.0 adds problem reports. There is no separate result for calls with a real phone, Firefox, real Bluetooth, or a real Wi-Fi search. Some of it may not work on your computer.

**Install it**

1. Download `lockdown-chat-windows.zip` from the Releases page, or `lockdown-chat-windows-arm.zip` for Windows on ARM. Compare its checksum with `SHA256SUMS.txt`.
2. Right-click the file, choose **Extract All**, and move the folder to a place where it will stay.
3. Open `lockdown-chat-windows.exe`. If SmartScreen appears, choose **More info**, then **Run anyway**. If the firewall asks, allow it on **private** networks.
4. Your browser opens the page. It opens on this computer only. The program puts one shortcut in the Start menu and one on the desktop.

**Make your account**

<img src="images/pc-account.png" alt="The first page" width="620">

1. Choose **No, I am new** and type your name.
2. Under **Servers near you** press **Join network**. Compare the number with the check number on the server's **Settings** page, and press **The numbers match, join**. If your server does not appear, press **Type the address of a server**.
3. Press **Show the code**, write the recovery code on paper, and keep it away from the computer. **Without it, your account is lost with the computer.**

<img src="images/pc-radar.png" alt="The radar on a computer" width="620">

| Page | What it is for |
|---|---|
| **Radar** | Servers, people who use the app, Wi-Fi networks and Bluetooth devices near you. Closer to the middle is a stronger signal. The position does not show the direction |
| **Chats** | The public room, private chats and message requests |
| **Help requests** | Asking for help and offering it, as described above. **Alarm sounds** is at the bottom |
| **Ways to connect** | A switch for each way, the servers you joined, and a Wi-Fi network from this computer for when there is no router |
| **My account** | Your name, your devices, the recovery code, the lock, hidden mode, who may write to you, and closing the program |

<img src="images/pc-chat.png" alt="A chat on a computer" width="620">

- **Sending:** press Enter to send, and Shift with Enter for a new line. The paper clip sends a file up to 25 MB, or drag the file into the chat. Files need a server.
- **Pictures:** JPEG, PNG and WebP pictures are sent without the place, the time and the device. For other pictures and for videos, the program tells you first that the file goes as it is.
- **Without a server** you reach people on the same network directly, with messages and voice messages, and phones near you by Bluetooth. Calls and files need a server.
- **Messages arrive while the browser is closed**, as long as the program runs. On Windows it starts with the computer once you make an account. Turn that off with **Start with Windows** under **My account**.
- **Alarms ring only while the page is open**, also in the background. Allow the browser's notices when the page offers it.
- **Stop the connection**, at the bottom of the menu, stops all sending and receiving. What you write waits.
- **To close it completely,** use **Close the program** under **My account**. Closing the tab is not enough.

<img src="images/pc-ways.png" alt="Ways to connect on a computer" width="620">

**Voice messages.** Press the microphone beside the message box, speak, and press **Send**. A message lasts up to 30 seconds. **Cancel** throws it away. The browser asks once for the microphone.

**Calls.** In a private chat press **Call** or **Video call**.

<img src="images/pc-call-in.png" alt="A video call comes in" width="620">

- The other person answers with **Answer**, which sends sound only, or **With camera**.
- When the connection gets weak, the picture goes first and then the sound. You can write to each other all the time, and what stopped comes back by itself.
- A call needs a server that both of you are connected to, and a browser that can encode sound and pictures itself, such as Chrome or Edge. If yours cannot, the page says so.
- If a call comes while no page is open, the program opens one. It has to be running. If the page is locked, unlock it to answer.
- You cannot call someone who uses the page in a phone's browser. Calls between this program and a real phone have no separate result yet.

**On the same computer as the server.** Lockdown Server and Lockdown Chat run side by side. You can close or delete either one without the other. The computer has one Bluetooth and one hotspot, and they belong to the server while it runs. It passes your messages on. When the server is closed, Lockdown Chat uses them itself.

**Updates.** Lockdown Chat gets a new version from the server that it is connected to, and installs it only when you agree. You can also close it with **Close the program** and put the new file in place of the old one. Your account and messages stay. An update of this program through a server has no separate result yet.

**One account on several computers.** You can link up to four more computers to an account. New messages arrive on all of them, and what you write on any of them goes out in your name. A phone can be one of them, with Android app 0.8.0 or later or iPhone app 0.4.6 or later (section 7). The server needs version 0.11.0 or later.

1. Join both computers to the same server. On the new one, choose **Yes, on another device** at the first start, and join the server when the program asks.
2. On the new computer press **Show a code here**. A code of 8 letters and digits appears.
3. On your first computer open **My account**, press **Link a device**, then **Type the code of the other device**, and type the code.
4. Each computer shows six digits. Type the digits of each one on the other when it asks. This proves that nobody is in between.
5. On the new computer press **Yes, link**.

<img src="images/pc-link-digits.png" alt="The first computer asks for the digits of the new one" width="620">

> A linked device reads your messages and writes in your name. Type the digits only if the new computer is yours and in front of you.

<img src="images/pc-user-account.png" alt="My account with a linked computer" width="620">

- **The first computer is the main device.** Only it can link and remove devices, and only its recovery code brings the account back. If you lose both the main device and that code, the account cannot be brought back.
- **Old messages** do not come by themselves. On the main device press **Send old messages** beside the new computer, and choose **The last 30 days** or **Everything**. Files come only if the server still has them.
- **If a computer is lost,** press **Remove** beside it on the main device. Nothing new reaches it. If it is connected at that moment, its messages are erased. If not, what is on it stays there.
- When a device is added, a notice appears on your devices. If it was not you, remove it.
- The servers and the people you write to can see how many devices your account has.

**Joining two accounts.** If you made one account on each of two computers, you can make one out of the two.

1. Join both to the same server, turn off hidden mode on both, and remove linked devices first if there are any.
2. On both open **My account** and press **Join two accounts**. On the account that you want to keep choose **This account stays**, and on the other one **The other account stays**. Keep the one that more people know.
3. Go on with the code and the digits, as for linking, and confirm with **Yes, join them**.

<img src="images/pc-merge.png" alt="Which account stays" width="620">

- It counts after at least three days during which the server runs. Until then both accounts work as before, and either computer can stop it with **Stop it**.
- **After that it cannot be undone.** People then see one person and one conversation. Whom you blocked in one account is blocked in both.
- The servers and the people who know both accounts learn at once that the two belong to one person. Stopping it does not take that back.

**The lock.** It is off at first. Turn on **Lock of this program** under **My account** and choose a PIN or a password, and add your face or fingerprint if you like. It is separate from the lock of the control page. Messages still arrive while it is locked. If you forget it, the recovery code of your account opens it.

**The page opens only from the program.** If you copy its address into another browser, it does not open. Double-click the program again instead.

**Problem reports.** If something goes wrong, you can tell the owner of your server. Under **My account** press **Report a problem**.

<img src="images/pc-report.png" alt="A report before it is sent. It comes from a test run on Linux" width="340">

1. Write what happened, if you like. Do not write names or addresses.
2. Read what will be sent. It is shown whole, and it holds no messages, names, keys, addresses or place.
3. Turn off **May also go to the project's website** if only the owner of your server should have it.
4. Press **Send**. The page names the server that gets the report, and it goes to no other.

- **Ask me** is the choice at first. After a crash, a line offers the report once, and nothing goes without you. **Send automatically** sends at most one a day, without a note, and only to the server you are connected to when you choose it. **Do not send** also deletes reports that wait.
- If your server is older than 0.13.0 or out of reach, press **Save**. The report stays on this computer, and you are asked again when a server can take it.
- A server takes three reports a day from one account, and one on its first day. The rest go later by themselves.
- **Sent reports** lists their numbers for 90 days. With a number you can ask for a report to be deleted from the website (section 4).

**An account from the browser page** can be brought here with its account text.

**What it cannot do yet:**

- LoRa and two-way radio plug into the server, not into this part.

## 7. The phone app

> **The app is new and has not been tried much on real phones. If it gives you trouble, the browser page is there too.** This section describes version 0.10.0, with a short part about the iPhone at the end. The project's owner tried 0.8.0 on their own devices and reports that it works. The report is general, so single features are not confirmed. With 0.9.0 a problem report sent by hand from a real phone reached the server and then lockdown.chat. The owner also reports that messages, and voice and video calls through the server, worked between two real phones. Nothing else in 0.9.0 has a result from a real phone yet. On an emulator, updating from 0.8.0 to 0.9.0 kept the account, and a report of a deliberate crash reached a test build of the server. On an emulator, 0.8.0 was installed over 0.7.0 and kept a chat. Linked with an earlier version of the computer program, it exchanged messages, old messages, files and a voice call, a device was removed, an account came back with its recovery code, and joining two accounts was begun and stopped. No separate result yet: linking with Lockdown Chat 0.12.0 or 0.13.0, and a join that runs its 72 hours. In 0.7.0 two emulated phones without a server made a voice call and exchanged a picture and a 14 MB file, which went on after a break. The lock of 0.6.0 opened there with the number and with a simulated fingerprint. With 0.5.1 a help request went from publishing to finishing there with server 0.8.0, and stopping sent nothing until it was turned on again. With 0.4.0 these worked there too: a voice message, a picture and a voice call. An earlier version worked directly between two real phones. Relaying, the camera and sound quality have no separate results from real devices, so test them yourself before you rely on them. The pictures are the app's own screens with sample data.

It needs Android 8 or later. It adds to the browser page: notifications, your position in a help request, Bluetooth, the radar, relaying neighbours' messages, calls, push to talk, and ways to connect that need no computer.

New in 0.10.0: the app in Arabic and French, beside English. New in 0.9.0: problem reports. New in 0.8.0: one account on several devices, a recovery code for your account, and joining two accounts. If you have an earlier version, update it. In 0.7.0 two phones on the same Wi-Fi can call each other and send pictures and files without a server. Version 0.6.0 brought a lock for the app, and phones on the same router that find each other without a computer. Version 0.5.1 brought a button that stops all sending and receiving, a switch for each way to connect, the names of the phones connected over each way, and a clear message when a call cannot start. Version 0.5.0 brought help and rescue requests, and security fixes. Version 0.4 brought message requests, "Who can write to me?", hidden mode, a call log, and encryption of what the app keeps on the phone.

### Installing from outside the app stores

**Server owner:** name the app's file `app.apk` and put it next to the server program, or in the place shown under **Updates** on the **Settings** page. The file's original name starts with `lockdown-chat-`. Download it where there is internet, from the project's [Releases page](https://github.com/Abdullahsm366/lockdown-chat/releases), under `android-v0.10.0`. A download link then appears on the joining page.

<img src="images/phone-apk.png" alt="The app download link on the joining page" width="260">

**Phone owner:**

1. Open the server's page and tap **Download the Android app from this server**.
2. Open the file from the notifications or the Downloads folder.
3. If the phone blocks it, tap Settings, allow installs from this source, and go back.
4. Tap Install.

If you have an earlier version, install the new one over it. Your messages and your server stay. Updating this way worked on the emulator. The first start encrypts your old messages and files.

**From phone to phone:** **Settings** has the button **Send the app to a phone nearby**. Choose Quick Share or Bluetooth. Both work without internet. This has no separate result between two real phones.

**Prepare the phone before an outage.** On 30 September 2026 Google began checking the identity of app developers in Brazil, Indonesia, Singapore and Thailand, and [plans to widen this in 2027](https://android.gadgethacks.com/news/google-android-sideloading-restrictions-sept-30-explained/). Directly downloaded APK files are not covered at present. If your phone blocks them later, allowing them goes [through the developer options with a 24-hour wait](https://www.androidauthority.com/google-android-advanced-flow-sideloading-rollout-begins-3700073/). An emergency leaves no time for that.

### First start

<img src="images/app-welcome.png" alt="The welcome screen" width="230"> <img src="images/app-name.png" alt="Entering a name" width="230"> <img src="images/app-permissions.png" alt="The permissions screen" width="230">

1. Tap **Get started**, then enter the name people will see.
2. Allow the permissions:

| Permission | Why | If you refuse |
|---|---|---|
| Nearby devices | To find phones over Bluetooth | No messages over Bluetooth |
| Location | Android requires it to list Wi-Fi networks. The app stores or sends where you are only when you add it to a help request | No networks on the radar |
| Notifications | To alert you to messages | No alerts |
| Camera | Asked for the first time you scan a code, take a picture or make a video call | You type the server's address by hand, and your calls are voice only |
| Microphone | Asked for at the first call or push to talk, and when you turn on sending by sound or a radio with a cable | No calls and no talking |
| Installing apps | Asked for at the first update from inside the app | You install the new version from the server's page |

3. In the **Network** tab, tap **Join a neighborhood server** and scan the code.
4. Write down your recovery code. **My devices and the recovery code**, further down, shows where it is.

**Do you have an account already?** Do not tap **Get started**. Tap **Link to my account on another device** if the other device works, or **I have a recovery code** if it is lost. Both are explained in the same place.

The first screen also tells you that every server keeps a security log for its owner (section 4).

A permanent notification says that Lockdown Chat is running. It is what keeps the connection alive while the app is in the background. Its **Stop** button is explained under the radar.

### Radar

<img src="images/app-radar.png" alt="The radar" width="300">

It shows what your phone picks up now. Closer to the centre means a stronger signal, which is not always a shorter distance. The position does not show a direction.

| Shape | Meaning |
|---|---|
| Diamond with a letter | A person with the app, linked to you directly |
| Small circle | A Wi-Fi network |
| Small empty diamond | A Bluetooth device without the app. You cannot message it |
| Square with a house | A server. If it is on your Wi-Fi network, it appears in the list under the radar without a signal strength |

- Tap a name to see its signal. A person has the **Write a message** button. A server has its details and the button to join.
- The row **Your phone’s technologies** under the radar opens all the ways to connect, explained below.
- The **All**, **Wi-Fi** and **Bluetooth** buttons filter the list.
- Devices appear under the name they broadcast. Some have none.
- If the top of the screen says that a neighborhood computer **is nearby over Bluetooth**, tap **Join** or **Not now**. Joining shows your name to everyone on that computer's network. The app asks once for each computer.
- Android refreshes Wi-Fi networks at most four times every two minutes.

### Stop everything with one button

<img src="images/app-stop.png" alt="The question before stopping" width="230"> <img src="images/app-stopped.png" alt="Sending and receiving is stopped" width="230">

New in 0.5.1. **Stop** at the top of the radar turns off all sending and receiving, over every way to connect. The same switch is in **Settings**, under **Sending and receiving**, and there is a **Stop** button in the permanent notification.

- The app asks first. A call in progress ends.
- **While it is stopped, nothing reaches you, requests for rescue included,** and your phone passes nothing on for others.
- You can still read and write. What you write waits, and goes out when you tap **Turn on**.
- It stays stopped after the phone restarts or the app is updated, until you turn it on yourself. A bar at the top of every page reminds you.
- It does not turn off the phone's own Wi-Fi or Bluetooth.

### Lock the app

<img src="images/app-lock-off.png" alt="Turning on the lock" width="230"> <img src="images/app-locked.png" alt="The locked app" width="230"> <img src="images/app-lock-on.png" alt="The settings of the lock" width="230">

New in 0.6.0, and off until you turn it on. It keeps somebody who holds your unlocked phone out of the app. It is not more encryption.

1. Open **Settings**, then **App lock**, and tap **Turn on the lock**.
2. Choose a number of 6 to 12 digits, and enter it once more. The app refuses numbers that are easy to guess, such as 123456.
3. If you like, turn on **Open with fingerprint or face**. It needs Android 10 or later, and on many phones only the fingerprint works.
4. Under **Lock after leaving the app** choose **At once**, 1, 5 or 15 minutes.

> **If you forget the number and the fingerprint does not work, nobody can open the app.** You would have to delete it and start over, without your messages. Your account comes back only with its recovery code, so write that down before you turn on the lock.

**While it is locked:**

- Everything still arrives. Notices do not say who it is from or what it says.
- Calls ring and can be answered, without the caller's name.
- Push to talk does not play by itself. Voices wait as messages. **Play push-to-talk while locked** changes this.
- After 5 wrong numbers you wait 30 seconds, and longer after each further mistake, up to an hour.
- If a fingerprint or face is added on the phone, the app asks for the number once.

**Asking for rescue from the lock page.** Whoever holds the phone can tap **Request for rescue** and send a rescue or medical request in your name, without the number. That is intended, for the case that you cannot do it yourself. It goes to everyone on the network. If sending was stopped or hidden mode was on, the page says so first, and sending the request turns that off. When you open the app, it tells you what was sent.

<img src="images/app-locked-rescue.png" alt="A rescue request from the lock page" width="230">

### Chats and "Where is your message?"

<img src="images/app-chats.png" alt="The list of chats" width="230"> <img src="images/app-chat.png" alt="A private chat" width="230"> <img src="images/app-where.png" alt="Where is your message" width="230">

The phone button at the top of the list opens the **Call log**. It holds your last 1000 calls, stays on your phone, and you can delete one call or all of them. Deleting a chat deletes its calls too.

Tap the status under any message you sent to see how far it got:

| Status | Meaning |
|---|---|
| Saved on your phone, not sent yet | There is no route now. It is sent by itself when one appears |
| On neighborhood server, not received yet | It waits for the person on the server |
| Carried by a nearby phone, not received yet | On its way through other phones |
| Sending over LoRa, not received yet | It goes out slowly over an extra device. The name of the way is shown |
| Received, or for example Received over Bluetooth | It reached their phone. We do not know whether they read it |
| Not delivered. Tap to send again | Seven days passed and they did not get it. Tap it, then tap **Send again** |

- **Safety number:** the lock button at the top of a chat. Compare it face to face. **Block** and **Delete chat from my phone** are there too.
- The **Neighborhood room** in the app is the **Public room** of the browser page. It is public and not encrypted.

<img src="images/app-room.png" alt="The neighbourhood room" width="230"> <img src="images/app-network.png" alt="The Network tab" width="230"> <img src="images/app-settings.png" alt="Settings" width="230">

### Message requests, blocking and hidden mode

<img src="images/app-chats-request.png" alt="A request in the list of chats" width="230"> <img src="images/app-request.png" alt="What the request says" width="230"> <img src="images/app-hidden-mode.png" alt="Hidden mode" width="230">

**Message requests.** The first message from someone new waits under **Message requests** at the top of **Chats**. Open it and choose **Accept**, **Refuse** or **Block**. No one is told what you choose.

- Until you accept, links, pictures and files do not open, and calls from that person do not ring.
- Up to 5 messages from each person are kept, for 30 days.
- If the app says "You already know someone called …", this is a different person with the same name. Compare the safety number before you trust them.
- When you write to someone new, "Received" appears only after they accept.

**Who can write to me?** In **Settings**, choose **Everyone**, **New people after I accept** (the usual choice) or **No one new**. It covers messages and calls. People you accepted always reach you.

**Blocked and refused**, in **Settings**, lists everyone you shut out, with a button to undo it.

**Hidden mode**, in **Settings**, does the following:

- Others do not find you on the radar or in the member list, and you look away to people who know you. People you write to or call see your name.
- **The owner of the server still sees you**, and servers see who you write to.
- Bluetooth and every direct way between phones stay off. You reach people through the server only.
- Your phone does not pass on neighbours' messages, does not ring for calls (they appear as missed), and cannot write in the neighborhood room.
- A server older than 0.7.0 does not know hidden mode. The app asks you before it connects to one, because everyone there would see you.

### Requests: help and rescue in the app

> **A request does not reach an ambulance, the fire service or any authority.** If you can call them, call first. Nobody can promise that someone comes.

<img src="images/app-help.png" alt="The Requests tab" width="230"> <img src="images/app-help-pick.png" alt="The kinds of request" width="230"> <img src="images/app-help-form.png" alt="Writing a request" width="230">

This is new in version 0.5.0. The **Requests** tab, in the middle, shows the requests of the neighbourhood, the most urgent first. They are the same requests as in the browser page (section 6).

**To ask for help:**

1. Open **Requests** and tap **Ask for help**.
2. Choose the kind: **Rescue**, **Medical**, **Water**, **Food**, **Help** or **General**.
3. Say what happened, where, and how many people. Tap **Add my phone's location** if you want to send your position too. The app sends it only when you tap this button, and you can tap again to remove it.
4. Tap **Publish now**. Without a connection the request stays on your phone and is sent as soon as any connection returns, Bluetooth included.

**Everyone on the network can read the request, the place, the position and your name. It cannot be taken back.** It needs nobody's approval.

<img src="images/app-help-theirs.png" alt="Someone else&#x27;s request" width="230"> <img src="images/app-help-offer.png" alt="Offering help" width="230"> <img src="images/app-help-offers.png" alt="An offer has arrived" width="230">

**To help someone:** open the request, tap **I can help**, choose when you can be there, and tap **Send offer**. Only the person who asked sees it. Until the request is over they can write to you and call you, even if you did not know each other. Tap **I cannot** if you change your mind.

**When an offer arrives,** tap **They are coming**, and the neighbourhood sees "Somebody said they are coming". If the person does not arrive, tap **Nobody came**. When it is over, tap **Finish request**. The place and details are then deleted from the phones that received them, and the app asks whom you want to keep in your chats.

<img src="images/app-help-coming.png" alt="After you accept an offer" width="230"> <img src="images/app-help-keep.png" alt="Whom to keep in your chats" width="230"> <img src="images/app-help-sounds.png" alt="Alarm sounds" width="230">

| State | Meaning |
|---|---|
| Saved on your phone, not sent yet | It is sent by itself when a connection returns |
| Copied to 3 computers | That many servers have it. It does not mean that anyone has read it |
| Nobody confirmed yet | If you can help, do not wait for others |
| Somebody said they are coming | They have not arrived yet. You can still offer help |
| No news since … | The person did not say it is finished. They may be unable to answer |

- **Alarm sounds** opens from the bell at the top of the tab. Rescue and medical requests ring at first, and the others are silent. All of them still appear in the list.
- The phone's own silent mode still applies. If the system closes the app, it cannot alert you.
- You can have 3 open requests. Finish one before you publish a fourth.
- In hidden mode the button says **Leave hidden mode and publish**, because a request shows your name. If you want to hide while a request is open, the app offers to finish it first.
- The neighborhood room shows a new request as one line. Tap it to open the request.
- **Hide this request for me** removes one request from your phone only.
- If the phone's date looks wrong, the app asks you for the time before it publishes, because a request with a wrong time could be refused.

This was tried on an emulator with the server, from publishing to finishing. The sound of the alarm and the position have no separate results from a real phone yet.

### If the server keeps a record

<img src="images/app-record.png" alt="The question before connecting" width="230"> <img src="images/app-signs.png" alt="The lasting sign above the tabs" width="230">

If the owner records calls and devices (section 4), the app shows what is recorded before it connects. **Agree and connect** goes on, and **Do not connect** leaves. While you are connected, the sign **This server records calls** stays above the tabs. Tap it to read the text again.

### Push to talk

<img src="images/app-talk.png" alt="The talk panel" width="230"> <img src="images/app-talking.png" alt="While talking" width="230">

It works like a walkie-talkie between two people in a private chat. It does not work in the neighborhood room.

1. In the chat, tap the microphone beside the message box. The talk panel opens.
2. Hold the big button, and start speaking after the tone.
3. Lift your finger to send. Or slide it up and then lift it to cancel.
4. The small button beside it takes you back to typing.

- One press lasts up to 30 seconds. A press shorter than a second does not send a clip.
- **They hear you live** while you talk if you are both connected to a server and both have 0.3.0 or later, or you are linked over the same Wi-Fi and both have 0.7.0, and the other person has allowed your voice. Otherwise it arrives as a clip in the chat, which they play when they like, even when the only route is Bluetooth.
- **To hear someone automatically:** tap the lock at the top of their chat and turn on **Play voice automatically**. It is off for everyone until you turn it on, so choose people you trust. You hear them even when the app is not on the screen.
- Nothing plays by itself while the phone is on silent or vibrate, or the media volume is zero.
- Cancelling cannot take back what was already heard live.
- After the phone restarts, open the app once to listen again. A notification reminds you.
- The receiver can change the playback speed of a clip. People in the browser can play clips but not record them.

The only separate result for this is from two emulated phones. How fast the sound arrives, and how good it is on a real phone, are not known yet.

### Pictures, videos and files

<img src="images/app-media.png" alt="A picture, a file and a voice clip in a chat" width="230"> <img src="images/app-wifi-code.png" alt="Sharing Wi-Fi with a code" width="230">

The **+** button beside the message box opens a menu: **Take a photo**, **Record a video**, **Photos and videos**, **File**, and **Share Wi-Fi**.

- **Photos and videos:** the app makes them smaller before sending if they are large, and removes the place where they were taken.
- **File:** sent as it is, with everything stored inside it. A picture chosen this way keeps the place where it was taken, if it has one.
- **The limit** is 25 MB. If the connection breaks, sending or downloading goes on from where it stopped.
- They travel through the server, which keeps them for seven days. From 0.7.0, in a private chat, they can also go straight to a phone on the same Wi-Fi, as the next part explains. They do not go over Bluetooth, NFC or radio. If there is no way yet, they stay on your phone until there is one.
- Through the server, a small picture in a private chat, up to 1 MB, downloads by itself. Everything else downloads when you tap it. Then use **Save to phone** or **Open with another app**.
- Everyone on the network can open what you send in the neighborhood room.

**Straight to a phone on the same Wi-Fi, without a server.** Both phones need 0.7.0, and the two must be linked over the router, a hotspot or Wi-Fi Direct (section 7, "Phones on the same router").

- The file stays on the sender's phone. Keep the app open on both phones on the same Wi-Fi until it arrives. If the Wi-Fi breaks, it goes on from where it stopped.
- If the sender deletes the message before the file arrives, it cannot be downloaded any more.
- What people you accepted send this way downloads by itself, whatever its kind: up to 25 MB for a file, and 100 MB from one person and 500 MB from everyone in a day. The app also leaves 1 GB free on the phone. The rest waits until you tap it, or for a later day.
- During a call, files wait.
- If you are connected to a server and the other person is on its network, the file goes through the server as before.

### Sharing a Wi-Fi password

1. In a private chat, tap **+** and then **Share Wi-Fi**.
2. Enter the network's name and password, because Android does not let the app read the saved one. Or tap **Take it from a picture of a code** and choose a screenshot of the sharing screen in your phone's Wi-Fi settings.
3. Tap **Show QR code** so that someone beside you can scan it with any phone's camera, even without this app. Or tap **Send to** and the person gets it encrypted, with a **Join** button.

Whoever gets the password, or takes a picture of the code, can pass it on. The only way to take it back is to change it in the router. Joining from the code has no separate result on a real phone.

### The Network tab

It shows the server you are connected to, how many others are on it, how many of the known neighborhood computers are running, the servers on your network, and the ones you added. You can type a server's address instead of scanning, but scanning is safer because typing trusts the first server that answers. The app does not join a server older than 0.4.3 by a typed address.

In the app you are the same person on every server of the neighbourhood, unlike in the browser. If your server stops, the app is built to connect by itself to another server of the same neighbourhood that it finds on the Wi-Fi network. This has not been tried between real houses.

### Joining a server the phone found

<img src="images/app-server.png" alt="A server the phone found, with its check number" width="300">

Servers nearby appear by themselves on the radar and in the **Network** tab. Tap one to see its address and its **check number**, which has twenty digits.

1. Compare the number with the one on the owner's computer, on the **Settings** page.
2. If they match, enter the join code if the app asks for it, and tap **Join**.

If you scan the server's code, you do not need to compare the number.

| What you see | What it means |
|---|---|
| Your server, seen here | A server you joined before |
| New to this phone | You have not joined it. Compare the number first |
| Heard over Bluetooth, not on your Wi-Fi | Join the Wi-Fi network it is on, and it appears by itself |
| Careful: may be a copy | Another server has the same name, or a server you know has a different certificate. Do not join until you ask its owner |
| A Wi-Fi network marked "Perhaps a server's network" | Its name looks like the ones servers broadcast. A name proves nothing |

### Updating the app without internet

<img src="images/app-update.png" alt="The update card. The number 0.9.1 is an example" width="230">

When a newer version of the app reaches the server, a card saying "Version … is available" appears on the radar and in **Settings**.

1. Tap **Download and install**. If the download is interrupted, it goes on from where it stopped.
2. The first time, Android wants you to allow the app to install apps. Tap **Open the permission**, allow it, go back, and tap **Install**.
3. Agree when Android asks you. Your messages stay.

- Nothing is installed without your consent, and the app refuses any file that is not from its makers.
- The update reaches the server with a `lockdown-update-` file (section 4), or from a phone that got it in another house. Placing an `app.apk` file by hand lets people download it from the server's page, but does not bring up this card.
- The first update that arrives this way comes after 0.3.0. It was tried on an Android 11 emulator only.

### My devices and the recovery code

New in 0.8.0. Open **Settings**, then **My devices**.

<img src="images/app-devices.png" alt="My devices" width="230"> <img src="images/app-link-start.png" alt="Linking a device" width="230"> <img src="images/app-link-code.png" alt="The code for linking" width="230">

**One account on several devices.** An account has one main device and up to four more, such as this phone and a Windows computer with Lockdown Chat. Messages and calls reach all of them, and what you write on any of them goes out in your name.

Both devices must be on the same server, with version 0.11.0 or later. The new device must not have an account yet. If it has one, join the two accounts instead.

1. On the device that has your account tap **Link another device**. On a computer it is **Link a device** under **My account**.
2. On the new device choose the link when it starts for the first time: **Link to my account on another device** on a phone, or **Yes, on another device** on a computer. A new phone lists the servers on your Wi-Fi. Choose the one that the other device is on.
3. On one of the two choose to show a code. Scan it with the other one, or type its 8 letters and digits there. It does not matter which one shows it.
4. Each device shows six digits. Type them on the other one when it asks. After three wrong tries it ends, and you start again.
5. On the new device check the name of the account, and confirm.

> A linked device reads and writes in your name. Never show the code to somebody else, and link only a device that you hold in your hand.

- **Old messages** do not come by themselves. During the first 7 days the main device can send **The last 30 days** or **Everything**. Keep the app open while it sends.
- **Removing a device:** on the main device tap **Remove** beside it, then tap again. It gets nothing new and is told to erase the account. If it is stolen or switched off, what is already on it can stay there.
- When a device is added, a notice stays for a day. If it was not you, remove the device at once.
- **The main device** is the one that had the account first. Only it links and removes devices, and only it shows the recovery code. A linked device needs it to reach people whose app does not know several devices yet.
- The servers and the people on them can learn how many devices your account has.

**The recovery code.** It brings your account back if the phone is lost or broken: people still know you as the same person. **Your messages do not come back.**

<img src="images/app-recovery.png" alt="The recovery code" width="230"> <img src="images/app-recover.png" alt="Bringing the account back" width="230">

1. Tap **Show the code**. The app first asks for its own lock, or for the lock of the phone. Without either one it does not show the code.
2. Write the 56 letters and digits on paper, and tap **I wrote it down**. The app does not store the written code and never sends it.
3. **On a new phone** tap **I have a recovery code** on the first screen, type it, and tap **Bring my account back**. The app closes and opens again, and asks for your name.

> Whoever has the code can write and read in your name, and nobody can take that back. Keep it like money. Do not take a picture of it and do not send it to anyone. If the old phone still works, do not use it any more with this account. To use both, link them.

**Joining two accounts.** If this phone and another device have an account each, they can become one.

<img src="images/app-merge.png" alt="Joining two accounts" width="230">

1. Turn off hidden mode on both, and connect both to the same server. The account that goes into the other one must have no linked devices.
2. On both tap **Join two accounts**. On one choose **This account stays**, on the other **This account goes into the other one**.
3. Go on with the code and the digits, as for linking, and confirm.

- It takes effect after 72 hours at the earliest, and later if a device or the server is switched off. Until then either device can tap **Stop joining**.
- **After that it cannot be undone.** People see one person, with the name of the account that stays.
- Everyone on the server can learn that both accounts belong to one person.

### Settings

| Option | What it does |
|---|---|
| **Name** | Change it and tap **Save name** |
| **My devices** | Linked devices, the recovery code, and joining two accounts. Explained above |
| **Who can write to me?** | Everyone, new people after you accept, or no one new |
| **Blocked and refused** | The people you shut out, with a button to undo it |
| **Call log** | Your last 1000 calls, kept on this phone only |
| **Sending and receiving** | Stops everything, or turns it on again. Explained under the radar |
| **App lock** | A number, and a fingerprint or face if you like. Explained after the radar |
| **Hidden mode** | Explained above. While it is on, the next two options do not appear |
| **Show my name to people nearby** | When off, the normal Bluetooth stops completely, both sending and receiving. It is the same as the **Bluetooth Low Energy** switch in **Your phone’s technologies**. It does not hide your name from the server, and does not turn off what you turned on yourself in **Your phone’s technologies**. While it is on and **Wi-Fi without a computer** is on too, everyone on your Wi-Fi sees your name |
| **Relay messages for others** | Your phone carries neighbours' messages and cannot read the private ones. On by default. Uses more battery |
| **Mute all voice** | Nothing plays by itself. Others are not told |
| **Talk with two taps** | Tap to start and tap to send, instead of holding |
| **Language** | English, Arabic or French. At first the app follows the phone |
| **Your phone’s technologies** | A switch for each way to connect. Explained after this table |
| **Problem reports** | Tell the owner of your server about an error. Explained below |
| **Send the app to a phone nearby** | Gives the app's file to another phone without internet |
| **Privacy policy** and **Terms of use** | You can read them in the app without internet |

A line near the end of the page says whether what the app keeps is encrypted. If it says the update could not finish, free some space and restart the app.

### Report a problem from the app

New in 0.9.0. The app notes its own errors on the phone. You can send a report about them to the owner of your server, who needs server 0.13.0 or later.

<img src="images/app-crash-line.png" alt="The line after the app closed by itself" width="230"> <img src="images/app-report.png" alt="A report before it is sent" width="230"> <img src="images/app-problems.png" alt="The choices, and the reports you sent. Names and numbers are examples" width="230">

1. Open **Settings**, then **Problem reports**, and tap **Report a problem**. If the app closed by itself, a line at the bottom offers this at the next start.
2. Write what happened, if you like. Do not write names or addresses.
3. Read what is under **Exactly this is sent**. It holds the error, the version of the app, and the model and system of the phone. It holds no messages, names, keys, addresses or place.
4. Turn off **May also go to the project's website** if only the owner of your server should have it.
5. Check the server's name after **Goes to the server**, and tap **Send**. The report goes to no other server.

| Choice | What it does |
|---|---|
| **Ask me** | The choice at first. Nothing goes until you tap **Send** |
| **Send automatically** | At most one report a day, without a note and without showing it first, and only to the server you are connected to when you choose it |
| **Do not send** | Errors stay on the phone for up to 30 days. Reports that wait are deleted. You can still report a problem yourself |

- **Without a server that takes reports,** tap **Save as a draft**. It stays on the phone for up to 30 days, and the app asks again when there is one.
- **Sent reports** keeps their numbers for 90 days. With a number you can ask for a report to be deleted from the website (section 4, which also says who can read reports).
- A server takes three reports a day from one account, and one on its first day. The rest go later by themselves.

### Your phone's technologies: connecting without a computer

<img src="images/app-technologies.png" alt="Your phone&#x27;s technologies" width="230"> <img src="images/app-more-ways.png" alt="Other ways to connect" width="230"> <img src="images/app-hotspot.png" alt="Hotspot from your phone" width="230">

Open it from the row under the radar or from **Settings**. Since 0.5.1 every way has its own switch, and one that is off does not send, receive or search. The way through a server and Bluetooth Low Energy are on at first, and from 0.6.0 **Wi-Fi without a computer** as well on a new installation. Everything else is off until you turn it on, and it has to be on in both phones. Your choice is kept. After that you write in your chats as usual, and the app picks the route by itself.

- **Use only this** under a way turns off all the others. **Back to the usual: server and Bluetooth only** undoes it. The router way also returns, unless you had turned it off yourself.
- **Connected now** shows the names of the people your phone reaches over that way. "On" alone means that it is searching, not that somebody is there.
- The fewer ways are on, the fewer messages and requests for help reach you. Calls, pictures and files need the way through a server, or both phones on the same Wi-Fi.
- If every way is off, a sign above the tabs says so. Tap it to choose one.

> **No result from real phones is recorded for each of these ways, and none was tried with a real radio.** Between two emulated phones these worked: the same network without a server, with a voice call, a picture and a file in 0.7.0, Wi-Fi Direct, the hotspot, and classic Bluetooth. LoRa and the radio modem worked with imitated devices. These have never run between two devices: Wi-Fi Aware, NFC, the long range mode of Bluetooth, LoRa over Bluetooth or USB, and sending by sound. Test what you need before you rely on it.

**These run by themselves once they are on:**

| Way | How to use it |
|---|---|
| Wi-Fi without a computer | Phones on the same router find each other. It is on in a new installation, see below |
| Wi-Fi Direct | Turn it on in both Android phones and keep them close. Finding each other can take about a minute |
| Wi-Fi Aware | The same. If you see "Not in this phone", your phone does not support it |
| Classic Bluetooth | Connects by itself to a phone you paired before. With a new phone, one of you taps **Make my phone visible for 2 minutes**, and the other taps **Look for phones** and then the phone's name |
| Long range Bluetooth | Both phones must support it |

<img src="images/app-router-ask.png" alt="The question after an update" width="230">

**Phones on the same router.** Many homes have a router and no computer. Phones on it can write to each other and send voice clips, without a server or internet. From 0.7.0 they can also make voice and video calls and send pictures and files.

- For calls, pictures and files both phones need 0.7.0, and the two must be linked directly, not through a third phone. With an earlier Android version you exchange messages and voice clips only. The iPhone app has this way too, from 0.4.5, while it is open. It has not been tried between an iPhone and an Android phone.
- The same works between two phones on one phone's hotspot, or linked by Wi-Fi Direct or Wi-Fi Aware. It does not work over Bluetooth, NFC or radio.
- When it works, you see "Available now over this Wi-Fi: chat, calls, pictures and files" when you tap the person on the radar. The text under the switch still mentions only text and voice clips.
- On a new installation, from 0.6.0, this is on from the start. If you update from an earlier version, a card on the radar asks you once: **Turn on** or **No, keep it off**.
- **Your name shows to everyone on the same Wi-Fi, even in a café.** Turn it off under **Your phone’s technologies**, or use hidden mode.

The states are **Off**, **Starting**, **On**, **Needs permission** (tap it to give it), **Wi-Fi is off** or **Bluetooth is off** (turn it on in the phone), and **Could not start** (try again).

### Other ways that start with a step from you

Open them with the button **Other ways to connect** at the bottom of the page **Your phone’s technologies**.

<img src="images/app-hand.png" alt="Carry messages by hand" width="230"> <img src="images/app-lora.png" alt="LoRa" width="230"> <img src="images/app-walkie.png" alt="Walkie-talkies" width="230">

**Hotspot from your phone.** Tap **Open the hotspot** and a code appears. On the other phone open the same page, tap **Join another phone’s hotspot**, and point the camera at the code. On some phones the neighbourhood Wi-Fi disconnects while the hotspot is open. It also uses more battery, so close it when you finish.

**Touch two phones.** Open the page on both phones and put their backs together. If nothing starts, move one of them slowly. What does not finish continues next time.

**Carry messages by hand.** For taking messages to a place no network reaches:

- **With codes on the screen:** tap **Show codes** and choose the person. The other phone taps **Scan codes** and films your screen until it is done. If it misses codes, turn on **Slower**. This suits a few messages for one person.
- **With a file:** tap **Save a file**, and move the file `messages.lockdown` on a USB stick or memory card. The other person opens it with **Open a file**. The file carries all the messages on your phone that are still on their way, including those it relays for others.
- Private messages are encrypted in the file and the codes. Whoever gets them can read the neighborhood room's messages.

**By sound.** Two phones in one room, text only. Turn up the media volume and choose the same type on both phones: **Audible**, which is strongest in noise, or **Nearly silent**, with high tones that most people do not hear. Then tap **Turn on** and keep the app open on the screen. Your speech is not recorded.

**LoRa.** Each side needs a Meshtastic device. The other side can be a phone or a neighbourhood server.

1. Choose your region in the device once, with the Meshtastic app. The device does not send before that.
2. Pick the device from the list if it uses Bluetooth, plug it in by USB and allow it, or type its address if it is on the Wi-Fi.
3. Write in your chats as usual. If there is no faster route, the message goes out over the device, and the top of the chat says "Text only, over LoRa".

A private message takes about 15 seconds or more (calculated, not measured). There are no voice clips, files or calls.

**Walkie-talkies.** For analog (FM) radios only, not digital ones, and text only. Enter your call sign, then choose an **Audio cable** between the phone and the radio, with voice-activated sending (VOX) turned on in it, or a radio **Modem** over Bluetooth or on the network. With the cable, the app has to stay on the screen.

### How relaying works

If a friend is out of reach of both the Wi-Fi and your phone's Bluetooth, a third phone carries the message and hands it over when it comes near your friend or a server. A message passes through 7 phones at most and stays valid for 7 days. No arrival time is guaranteed, because it depends on people moving around. The more people run the app, the better the chance.

### The early iPhone app

This is a test version, 0.6.0, in English, Arabic and French. It needs iOS 26 and an iPhone 11 or later.

- **It has:** joining a server, the neighborhood room, private chats, seeing how far your message got, files up to 25 MB, voice messages, calls, push to talk, the radar, relaying, message requests, blocking, hidden mode, a call log, the notice about a record of calls, help and rescue requests, a button that stops all sending and receiving, a switch each for the server and Bluetooth, an app lock with a number, Face ID or Touch ID, calls, pictures and files without a server between phones on the same Wi-Fi, and **My devices** with linking, the recovery code and joining two accounts, and problem reports. The lock works much like the one above, a request for rescue included, and there is no way in if you forget the number and the face or fingerprint does not work. A linked iPhone does not get old messages. What it keeps on the phone is encrypted.
- **The radar** shows Bluetooth and the computers on your own network only, because an iPhone does not let apps list nearby Wi-Fi networks.
- The system pauses the app after you leave it, so messages wait on the server until you open it.
- **Installing** happens outside Apple's App Store and needs a signature from an Apple account. A signature from a free account ends after 7 days, and renewing it needs internet, so do not rely on it alone in a long outage.

It worked in the iPhone simulator with the real server. Linking has been tried in tests only, not with a real computer. There is no result from a real iPhone yet, and Bluetooth, Face ID and Touch ID have not been tried on one. It is not on the Releases page.

## 8. Calls

<img src="images/app-call-in.png" alt="An incoming call" width="230"> <img src="images/app-call-voice.png" alt="A call that changed to voice" width="230"> <img src="images/app-call-chat.png" alt="The connection is too weak for voice" width="230">

Calls are between two people who both have Android app 0.2.0 or later or the iPhone app, or Lockdown Chat for Windows, and are both connected to a server in the neighbourhood. From Android 0.7.0 two Android phones on the same Wi-Fi can also call each other without a server (section 7, "Phones on the same router"). If there is a server too, the call can move to it when the direct link breaks. Calls do not work from the browser, over Bluetooth, NFC or radio, or in the neighborhood room. An iPhone rings only while the app is open or just after you leave it.

1. Open the private chat. Tap the phone button for voice or the camera button for video.
2. The other phone rings for 45 seconds. They choose **Accept**, **Voice only** or **Decline**.
3. If they do not answer, they see "Missed call" in the chat, with a **Call** button.

The call changes by itself with the quality of the path between you:

| Level | When |
|---|---|
| **Video** | The path is fast and steady |
| **Voice + chat** | The path is good enough for voice. Video returns if it improves |
| **Chat** | The path is too weak for voice. Keep typing on the same screen. Voice returns if it improves |

You can choose a lower level yourself, for example to save battery. Under the levels you see the path of the call from house to house, with the time of each link in milliseconds (ms). A smaller number is better. At the bottom are mute, the speaker and, in a video call, switching the camera.

<img src="images/app-no-call.png" alt="Why a call cannot start" width="230">

**If a call cannot start,** the phone and camera buttons are grey. Tap one and the app says why: your phone is not connected to a server and the other person is not on the same Wi-Fi, the other person is not on the neighbourhood network, you turned off the way through a server, or you stopped everything. If the two of you are close to each other, it offers **Push to talk**, which works without a server.

From Android 0.4.0, a call does not end when a phone changes to another Wi-Fi, or to another server of the neighbourhood. On the emulator the connection came back 7 to 17 seconds after the Wi-Fi did.

> **Voice and video calls through the server worked between two real phones with Android 0.9.0, the project's owner reports.** Calls without a server have no result from real phones yet. Starting and ending a call was tried on an Android emulator, and 30 seconds of video and voice went through the server outside the emulator. A voice call without a server worked between two emulators in 0.7.0. A video call without a server, and a call over Wi-Fi Direct, have not been tried. Sound quality, the return of sound after a break, and ringing while the app is closed, are not known yet. Agree on messages as your main way to talk, and treat calls as an extra.

## 9. Link the computers of a neighbourhood

Every server copies the messages of the others, so there is no main computer whose failure would stop the neighbourhood.

### Linking

1. On the first server, open the **Neighbours** page, then **My neighbour wants to join me**, and copy the key.
2. On every other computer, open **Neighbours**, then **I want to join my neighbour**, enter the key and press **Join network**.
3. Wait half a minute. Computers on the same network find each other.
4. If one does not appear, open **A computer does not appear?** and enter its address.
5. Check the line "3 of 3 neighbourhood computers are running now" against the number you expect.

The key alone is not enough. The computers must be able to reach each other, by router, cable or a rooftop device (section 10).

### At least two neighbours for every server

<img src="images/diagram-ring.png" alt="A chain of houses breaks when one goes off, a ring does not" width="620">

If your house is linked to one neighbour only and that computer goes off, you are cut off from the neighbourhood. The control page warns you about this. Two neighbours each is still not enough if the neighbourhood falls into two separate groups, so make sure there is more than one path between its far ends.

A computer that comes back after a power cut receives what it missed by itself, within the time that messages are kept.

### A plan for 500 houses and 50 computers

1. Start with three houses next to each other, and try it for a week.
2. Choose one person to keep the network key and a list of the servers' names and addresses.
3. Agree on who can join, open or by code, for all the servers.
4. Add houses from the nearest outward, and check the number after each one.
5. Switch off a computer in the middle on purpose, and check that messages still pass between the two ends.

## 10. Connect boosters to the computer and router

The best setup for each house that takes part is two separate devices: one on the roof that links the houses, and an outdoor access point that people's phones connect to. Both use a cable. The Wi-Fi card inside a computer is not enough for a neighbourhood.

<img src="images/diagram-boosters.png" alt="How the roof device, access point and computer connect to the router" width="680">

### Steps

1. Connect the computer to a LAN port of the router by cable.
2. Put the outdoor access point high up and connect it to a LAN port by network cable. Many take their power from the same cable through a PoE adapter.
3. Set it to Access Point mode and not Router mode, so that the phones and the computer stay on one network.
4. Give it a clear network name such as `Block-Chat`, and use 2.4 GHz, which reaches further than 5 GHz.
5. Connect the roof device to a LAN port too, and aim it at the house opposite. 5 GHz suits it, with a clear line of sight.
6. If the control page asks which network the phones are on, choose the router's, then scan the code with a phone connected to the outdoor access point.

### Router settings that matter

| Setting | Value | Why |
|---|---|---|
| AP isolation or client isolation | Off | When on, phones cannot reach the computer |
| Guest network | Do not use it | It usually isolates devices |
| DHCP | One device only hands out addresses on a network | Two of them cause address conflicts |
| Fixed address for the server computer | Reserve it in the DHCP settings | If the address changes, posters stop working, servers linked by address lose the link, and browser users reach their accounts only with a saved account text or when the old address returns |

A computer with more than one network card can be a bridge itself: cable to the roof device, Wi-Fi to the phones in the house. The server passes messages between the two sides even if the networks are separate.

### What does not help

- **A cheap home repeater** suits a corner of the house, not a neighbourhood.
- **A power amplifier** lets a phone see the network while its answer never arrives. Raise the antenna or add another access point.
- **The numbers on the box** are not for planning. Try the range with an ordinary phone in the real place.

> **Safety:** do not work on a roof alone or in rain or wind, and keep antennas away from power lines. Have a technician install and earth the mast.

## 11. Prepare for a power and internet outage

Every device on the path needs power: the computer, router, access point, roof device and PoE adapters. If one goes off, the path is cut.

### Working out the battery

Add up the devices' power in watts from their labels or a meter, then divide the battery's capacity by it:

hours ≈ battery capacity (watt-hours) × 0.85 ÷ total power (watts)

Worked example: a 500 Wh battery with devices that use 50 W lasts about eight and a half hours. The 0.85 is an estimate of conversion loss. A Raspberry Pi or a laptop usually uses less than a desktop computer and so lasts longer.

### Before an outage

- [ ] The server runs, and was tried with the internet unplugged.
- [ ] **Start with the computer and keep it awake** is on, and was tried by restarting the computer.
- [ ] The computer's address is reserved in the router.
- [ ] The poster is printed, with the address and join code on it.
- [ ] Neighbours have joined at least once, and their names appear.
- [ ] Browser users have saved their account text, and Android users have installed the app.
- [ ] You compared safety numbers with the people who matter to you.
- [ ] This guide is saved on your device, and the server program is on a USB stick.
- [ ] The devices are on a battery or UPS, tested by cutting the power.

### During an outage

1. Check the lights of the router and access point, then the control page.
2. Open **Requests** on the control page and look for people who need help.
3. Write in the public room that the server is running, and when you expect the battery to end.
4. If the router fails, use **Broadcast a network without a router**.
5. If the battery is low, stop the server with its button before it runs out. Messages are saved on the disk.
6. Prefer text to files.
7. When the power returns, check that the computer is on and the server program is open. If you turned on automatic start, someone still has to sign in to the computer.

Save the phone's battery by lowering the screen brightness. In the Android app you can turn off **Relay messages for others**, but that lowers the chance that neighbours' messages arrive.

## 12. Fix problems

### A phone does not open the page

Try these in order:

1. The phone is on the same network as the server, and not on the guest network.
2. Turn mobile data off for a moment. Some phones leave Wi-Fi that has no internet.
3. The address starts with `http://` and not `https://`, and includes the number after the colon if one is shown.
4. If the question "Which network are the phones on?" appears under the code, the chosen network is the phone's network.
5. Windows treats the network as Private, and the firewall allows the program.
6. AP isolation is off in the router.
7. Turn off any VPN on the phone and the computer.

### Other problems

| Problem | What to do |
|---|---|
| No program window on Windows | Normal. Start it again to open the control page |
| "Lost contact with the server" | Start the program again, and check that the computer did not sleep |
| "Open the program again" in Lockdown Chat | Its page opens only from the program. Double-click the program, and a new page opens |
| Lockdown Chat opened, and I want the server's control page | They are two programs. Open Lockdown Server, or type `http://localhost:7480/admin` in the browser on the server computer |
| I forgot the PIN or password of the control page | Press **I forgot it** and type the recovery code (section 4) |
| **Face or fingerprint** cannot be turned on | Turn on the PIN or password first. Set up Windows Hello or Touch ID in the system, and use Chrome or Edge. It does not work on Linux |
| "This computer is not on any network" | Connect it to the router by cable or Wi-Fi |
| "The join code is wrong" | The code changed. Scan the new one. Blocking someone also changes it |
| The page does not ring for a help request | Keep it open with the screen on, tap it once, take the phone off silent, and check **Alarm sounds** |
| "This server refused your request" | Try another server of the neighbourhood |
| "Your device clock is wrong" | Set the phone's date and time |
| App: "Your phone’s clock and the server’s clock do not match" | Check the date and time on the phone and on the server computer |
| App: "Sent something this version cannot open" | Update your app. Version 0.1.0 shows this for a file, a voice message or a Wi-Fi network |
| App: "This server is too old to join safely by address" | Scan the server's code instead of typing its address, or ask its owner to update it |
| The call buttons, the **+** button or the microphone do not appear | The only route between you now is for text only, such as LoRa. They come back when you connect to a server or the person comes near. Calls need a server, or both phones on the same Wi-Fi |
| A file says "It is on the other phone" | It comes straight from the sender's phone. Open the app on both phones on the same Wi-Fi. If it says "The other phone does not have it any more", ask them to send it again |
| "A call cannot start now" | Read the line under it. Calls need a server that both of you are connected to, or both phones on the same Wi-Fi with Android 0.7.0. Write a message, and it waits for them, or use push to talk if you are close |
| "Stopped. Nothing is sent or received" | Tap **Turn on** in the bar at the top |
| "Every way to connect is off" | Tap the sign, and turn on the way through a server and Bluetooth |
| "The connection is too weak for voice" | Keep typing. Voice comes back by itself if the path improves |
| "Stopped at … It continues by itself from there" | Sending the file was interrupted. Keep the app open and move closer to the Wi-Fi |
| "The microphone did not open" | Close the other app that is using it, and check the microphone permission |
| I do not hear someone automatically | Turn on **Play voice automatically** behind the lock at the top of their chat, turn up the media volume, and take the phone off silent. Check **Mute all voice** in Settings |
| App: I forgot the number of the lock | Try the fingerprint or face. If that does not work, the only way is to delete the app and start over, without your messages. Your account comes back with its recovery code (section 7) |
| App: "Too many wrong numbers" | Wait until the time on the page is over. Restarting the phone does not shorten it |
| App: "Careful: may be a copy" | Do not join. Compare the check number with the server's owner, or scan its code |
| App: "Messages on this phone are not encrypted yet" | The phone is full. Free some space and restart the app |
| App: "Your data cannot be opened" | The phone lost the key that protects the app's data. The messages cannot be recovered. Start again, and bring your account back with its recovery code if you wrote it down (section 7) |
| App: "Not linked" | Read the line under it. Both devices must be on the same server, and the server needs version 0.11.0 or later. Then start again |
| App: "This is not right" for the recovery code | One of the groups was mistyped or is missing. Spaces, dashes and small letters do not matter |
| I wrote to someone and "Received" does not appear | If you are new to them, they have not accepted your request yet. You are not told if they refuse |
| App: "Android did not install it" | Your present version still works. Try again, or download the app from the server's page |
| App: "The file was damaged or is not from the makers of this app, so it was deleted" | Download it again. If it happens again, tell the server's owner |
| A way in **Your phone’s technologies** is "On" but the person does not appear | Look at **Connected now** under the way. If it names nobody, turn on the same way in their phone too, come closer, and check that both of you gave the permission |
| "This browser cannot play it" or "This sound cannot be played" | Update the phone and the browser. If it is a file, save it and open it with another app |
| "The chat was opened in another page" | The account is open in a second page. Close it and reload |
| My chats are gone in the browser | Open exactly the address you used before. If the computer's address changed, giving the old one back returns your account and messages. If the browser's data was cleared, the messages cannot be recovered. The account returns only if you had kept its text (section 6) |
| "This is not a Lockdown Chat update file, or it is damaged" | Choose the `lockdown-update-` file as downloaded, without extracting it, or download it again |
| "This update was changed or is not from the makers of Lockdown Chat" | Do not use the file. Download it from the Releases page itself |
| The address ending in `.local` does not open | Use the numeric address, or scan the code |
| Neighbours' servers do not appear | Check that the key is the same, then enter the address under **A computer does not appear?** |
| "different network key" beside an address | One of the two computers has another key |
| "Windows hides nearby networks" | Press the button shown and allow location for desktop apps |
| "Wi-Fi is turned off on this computer" | Turn it on in the system settings, then search again |
| "This computer's Wi-Fi card cannot broadcast" | Use a router, or the hotspot in Windows Settings |
| LoRa: "The radio has no region set" | Choose your region once in the Meshtastic app |
| LoRa or two-way radio: "The radio does not answer" | Check that it is plugged in and that no other program uses it, such as the Meshtastic app. On Linux, check the group `dialout` (section 4) |
| Bluetooth does not work | Turn on the computer's Bluetooth in the system. The server tries again by itself, and the rest of it works |
| "File storage is full, or you reached your daily limit" | Wait, or send text. The limits are in section 14 |
| App: "This server’s certificate changed" | It may be an impostor. Ask the owner, then scan the code again |

If nothing helps, send a problem report (section 4 for the server, section 6 for Lockdown Chat on a computer, section 7 for the Android app). The technical logs of the last 5 starts are also in the data folder: `server.log`, `server.log.1` and so on, none older than 30 days. The program never sends them. They can hold network addresses and names of folders, so read them before you send them to anyone.

## 13. Privacy and safety

| Who | What they see |
|---|---|
| The receiver | Your whole private message |
| Owners of neighbourhood servers | Who wrote to whom, when, and roughly how much. Not the text of private messages |
| The owner of your server, in the security log | Who joined, who was blocked, and refused logins with their IP address. Kept for 30 days |
| The owner of your server, if the record of calls is on | Who called whom, when and for how long, voice or video, and the IP address, MAC address, model, system and app version of each connection. Kept for 30 days, and you are asked first |
| Everyone on the network | Your name, the messages and files of the public room, and your help requests with the place you wrote, and your phone's position if you added it |
| The person who asked for help | Your offer to help, with your name. Others do not see it |
| Whoever relays your message | The sender, the receiver and the time. Not the text |
| Anyone in range of LoRa, a two-way radio or sending by sound | Names, public room messages, and who sends to whom. Not the text of private messages |
| Anyone who gets a file of messages carried by hand, or films its codes | The same. Not the text of private messages |
| The owner of your server, if you send a problem report | The report, without your name |
| The author of this project | Nothing, except problem reports that a person agreed to send and the owner of their server passes on. There is no central server and no tracking |

- A server announces its name and address to people who have not joined too. It never announces a member's name or a message, and from version 0.10.1 it does not announce the name of the computer either.
- Lockdown Chat for Windows keeps your messages encrypted on the disk. The key is tied to your Windows account. Whoever has your recovery code can use your account. The servers and the people you write to can see how many computers you linked to it.
- From server 0.10.1 the browser page removes the place, time and device from pictures before sending them. Section 6 has the exceptions.
- A message cannot be taken back once it is sent.
- Finishing a help request erases its place and details from the pages that show it. The servers can keep the first copy until messages expire.
- Think before you write in the public room where you are, or that your house is empty.
- Everything the server stores is encrypted on its computer's disk, from version 0.7.0. This protects against a stolen disk on Windows. On a Mac and Linux the key is in the same folder, so turn on the system's own disk encryption too.
- The Android app encrypts what it keeps on the phone from version 0.4.0. The browser page does not.
- Lock your phone. Anyone who opens it can read your messages, unless you turned on the lock of the app (section 7).
- With **Wi-Fi without a computer** on, the Android app shows your name to everyone on the same Wi-Fi.
- **The data folder holds the server's keys. Do not send it to anyone.** Section 4 shows how to move the server to another computer.

Private messages are encrypted with HPKE using X-Wing (X25519 and ML-KEM-768) and AES-256-GCM, and the key changes every week. Every message is signed with Ed25519.

The project's privacy policy and terms of use have the details. Each person is responsible for following the rules of their own country.

## 14. Limits and advanced options

| Limit | Value |
|---|---|
| File size | 25 MB |
| Files per person | 200 MB a day |
| All files on a server | 2 GB |
| How long a server keeps messages and files | 7 days |
| People connected to one server at once | 1000 (the program's limit; a router usually handles far fewer) |
| Members of a neighbourhood | 5000 |
| Public room messages | 10 a minute per person |
| Open help requests | 3 per person, 500 on a server |
| Text of a help request | 80 bytes for the place and 240 for the details. An English letter is one byte |
| Messages waiting for someone who is offline | 5000, at most 500 of them from one sender |
| Files from newcomers | 500 MB a day, shared by everyone who joined less than a day ago from the same address |

These options are for people who start the program from the command line:

| Option | What it does |
|---|---|
| `-keep-days 7` | How many days messages are kept |
| `-data folder` | Where the data folder is |
| `-port 7480` | The port for browsers |
| `-tls-port 7443` | The port for the app and other servers |
| `-port80=false` | Do not use port 80 (the short address without a number) |
| `-discovery=false` | Do not announce this server or look for others. Also turns off the fixed address |
| `-no-browser` | Do not open the control page at the start |

If you set up the firewall by hand, allow TCP 80, 7480 and 7443, and UDP 5353 and 47655 for automatic discovery and the fixed address, inside the local network. For Lockdown Chat to write directly between computers without a server, also allow TCP 47654 and UDP 47653.

The data folder:

- Windows: `%AppData%\LockdownChatServer`
- Mac: `~/Library/Application Support/LockdownChatServer`
- Linux: `~/.config/LockdownChatServer`

Lockdown Chat for Windows keeps its data in a folder of its own: `%AppData%\LockdownChat`.

---

© 2026 Abdullah sm · Lockdown Chat is open source under the GPL-3.0 license
