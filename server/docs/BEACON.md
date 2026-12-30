# How a server makes itself known

Status: draft 1. The network part was tried between simulated networks on Linux. Bluetooth, Windows, macOS, real routers and real phones have not been tried.

A server announces its name, its addresses and its certificate. This is information, not proof of who runs it: anyone can announce any name. What cannot be copied is the identity (`id`) and the check number made from it.

## The signed signal

```
{"app":"lockdownchat","v":1,"id":hex64,"name","ips":["192.168.8.125",...],"tls":7443,"http":80,"fp":hex64,"join":"open|code|closed","host":"lockdown-xxxxxx.local","n":hex or "","sig":b64}
```

- `sig` is Ed25519 by `id` over `"LDC1-beacon\n"` and then `id, fp, tls, http, join, ips joined with commas, host, n, name`, one per line. Drop a signal whose signature is wrong.
- `name` is empty when the owner hides it. `ips` has at most 8 addresses. `host` may be empty.
- Connect only to an address in `ips`, never to the address a packet came from. Choose the one on the phone's own network first, then try the others in turn.
- Pin `fp` when connecting. A recorded signal that someone repeats leads nowhere, because they do not have the certificate's key.
- Test values: `beacon-vector.json`.

## Ways it travels

1. **mDNS**, `_lockdownchat._tcp`, as before, with these TXT records added: `ip` (commas), `join`, `host`, `sig`. The signal is rebuilt with `n` empty and `tls` from the SRV port. A server older than this has no `sig`: show it as unsigned.
2. **UDP broadcast**, port 47655, to every network of the computer, from its address there. Every 10 seconds, plus one second for each known server up to 50, so that a crowd does not fill the air. `n` is empty.
3. **Question and answer**, UDP 47655. The phone sends `"LDCQ1" || 16 random bytes || zeros`, at least 900 bytes in all. The server answers the sender with the signal, `n` being the 16 bytes in hex. An answer is never longer than the question, only private addresses are answered, and each may ask 10 times at once and then twice a second.
   - Ask everyone (255.255.255.255 and the network's own broadcast address), the router's address, and addresses heard over Bluetooth. On a network that a computer broadcasts, the router's address is the server.
   - If nobody answers three rounds, ask the 254 nearest addresses one by one, not more than once in two minutes. This finds a server where the router drops broadcasts.
   - Where a router keeps its devices apart ("client isolation", guest networks), nothing works, and typing the address does not either. The router's setting must change.
4. **A name for browsers**, `http://lockdown-xxxxxx.local` with the first six characters of the server's id (and `:7480` if port 80 is taken). Each computer answers with its address on the network that asked. A browser keeps a person's account per address, so a name that stays is better than a number that changes, and every server has its own name so that no other computer gets the same one by chance. Some older phones cannot open such names. The name is not proof of anything.
5. **Bluetooth**, only while the owner has Bluetooth on, and only on Windows and Linux. Manufacturer data of company `0xFFFF` (the project has no number of its own), one frame at a time, 2 seconds each. Nothing can connect to it.
   - `"LD" 'A' id(4) ipv4(4) tls(2) join(1: 0 open, 1 code, 2 closed)`, for at most two addresses.
   - `"LD" 'N' id(4) part(4 bits) parts(4 bits) text(up to 14)`, for at most 42 bytes of the name.
   - There is no room for a signature. Treat it as a hint: show it, ask its address over UDP, and never connect on its word alone.
6. **The Wi-Fi name**: the network a computer broadcasts is called `Lockdown <server name>` unless its owner types another. Also only a hint.

## Check number

`SHA-256("LDC1-server\n" + id + "\n" + fp)`, first four groups of 4 bytes, each a uint32 modulo 100000 in five digits. The control page shows it, and so does the phone before it joins a server that was not scanned.

The phone warns when a server it does not know has a name that looks like that of a saved or visible one, and refuses one that uses a saved identity with another certificate.

## Turning it off

The owner can stop all of this in the control page. The server then only listens: phones join by the code or a typed address. Neighbouring servers that cannot see it may need its address too. `-discovery=false` turns it off from the command line.
