"use strict";
const $ = (id) => document.getElementById(id);
const groups = (s) => s.match(/.{1,4}/g).join("-");
let state, lastJoin = "", stopped = false, updating = false, hadOwn = false;

function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined) e.textContent = text;
  return e;
}
const ERR = { wrong_pin: t("That is not right."), wait: t("Too many wrong attempts. Wait a little."), wrong_code: t("This is not the recovery code of this server. Check it letter by letter."), code_first: t("Show the recovery code first, and write it on paper."),
  pin_short: t("Use at least 6 digits, and only digits."), word_short: t("Use at least 8 characters."), pin_easy: t("This is easy to guess. Choose another."), bio_failed: t("It did not work. Try again."), cancelled: t("Nothing was changed."), bad_request: t("Something changed meanwhile. Try again."),
  bad_key: t("The key is 16 letters and digits. Check it."), bad_addr: t("Enter a valid IP address, such as 192.168.1.20"), bad_name: t("Enter a name."), too_long: t("The network name or password is too long."),
  bad_ssid: t("The network name is empty or not accepted."), bad_password: t("This password is not accepted. Use 8 to 63 English letters or digits."),
  not_connected: t("The computer did not connect. Check the password, and that the network is near."), no_wifi: t("This computer has no working Wi-Fi."), wifi_off: t("Wi-Fi is turned off on this computer. Turn it on in the system, then try again."),
  enterprise: t("This network needs special settings. Connect to it from the system settings, and it will then show here."), unsupported: t("This system does not allow that."),
  bad_radio_addr: t("Enter the radio's address and port, such as 127.0.0.1:8001"), bad_call: t("Enter your call sign: 3 to 6 English letters and digits, then -1 to -15 if you use one."), too_many: t("This computer already uses four radios."),
  not_update: t("This is not a Lockdown Chat update file, or it is damaged."), bad_signature: t("This update was changed or is not from the makers of Lockdown Chat. It was refused."),
  old_update: t("This computer already has this version or a newer one."), other_edition: t("This update is for another edition of Lockdown Chat."),
  no_program: t("This update has nothing for this kind of computer."), does_not_run: t("The new version does not run on this computer. The present one stays."), update_failed: t("The update did not work. The present version stays. Details are in the server's log file."),
  denied: t("The system refused. Do it from the system settings."), wifi_failed: t("That did not work. Details are in the server's log file."),
  location: t("Windows hides nearby networks until you allow location for desktop apps.") };

// The key of the open lock stays in this tab. A cookie would go to every program on this computer that has a web page.
let lockKey = sessionStorage.getItem("lock") || "", used = false, usedAt = Date.now(), gated = true;
const keepKey = (key) => { lockKey = key || ""; if (key) sessionStorage.setItem("lock", key); else sessionStorage.removeItem("lock"); };
for (const e of ["pointerdown", "keydown", "wheel", "input"]) addEventListener(e, () => { used = true; usedAt = Date.now(); }, { capture: true, passive: true });
async function call(path, body) {
  const h = { "X-LDC-Admin": "1" };
  if (lockKey) h["X-LDC-Key"] = lockKey;
  if (used) h["X-LDC-Used"] = "1";
  used = false;
  const r = await fetch(path, body === undefined ? { headers: h } : { method: "POST", headers: h, body });
  if (r.status === 401 && !gated) location.reload(); // takes what was shown off the page too
  return r;
}
async function post(path, body) { // asks for the PIN again when the server wants it
  for (;;) {
    const r = await call(path, JSON.stringify(body));
    if (r.status !== 400) return r;
    const code = (await r.text()).trim();
    if (code !== "sure" || !await makeSure()) return { ok: false, status: 400, text: async () => code === "sure" ? "cancelled" : code };
  }
}

async function ask(action, body) { // gives back the answer, or the error in words
  try {
    const r = await post("/admin/api/" + action, body);
    if (r.ok) return { ok: true, out: await r.json() };
    const code = (await r.text()).trim();
    return { code, text: ERR[code] || t("The request failed: {0}", code) };
  } catch { return { code: "", text: t("The server is not responding.") }; }
}
function oops(text) { if (text && $("moreBox").open) $("moreBox").close(); $("oops").textContent = text; $("oops").hidden = !text; if (text) $("oops").scrollIntoView({ block: "center" }); }
async function act(action, body = {}) {
  try {
    const r = await post("/admin/api/" + action, body);
    if (!r.ok) { const c = (await r.text()).trim(); oops(ERR[c] || t("The request failed: {0}", c)); return false; }
  } catch { oops(t("The server is not responding.")); return false; }
  oops("");
  if (action !== "stop") await refresh();
  return true;
}

function item(name, on, action, label, note) {
  const li = el("li");
  if (on !== null) li.append(el("span", "dot" + (on ? " on" : "")));
  const box = el("span", "grow", name);
  if (note) box.append(el("small", "", " " + note));
  li.append(box);
  if (action) { const b = el("button", "danger", label); b.setAttribute("aria-label", label + " " + name); b.onclick = () => { b.blur(); action(); }; li.append(b); }
  return li;
}
function fill(id, items, empty) {
  if ($(id).contains(document.activeElement)) return; // do not pull a button away while it is in use
  $(id).replaceChildren(...items);
  if (!items.length && empty) $(id).append(el("li", "soft", empty));
}
const LINK_ERR = { wrong_net_key: t("different network key"), self: t("this is the same computer") };
const ago = (when) => { const m = Math.round((Date.now() - when) / 60000); return m < 2 ? t("now") : m < 90 ? tn(m, "{0} min ago", "{0} min ago") : m < 2880 ? tn(Math.round(m / 60), "{0} h ago", "{0} h ago") : tn(Math.round(m / 1440), "{0} day ago", "{0} days ago"); };

const PRODUCT = { android: t("Android app"), server: t("Server program"), messages: t("Lockdown Chat for computers") };
function drawUpdates(s) {
  if (updating) return;
  const u = s.updates, mine = u.server, fresh = mine && mine.newer;
  const coming = u.coming.map((c) => t("{0} {1} is arriving: {2}%", PRODUCT[c.product], c.version, Math.floor(100 * c.have / c.size)));
  $("upState").textContent = [fresh ? t("Version {0} is ready to install. This computer runs {1}.", mine.version, s.version) : t("This computer runs version {0}. No newer one has arrived.", s.version), ...coming].join(" ");
  $("upNow").hidden = !fresh;
  $("upNow").disabled = false;
  if (fresh) $("upNow").textContent = t("Update to version {0}", mine.version);
  $("upNotes").hidden = !fresh || !mine.notes;
  $("upNotes").textContent = fresh ? mine.notes : "";
  $("upFailed").hidden = !u.failed;
  $("upFailed").textContent = u.failed ? t("Version {0} did not start on this computer, so the earlier version was put back.", u.failed) : "";
}

// The one thing that is most worth doing now.
let nextDo = null;
function drawNext(s) {
  const go = (page) => () => { location.hash = page; };
  const fresh = s.updates.server && s.updates.server.newer;
  const [text, note, label, run] =
    !s.addrs.length ? [t("Connect this computer to your router or repeater"), t("By cable or Wi-Fi. It does not need internet."), t("Connect"), go("network")]
    : !s.members.length ? [t("Scan the code with your phone"), t("Write a name on the phone, and it joins."), "", null]
    : fresh ? [t("Version {0} is ready", fresh && s.updates.server.version), t("Messages stay saved."), t("See the update"), go("options")]
    : !s.always ? [t("Keep the server running"), t("It starts with the computer and does not let it sleep."), t("Turn it on"), () => act("always", { on: true })]
    : s.guard !== "plain" && !s.codeSeen ? [t("Write down the recovery code"), t("Without it, the data is lost if Windows is installed again."), t("Show it"), go("security")]
    : !s.links.length ? [t("Link a neighbour's computer"), t("Each linked home carries messages further."), t("Link"), go("neighbours")]
    : ["", "", "", null];
  $("next").hidden = !text;
  $("nextText").textContent = text; $("nextNote").textContent = note;
  $("nextGo").hidden = !run; $("nextGo").textContent = label;
  nextDo = run;
}
function way(id, on, now) {
  $(id).classList.toggle("up", on);
  $(id).querySelector(".dot").classList.toggle("on", on);
  $(id).querySelector(".now").textContent = now;
}
function show() {
  const at = ["home", "requests", "people", "network", "neighbours", "security", "options"].find((p) => "#" + p === location.hash) || "home";
  document.querySelectorAll(".page").forEach((p) => { p.hidden = p.id !== "page-" + at; });
  document.querySelectorAll(".menu a").forEach((a) => { if (a.hash === "#" + at) a.setAttribute("aria-current", "page"); else a.removeAttribute("aria-current"); });
  const menu = document.querySelector(".menu"), b = menu.getBoundingClientRect(), a = menu.querySelector("[aria-current]").getBoundingClientRect();
  menu.scrollLeft += Math.max(0, a.right - b.right) + Math.min(0, a.left - b.left); // on a narrow phone the menu scrolls
  drawLogs();
  if (state && !gated) drawReports(state);
}

function draw() {
  const s = state, on = s.members.filter((m) => m.online).length, n = s.links.length;
  $("name").textContent = s.name;
  $("tPeople").textContent = on; $("tAll").textContent = s.members.length; $("tServers").textContent = n; $("tWait").textContent = s.waiting;
  $("upDot").hidden = !(s.updates.server && s.updates.server.newer);
  $("status").textContent = [t("Running"), tn(on, "{0} connected now", "{0} connected now"), tn(s.waiting, "{0} message waiting", "{0} messages waiting")].join(" · ");

  drawNext(s);
  $("messagesBox").hidden = !s.messages;
  $("always").checked = s.always;
  $("alwaysNote").textContent = s.system === "windows" ? t("After a power cut, it starts when someone signs in to Windows.") : t("After a power cut, it starts when someone signs in to this computer.");
  $("moved").hidden = !s.oldIP;
  $("movedText").textContent = t("This computer's address changed from {0} to {1}. People who use the browser page cannot open their accounts at the new address, unless they saved their account text. Give this computer its old address back in the router's settings (DHCP reservation), and their accounts return.", ltr(s.oldIP), ltr(s.inviteIP));
  $("copy").hidden = !s.copyAt;
  $("copy").textContent = t("Another computer ({0}) runs with a copy of this server's data. The two cannot link, and messages can get lost. Stop the program there, delete its data folder, and start it again.", ltr(s.copyAt));
  $("clock").hidden = !s.clockOdd;
  $("clock").textContent = t("Some phones say it is a later day than this computer does, and their messages may be refused. This computer says {0}. If that is wrong, set its clock.", new Date(s.now).toLocaleString(LANG));

  const sel = $("addr"), ips = s.addrs.map((a) => a.ip).join();
  if (sel.dataset.ips !== ips) {
    const old = sel.value;
    sel.replaceChildren(...s.addrs.map((a) => { const o = el("option", "", `${NETWORK[a.kind] || a.iface} · ${a.ip}`); o.value = a.ip; return o; }));
    if (s.addrs.some((a) => a.ip === old)) sel.value = old;
    // A network that this computer starts to broadcast is the one the owner wants to invite to.
    const own = s.hotspot.state === "on" && s.addrs.find((a) => a.kind === "hotspot"); // not one that Windows itself was sharing
    if (own && !hadOwn) sel.value = own.ip;
    hadOwn = !!own;
    $("addrBox").hidden = s.addrs.length < 2;
    sel.dataset.ips = ips;
  }
  const a = s.addrs.find((x) => x.ip === sel.value);
  $("noNet").hidden = !!a; $("joinArea").hidden = !a;
  if (a) {
    const key = [a.ip, a.url, a.wifi, s.join, s.joinCode, s.wifiName, s.wifiPass, s.hotspot.pass].join("|");
    if (key !== lastJoin) { // reload the images only when their content changes
      lastJoin = key;
      const v = Date.now();
      picture("qr", `/admin/api/qr?ip=${a.ip}&v=${v}`);
      if (a.wifi) picture("wifiQr", `/admin/api/qr?wifi=1&ip=${a.ip}&v=${v}`);
    }
    $("wifiFig").hidden = !a.wifi;
    $("qrCap").textContent = a.wifi ? t("2. Then scan to open the chat") : t("Scan it with the phone's camera, on the same network");
    document.querySelectorAll(".url").forEach((e) => { e.textContent = a.url; });
    $("myPeer").textContent = a.peer;
    $("steadyBox").hidden = !s.signal.url; $("steady").textContent = s.signal.url;
  }
  $("viaNote").hidden = s.join === "open";
  $("codeLine").hidden = s.join !== "code"; $("rotate").hidden = s.join !== "code";
  $("code").textContent = groups(s.joinCode);
  document.querySelector(`input[name=mode][value=${s.join}]`).checked = true;

  $("netState").textContent = n === 0 ? t("This server works on its own. Link it to a neighbour's computer to reach more homes.") : tn(n, "One server is linked directly to this one.", "Linked directly to {0} servers.");
  if (s.known > 1) $("netState").textContent += " " + t("{0} of {1} neighbourhood computers are running now.", s.running, s.known);
  $("netWarn").hidden = n !== 1 && (s.mdns || n > 1);
  $("netWarn").textContent = !s.mdns ? t("This computer cannot find the others by itself. Type the address of one of them below.") : t("If that one server goes off, you are cut off from the neighbourhood. Link a second one.");
  fill("links", s.links.map((l) => item(l.name || l.id.slice(0, 8), true)));
  $("netKey").textContent = groups(s.netKey);
  fill("manual", s.manual.map((m) => item(m.addr, m.ok, () => act("peer.del", { addr: m.addr }), t("Remove"), m.ok ? t("linked") : m.error ? LINK_ERR[m.error] || t("not responding, retrying") : t("Connecting…"))));

  drawLinks(s);
  drawNeeds(s);
  drawReports(s);

  const q = $("find").value.trim().toLowerCase();
  $("find").hidden = s.members.length < 8 && !q;
  const list = s.members.filter((m) => !q || m.name.toLowerCase().includes(q)).sort((x, y) => y.online - x.online || y.seen - x.seen);
  $("count").textContent = t("({0} in the neighbourhood)", s.members.length);
  fill("members", list.slice(0, 100).map((m) => item(m.name, m.online, () => {
    if (confirm(blockText(m.id, m.name))) act("block", { id: m.id });
  }, t("Block"), [m.hidden ? t("hidden from others") : "", m.online ? "" : ago(m.seen)].filter(Boolean).join(" · "))), t(q ? "No one with this name." : "No one has joined yet."));
  if (list.length > 100) $("members").append(el("li", "soft", t("Showing 100 people. Use search for the rest.")));
  const top = [...s.members].sort((x, y) => y.online - x.online || y.seen - x.seen).slice(0, 6);
  $("hPeople").replaceChildren(...top.map((m) => { const li = item(m.name, m.online, null, ""); li.append(el("small", "", m.online ? t("connected") : ago(m.seen))); return li; }), ...(top.length ? [] : [el("li", "soft", t("No one has joined yet."))]));
  $("blockedBox").hidden = !s.blocked.length;
  fill("blocked", s.blocked.map((m) => item(m.name || m.id.slice(0, 8), null, () => act("unblock", { id: m.id }), t("Unblock"))));

  for (const [id, v] of [["sname", s.name], ["wname", s.wifiName], ["wpass", s.wifiPass]]) if (!$(id).dataset.edited) $(id).value = v;
  if (!$("hide").dataset.edited) $("hide").checked = s.hideName;
  $("signal").checked = s.signal.on; $("signal").disabled = !s.signal.possible;
  $("signalNow").textContent = !s.signal.possible ? t("Broadcasting was turned off when the program was started.") : !s.signal.on ? t("Off. Phones join by the code or by typing the address, and linked computers may need this one's address too.")
    : t("Broadcasting now: {0}", [s.hideName ? "Lockdown Chat" : s.name, ...s.addrs.slice(0, 2).map((x) => x.ip)].join(" · ")) + (btOn(s) ? " " + t("Also over Bluetooth, if this computer's Bluetooth can advertise.") : "");
  $("record").checked = s.record;
  $("evNote").textContent = tn(s.recordDays, "Always on. Entries are erased after {0} day, and stay on this computer.", "Always on. Entries are erased after {0} days, and stay on this computer.");
  $("guardNote").textContent = s.guard === "plain" ? t("The key is a file in the same folder, which only this user account can open. It protects against a copied database file, but not against someone who takes the whole disk or folder. Turn on the system's own disk encryption for that.")
    : t("The key is tied to this Windows account. Someone who takes the disk or copies the folder cannot open the data. After Windows is installed again, or on another computer, you need the recovery code.");
  drawLogs();
  drawLock(s);
  $("check").textContent = s.signal.check;
  drawUpdates(s);
  $("apk").textContent = s.updates.android ? t("Phones can get the Android app {0} from this server without internet.", s.updates.android.version) : s.apk ? t("The Android app can be downloaded from this server without internet.") : t("To share the Android app without internet, name its file app.apk and put it next to this program, or here: {0}", ltr(s.apkPath));
  $("info").textContent = t("Version {0} · messages kept {1} days · files {2} MB", s.version, s.keepDays, (s.blobBytes / 1048576).toFixed(1));
}

let needDone = false;
function drawNeeds(s) {
  $("needDot").hidden = !s.requests.some((q) => NEED.urgent(q.c) && !q.hidden && !q.stale);
  $("needNote").textContent = needDone ? t("Applied only to phones connected to your server. The rest of the neighbourhood still sees the request. Blocked people are listed under Members.")
    : t("Hiding and blocking concern your server only and are written to the security log.");
  fill("needs", s.requests.map((q) => {
    const li = el("li"), box = el("div", "grow"), name = isolate(q.name || q.from.slice(0, 6));
    const late = q.s === "helped" && Date.now() > q.at + (q.e || 30) * 60000;
    box.append(el("b", "", NEED.title(q.c, q.n)), el("p", "", [q.details, q.place].filter(Boolean).map(isolate).join(t(". ")) || t("No details")),
      el("small", "", name + " · " + ago(q.at) + (q.newcomer ? " · " + t("New on the network") : "")));
    const st = el("b", "state" + (q.hidden ? "" : q.s === "helped" && !late ? " ok" : NEED.urgent(q.c) ? " bad" : ""), q.hidden ? t("Hidden on your server") : q.stale ? t("No news from them")
      : late ? t("Nobody confirmed that help arrived") : q.s === "helped" ? t("Somebody said they are coming") : q.c === "general" ? t("No answer yet") : t("Nobody confirmed yet"));
    const hide = el("button", "", q.hidden ? t("Show") : t("Hide")), block = el("button", "danger", t("Block person"));
    hide.onclick = async () => { hide.blur(); if (await act("request.hide", { id: q.id, on: !q.hidden })) { needDone = true; draw(); } };
    block.onclick = async () => { block.blur(); if (confirm(blockText(q.from, name)) && await act("block", { id: q.from })) { needDone = true; draw(); } };
    for (const b of [hide, block]) b.setAttribute("aria-label", b.textContent + " " + name);
    li.append(NEED.icon(q.c), box, st, hide, block);
    return li;
  }), t("No one is asking for help now."));
  if (s.requestsOpen > s.requests.length) $("needs").append(el("li", "soft", t("Showing the {0} most urgent of {1}.", s.requests.length, s.requestsOpen)));
}

const NETWORK = { wired: t("The router this computer reaches by cable"), wifi: t("The Wi-Fi this computer is connected to"), hotspot: t("The Wi-Fi this computer broadcasts") };
const RADIO = {
  connecting: t("Connecting to the radio…"), no_radio: t("The radio does not answer. Check that it is plugged in and that no other program uses it."),
  no_region: t("The radio has no region set. Choose your region once in the Meshtastic app."),
};
const heardAgo = (sec) => sec < 0 ? t("nothing heard yet") : t("last heard {0}", ago(Date.now() - sec * 1000));
const BT = {
  starting: t("Bluetooth is starting…"), no_radio: t("This computer's Bluetooth is off or missing. Turn it on, and it will be tried again automatically."),
  failed: t("Bluetooth stopped because of an error. It will be tried again automatically. The rest of the server works."),
  off: t("When on, this computer exchanges messages with nearby phones that have the app, even if they are not on Wi-Fi."),
  unsupported: t("This version does not use Bluetooth on a Mac."),
};
let rmode = "lora", nets = [], picked = null, wifiBusy = false;

const btOn = (s) => s.bluetooth.on && s.bluetooth.state === "working";

function drawLinks(s) {
  const ips = (kind) => s.cards.filter((c) => c.kind === kind).flatMap((c) => c.ips);
  const has = (kind) => s.cards.some((c) => c.kind === kind);
  const net = (kind) => ips(kind).length ? t("Working") + " · " + ltr(ips(kind).join("  ")) : has(kind) ? t("Not connected") : t("Needs a device");
  const cast = s.hotspot.state === "on", bt = s.bluetooth, btUp = btOn(s);
  way("wCable", ips("wired").length > 0, net("wired"));
  way("wWifi", ips("wifi").length > 0, net("wifi"));
  way("wAp", cast, cast ? t("Working") + " · " + s.hotspot.ssid : s.can.host ? t("Off") : t("This system does not allow that."));
  way("wBt", btUp, btUp ? t("Working") : bt.state === "unsupported" ? t("This version does not use Bluetooth on a Mac.") : !bt.on ? t("Off") : bt.state === "no_radio" ? t("Needs a device") : t("Starting…"));
  for (const [mode, id] of [["lora", "wLora"], ["kiss", "wKiss"]]) {
    const mine = s.radios.filter((r) => r.mode === mode), up = mine.filter((r) => r.state === "working");
    way(id, up.length > 0, up.length ? t("Working") + " · " + t("short messages only") : mine.length ? RADIO[mine[0].state] : t("Needs a device"));
    fill(mode, mine.map((r) => item(ltr(r.addr), r.state === "working", () => { if (confirm(t("Stop using this radio?"))) act("radio.del", { addr: r.addr }); }, t("Remove"), r.state === "working" ? heardAgo(r.last) : RADIO[r.state])));
  }
  $("hWays").replaceChildren(...[...document.querySelectorAll("#page-network .way")].map((w) => {
    const li = item(w.querySelector("b").textContent, w.classList.contains("up"), null, "");
    li.append(el("small", "", w.querySelector(".now").textContent.split(" · ")[0]));
    return li;
  }));
  $("wifiBox").hidden = !s.can.join || !has("wifi"); $("wifiNone").hidden = !$("wifiBox").hidden;
  $("scan").hidden = !s.can.scan;

  const h = s.hotspot, on = h.state === "on" || h.state === "starting";
  $("apForm").hidden = on || !s.can.host; $("apStop").hidden = !on;
  $("openHotspot").hidden = !(s.system === "windows" && h.state === "failed");
  $("apState").textContent = !s.can.host ? "" : h.state === "on" ? t("Broadcasting {0} now. Its code is on the first page.", h.ssid) : h.state === "starting" ? t("Starting…")
    : h.err === "unsupported" ? t("This computer's Wi-Fi card cannot broadcast, or it is off.") : h.err ? t("Broadcasting stopped or did not start. Try again.") : t("Works without a router or internet. It reaches only as far as this computer's own card, which is less than a repeater.");
  if (!$("apName").dataset.edited) $("apName").value = h.ssid || s.signal.wifi;

  const b = s.bluetooth;
  $("btSwitch").hidden = b.state === "unsupported";
  $("btSwitch").setAttribute("aria-checked", b.on);
  $("btState").textContent = b.on && b.state === "working" ? t("On. Nearby phones with the app: {0}. Linked: {1}.", b.near, b.links.length) : BT[b.on || b.state === "unsupported" ? b.state : "off"] || "";
  fill("btLinks", b.links.map((l) => item(l.name, true)));
}

function wifiSay(text, busy = false, code = "") {
  wifiBusy = busy;
  $("wifiMsg").textContent = text; $("wifiMsg").hidden = !text;
  $("openLocation").hidden = code !== "location";
  document.querySelectorAll("#wifiBox button").forEach((b) => { b.disabled = busy; });
}
const SEC = { open: t("Open"), owe: t("Open, encrypted"), psk: t("Password needed"), sae: t("Password needed"), other: t("Special settings") };
function drawNets() {
  $("nets").replaceChildren(...nets.map((n) => {
    const li = item(n.ssid, n.on, null, "", `${t("Signal {0}%", n.signal)} · ${n.on ? t("connected") : SEC[n.sec] || ""}`);
    if (!n.on) { const b = el("button", "", t("Connect")); b.setAttribute("aria-label", t("Connect") + " " + n.ssid); b.onclick = () => pick(n); li.append(b); }
    return li;
  }));
}
function pick(n) {
  if (n && (n.known || n.sec === "open" || n.sec === "owe")) { join({ dev: n.dev, ssid: n.ssid, sec: n.sec, known: n.known, pass: "" }); return; }
  if (n && n.sec === "other") { wifiSay(ERR.enterprise); return; }
  picked = n;
  $("jname").value = n ? n.ssid : ""; $("jname").readOnly = !!n; $("jpass").value = "";
  $("joinForm").hidden = false; $("typeNet").hidden = true;
  (n ? $("jpass") : $("jname")).focus();
}
function closeJoin() { $("joinForm").hidden = true; $("typeNet").hidden = false; picked = null; }
async function join(j) {
  if (wifiBusy || !confirm(t("Connect this computer to {0}? If it is on another Wi-Fi network it will leave it, and so will the phones that rely on it.", j.ssid))) return;
  wifiSay(t("Connecting to {0}…", j.ssid), true);
  const r = await ask("wifi.join", { join: j });
  if (r.ok) { closeJoin(); nets.forEach((n) => { n.on = n.ssid === j.ssid; }); drawNets(); wifiSay(t("The computer is connected to {0}.", j.ssid)); }
  else if (j.known && r.code === "not_connected") { wifiSay(r.text); pick({ dev: j.dev, ssid: j.ssid, sec: "psk", was: true }); }
  else wifiSay(r.text, false, r.code);
  refresh();
}
async function scan() {
  if (wifiBusy) return;
  closeJoin();
  wifiSay(t("Looking for networks… The system may ask for permission."), true);
  const r = await ask("wifi.scan", {});
  nets = r.ok ? r.out.nets : [];
  drawNets();
  wifiSay(r.ok ? (nets.length ? "" : t("No nearby network was found.")) : r.text, false, r.code);
}

async function picture(id, url) {
  const r = await call(url).catch(() => null);
  if (!r || !r.ok) return;
  const was = $(id).src;
  $(id).src = URL.createObjectURL(await r.blob());
  if (was.startsWith("blob:")) URL.revokeObjectURL(was);
}

async function refresh() {
  try {
    if (gated) {
      const v = await (await call("/admin/lock")).json();
      if (!v.open) { $("lost").hidden = true; return showGate(v); }
    }
    const r = await call("/admin/api/state");
    if (!r.ok) throw new Error(r.status);
    if (gated) openGate();
    const was = state && state.version;
    state = await r.json();
    if (was && was !== state.version) { location.reload(); return; } // this page belongs to the earlier version
    $("lost").hidden = true;
    draw();
  } catch { if (!stopped && !updating) { $("lost").hidden = false; if ($("gate").hidden) document.querySelector(".desk").hidden = false; } }
}

function blockText(id, name) {
  const n = state.members.find((m) => m.id === id)?.devices || 1;
  return t("Block {0} on this server? They can still use other servers.", name) + (n > 1 ? "\n\n" + tn(n, "This blocks all {0} devices of this person. If one of them was lost, its owner should first remove it in the app.", "This blocks all {0} devices of this person. If one of them was lost, its owner should first remove it in the app.") : "");
}

// ---- security page ----
const REASON = { lock_on: t("You turned on the lock of the control page"), lock_off: t("You turned off the lock of the control page"), lock_pin: t("The PIN or password of the control page was changed"),
  lock_bio_on: t("Face or fingerprint was added to the lock"), lock_bio_off: t("Face or fingerprint was removed from the lock"), lock_wrong: t("Wrong PIN or password on the control page"), lock_rescued: t("The lock was turned off with the recovery code"),
  bad_code: t("Wrong join code"), join_closed: t("Tried to join while joining is closed"), rate_limited: t("Too many attempts"), bad_signature: t("Refused: the identity could not be proven"),
  blocked_try: t("Blocked person tried to connect: {0}"), peer_refused: t("A computer with another network key was refused"), joined: t("Joined: {0}"), more_joined: t("More people joined from one address"),
  devs_changed: t("The devices of {0} changed"), merge_waits: t("{0} is joining this account to another one. It counts after 3 days"), merge_stopped: t("Joining the account of {0} was stopped"), merged: t("Two accounts became one: {0}"), blocked: t("You blocked {0}"), unblocked: t("You unblocked {0}"), join_rule: t("Joining changed to: {0}"), code_changed: t("The join code was changed"), netkey_changed: t("The neighbourhood key was changed"),
  request_hidden: t("You hid a request of {0}"), request_shown: t("You showed a request of {0} again"),
  linked: t("Linked with the computer {0}"), version: t("Version {0} runs for the first time"), started: t("The server started"), cleared: t("You erased this list: {0}"), code_shown: t("The recovery code was shown"),
  record_on: t("The record of calls and devices was turned on"), record_off: t("The record of calls and devices was turned off") };
const NOTE = { open: t("anyone"), code: t("with the code"), closed: t("no one new"), events: t("security log"), calls: t("calls"), devices: t("devices") };
const stamp = (at) => new Date(at).toLocaleString(LANG, { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
const isolate = (s) => "\u2068" + s + "\u2069"; // a name cannot turn the words around it
function logLine(l, text, note) {
  const li = el("li"), box = el("span", "grow", text + (l.n > 1 ? " · " + tn(l.n, "{0} time", "{0} times") : ""));
  if (note) box.append(el("small", "", " " + note));
  const time = el("time", "", stamp(l.last));
  time.dateTime = new Date(l.last).toISOString();
  li.append(box, time);
  return li;
}
const span = (sec) => Math.floor(sec / 60) + ":" + String(sec % 60).padStart(2, "0");
const who = (id, name) => id ? isolate(name || id.slice(0, 6)) : t("someone else");
const DRAW = {
  events: (l) => logLine(l, (REASON[l.kind] || l.kind).replace("{0}", () => l.kind.startsWith("request_") ? isolate(l.name || l.id.slice(0, 6)) : NOTE[l.note] || isolate(l.name || l.note || (l.id || "").slice(0, 6))), l.ip ? ltr(l.ip) : l.note === "bluetooth" ? t("Bluetooth") : ""),
  calls: (l) => logLine(l, t("{0} called {1}", who(l.id, l.name), who(l.toId, l.toName)), l.kind === "missed" ? t("no answer") : (l.video ? t("video") : t("voice")) + " · " + ltr(span(l.sec || 0))),
  devices: (l) => logLine(l, isolate(l.name || l.id.slice(0, 6)), [l.model, l.os, l.app && t("app {0}", l.app)].filter(Boolean).map(isolate).concat(ltr(l.ip), l.mac ? ltr(l.mac) : t("MAC not known")).join(" · ")),
};
const EMPTY = { events: t("Nothing has happened yet."), calls: t("No calls recorded."), devices: t("No devices recorded.") };
let logsAt = 0;
async function drawLogs(force) {
  if ($("page-security").hidden || !state || !force && Date.now() - logsAt < 2500) return;
  logsAt = Date.now();
  for (const list of ["events", "calls", "devices"]) {
    if (list !== "events" && !$(list === "calls" ? "callBox" : "deviceBox").open && !force) continue;
    const r = await ask("lines", { mode: list });
    if (!r.ok || $(list).dataset.was === JSON.stringify(r.out)) continue; // leave the scroll position alone
    $(list).dataset.was = JSON.stringify(r.out);
    $(list).replaceChildren(...(r.out.length ? r.out.map(DRAW[list]) : [el("li", "soft", EMPTY[list])]));
  }
}
for (const id of ["callBox", "deviceBox"]) $(id).ontoggle = () => drawLogs(true);
for (const [id, list] of [["evClear", "events"], ["callClear", "calls"], ["deviceClear", "devices"]]) $(id).onclick = async () => {
  if (confirm(t("Erase this list now? It cannot be brought back.")) && await act("lines.clear", { mode: list })) drawLogs(true);
};
$("record").onchange = async () => {
  const on = $("record").checked;
  if (on && !confirm(t("Turn on the record? Everyone who is connected is told now, and everyone else before they connect. Someone who does not agree cannot use this server. Older apps still connect, and nothing is recorded about them."))) { $("record").checked = false; return; }
  if (!await act("record", { on })) refresh();
};
$("codeShow").onclick = async () => {
  if (!$("codeText").hidden) { $("codeText").hidden = $("codeNote").hidden = $("codeCopy").hidden = true; $("codeText").textContent = ""; $("codeShow").textContent = t("Show the recovery code"); return; }
  const r = await ask("recovery", {});
  if (!r.ok) return oops(r.text);
  $("codeText").textContent = r.out.code;
  $("codeText").hidden = $("codeNote").hidden = false;
  $("codeCopy").hidden = !navigator.clipboard;
  $("codeShow").textContent = t("Hide the recovery code");
  refresh();
};
$("codeCopy").onclick = () => navigator.clipboard.writeText($("codeText").textContent).then(() => { $("codeCopy").textContent = t("Copied"); setTimeout(() => { $("codeCopy").textContent = t("Copy"); }, 2000); });

for (const id of ["sname", "wname", "wpass", "hide", "apName"]) $(id).oninput = () => { $(id).dataset.edited = "1"; };
const saved = (...ids) => ids.forEach((id) => delete $(id).dataset.edited);
$("saveName").onclick = async () => { if (await act("name", { name: $("sname").value, on: $("hide").checked })) { saved("sname", "hide"); draw(); } };
$("saveWifi").onclick = async () => { if (await act("wifi", { name: $("wname").value, pass: $("wpass").value })) { saved("wname", "wpass"); draw(); } };
document.querySelectorAll("input[name=mode]").forEach((r) => { r.onchange = () => act("join", { mode: r.value }); });
$("rotate").onclick = () => { if (confirm(t("Change the code? The old code and printed posters stop working. Current members are not affected."))) act("rotate"); };
$("setKey").onclick = async () => { if (confirm(t("Move to another neighbourhood network? The new key replaces the current one.")) && await act("netkey", { key: $("newKey").value })) $("newKey").value = ""; };
$("addPeer").onclick = async () => { if (await act("peer.add", { addr: $("peer").value })) $("peer").value = ""; };
$("addr").onchange = draw;
$("signal").onchange = () => act("announce", { on: $("signal").checked }).then((ok) => { if (!ok) refresh(); });
$("always").onchange = () => act("always", { on: $("always").checked }).then((ok) => { if (!ok) refresh(); });
$("openMessages").onclick = () => act("messages");
$("movedOk").onclick = () => act("address.ok");
$("find").oninput = draw;
$("scan").onclick = scan;
$("typeNet").onclick = () => pick(null);
$("jcancel").onclick = closeJoin;
$("joinForm").onsubmit = (e) => {
  e.preventDefault();
  const pass = $("jpass").value;
  join({ dev: picked ? picked.dev : "", ssid: $("jname").value.trim(), pass, sec: picked ? picked.sec : pass ? "psk" : "open", known: !!(picked && picked.was), hidden: !picked });
};
$("openLocation").onclick = () => act("settings", { mode: "location" });
$("openHotspot").onclick = () => act("settings", { mode: "hotspot" });
$("apForm").onsubmit = (e) => { e.preventDefault(); act("hotspot", { on: true, name: $("apName").value.trim(), pass: $("apPass").value }); };
$("apStop").onclick = () => { if (confirm(t("Stop broadcasting? Phones on this network will be disconnected."))) act("hotspot", { on: false }); };
$("btSwitch").onclick = (e) => { e.preventDefault(); if (!state.bluetooth.on) $("wBt").open = true; act("bluetooth", { on: !state.bluetooth.on }); };
async function radioPorts() {
  const r = await ask("radio.ports", {});
  const list = r.ok ? r.out : [], was = $("rport").value;
  $("rport").replaceChildren(...list.map((p) => new Option(ltr(p), p)), new Option(t("On the network, by address"), ""));
  $("rport").value = list.includes(was) ? was : list[0] || "";
  radioFields();
}
function radioFields() {
  const kiss = rmode === "kiss";
  $("raddrBox").hidden = $("rport").value !== "";
  $("raddr").placeholder = kiss ? "127.0.0.1:8001" : "192.168.1.50:4403";
  $("rcallBox").hidden = !kiss;
}
document.querySelectorAll(".addRadio").forEach((b) => { b.onclick = () => { // one form serves both kinds
  rmode = b.dataset.mode;
  document.querySelectorAll(".addRadio").forEach((x) => { x.hidden = x === b; });
  b.after($("radioBox"));
  radioPorts();
}; });
$("rport").onchange = radioFields;
$("rport").onfocus = radioPorts;
$("radioForm").onsubmit = async (e) => {
  e.preventDefault();
  if (await act("radio.add", { mode: rmode, addr: $("rport").value || $("raddr").value, name: $("rcall").value })) { $("radioPark").append($("radioBox")); document.querySelectorAll(".addRadio").forEach((x) => { x.hidden = false; }); $("raddr").value = ""; }
};
$("upPick").onclick = () => $("upFile").click();
$("upFile").onchange = async () => {
  const file = $("upFile").files[0];
  if (!file) return;
  $("upFile").value = "";
  $("upPick").disabled = true;
  try {
    const r = await call("/admin/update", file);
    const code = r.ok ? "" : (await r.text()).trim();
    oops(r.ok ? "" : ERR[code] || t("The request failed: {0}", code));
  } catch { oops(t("The server is not responding.")); }
  $("upPick").disabled = false;
  refresh();
};
$("upNow").onclick = async () => {
  if (!confirm(t("Update now? The server restarts, and phones reconnect by themselves in about a minute. Messages stay saved."))) return;
  $("upNow").disabled = true;
  updating = true;
  const r = await ask("update", {});
  oops(r.ok ? "" : r.text);
  if (r.ok) {
    $("upState").textContent = t("Updating. This page opens again by itself.");
    setTimeout(() => { updating = false; }, 180000);
  } else updating = false;
  $("upNow").disabled = updating;
};
$("more").onclick = () => $("moreBox").showModal();
$("moreClose").onclick = () => $("moreBox").close();
$("print").onclick = () => { $("moreBox").close(); print(); };
$("stop").onclick = async () => {
  if (confirm(t("Stop the server? People who rely on it lose the chat. Messages stay saved.")) && await act("stop")) {
    stopped = true;
    document.querySelector(".desk").hidden = true; $("stop").hidden = true;
    $("status").textContent = t("The server has stopped. To start it again, open the program.");
  }
};
// ---- the lock of this page ----
let waitTimer = 0;
const say = (id, text) => { $(id).textContent = text; $(id).hidden = !text; };
async function lock(action, body = {}) {
  try {
    const r = await post("/admin/lock/" + action, body);
    if (!r.ok) { const code = (await r.text()).trim(); return { code, text: ERR[code] || t("The request failed: {0}", code) }; }
    const out = await r.json();
    if (out.key) keepKey(out.key);
    return { ok: true, out };
  } catch { return { code: "", text: t("The server is not responding.") }; }
}
const typeIt = (word) => word ? t("Type your password") : t("Type your PIN");
function showGate(v) {
  const first = $("gate").hidden;
  $("gate").hidden = false; document.querySelector(".desk").hidden = true; $("stop").hidden = true;
  $("name").textContent = v.name;
  $("gLabel").textContent = typeIt(v.word);
  $("gPin").inputMode = v.word ? "text" : "numeric";
  $("gBio").hidden = !v.bio;
  if (first) {
    if (v.bio && location.hostname !== "localhost") { location.hostname = "localhost"; return; } // the browser checks a face or finger only there
    $("gPin").focus({ preventScroll: true });
  }
  if (v.wait && !waitTimer) countDown(v.wait);
}
function openGate() {
  gated = false; usedAt = Date.now(); noWait();
  $("gate").hidden = true; document.querySelector(".desk").hidden = false; $("stop").hidden = false;
}
function noWait() { clearInterval(waitTimer); waitTimer = 0; $("gForm").querySelector("button").disabled = false; }
function countDown(sec) {
  const end = Date.now() + sec * 1000;
  const tick = () => {
    const left = Math.ceil((end - Date.now()) / 1000);
    if (left > 0) say("gErr", t("Too many wrong attempts. Try again in {0}.", ltr(span(left)))); else { noWait(); say("gErr", ""); }
  };
  noWait(); $("gForm").querySelector("button").disabled = true;
  waitTimer = setInterval(tick, 500); tick();
}
$("gForm").onsubmit = async (e) => {
  e.preventDefault();
  if (waitTimer) return;
  const r = await lock("open", { pin: $("gPin").value });
  $("gPin").value = "";
  say("gErr", r.ok ? "" : r.text);
  refresh();
};
$("gBio").onclick = async () => { const text = await passkey(false); if (text) { noWait(); say("gErr", text); } refresh(); };
$("gForgot").onclick = () => { $("gRec").hidden = !$("gRec").hidden; if (!$("gRec").hidden) $("gRc").focus(); };
$("gRec").onsubmit = async (e) => {
  e.preventDefault();
  const r = await lock("rescue", { code: $("gRc").value });
  if (r.ok) $("gRc").value = ""; else { noWait(); say("gErr", r.text); }
  refresh();
};
let sureAsk = null;
function makeSure() {
  $("sureH").textContent = typeIt(state.lock.word); $("surePin").value = ""; say("sureErr", "");
  $("surePin").inputMode = state.lock.word ? "text" : "numeric";
  $("sureBox").showModal();
  return new Promise((done) => { sureAsk = done; });
}
$("sureForm").onsubmit = async (e) => {
  e.preventDefault();
  const r = await lock("open", { pin: $("surePin").value });
  $("surePin").value = "";
  if (!r.ok) return say("sureErr", r.text);
  const done = sureAsk; sureAsk = null;
  $("sureBox").close();
  if (done) done(true);
};
$("sureNo").onclick = () => $("sureBox").close();
$("sureBox").onclose = () => { if (sureAsk) sureAsk(false); sureAsk = null; };

const from64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), to64 = (b) => btoa(String.fromCharCode(...new Uint8Array(b)));
async function passkey(fresh) { // gives back what went wrong, or nothing
  if (!window.PublicKeyCredential || fresh && !await PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable()) return t("This browser finds no face or fingerprint check that is ready on this computer. Set it up in the system first, or try Chrome or Edge.");
  const q = await lock("ask", { new: fresh });
  if (!q.ok) return q.text;
  const challenge = from64(q.out.challenge), ids = q.out.ids.map((id) => ({ type: "public-key", id: from64(id), transports: ["internal"] }));
  let bio;
  try {
    if (fresh) {
      const c = await navigator.credentials.create({ publicKey: { challenge, rp: { id: "localhost", name: "Lockdown Chat" }, user: { id: crypto.getRandomValues(new Uint8Array(16)), name: state.name, displayName: state.name },
        pubKeyCredParams: [{ type: "public-key", alg: -7 }, { type: "public-key", alg: -257 }], attestation: "none", excludeCredentials: ids, timeout: 120000,
        authenticatorSelection: { authenticatorAttachment: "platform", userVerification: "required", residentKey: "discouraged" } } });
      bio = { id: to64(c.rawId), client: to64(c.response.clientDataJSON), auth: to64(c.response.getAuthenticatorData()), key: to64(c.response.getPublicKey()) };
    } else {
      const c = await navigator.credentials.get({ publicKey: { challenge, rpId: "localhost", allowCredentials: ids, userVerification: "required", timeout: 120000 } });
      bio = { id: to64(c.rawId), client: to64(c.response.clientDataJSON), auth: to64(c.response.authenticatorData), sig: to64(c.response.signature) };
    }
  } catch (e) { return e.name === "InvalidStateError" ? t("It is already on for this browser.") : t("The system did not confirm it. Try again."); }
  const r = await lock(fresh ? "bio.on" : "open.bio", { bio });
  return r.ok ? "" : r.text;
}

let changing = false;
function drawLock(s) {
  const l = s.lock;
  way("lPin", l.on, l.on ? l.word ? t("On: password") : t("On: PIN") : t("Off. Start with this."));
  way("lBio", l.bio, l.bio ? t("On") : l.on ? t("Off") : t("After the PIN or password"));
  $("lBio").classList.toggle("no", !l.on); $("lBio").querySelector(".switch").disabled = !l.on;
  for (const [id, on] of [["lPin", l.on], ["lBio", l.bio]]) $(id).querySelector(".switch").setAttribute("aria-checked", on);
  $("lkState").textContent = !l.on ? t("Off. Whoever uses this computer can open this page.") : l.bio ? t("On. Either way opens it.") : t("On.");
  $("lkNow").hidden = $("lkMore").hidden = !l.on;
  if (document.activeElement !== $("after")) $("after").value = l.minutes;
  $("pinForm").hidden = l.on && !changing; $("pinOn").hidden = !$("pinForm").hidden;
  $("pRecBox").hidden = l.on;
  $("pOk").textContent = l.on ? t("Save") : t("Turn on the lock");
  pinRule();
}
const isWord = () => document.querySelector("input[name=pinKind]:checked").value === "word";
function pinRule() {
  $("pinRule").textContent = isWord() ? t("At least 8 characters.") : t("At least 6 digits.");
  $("p1").inputMode = $("p2").inputMode = isWord() ? "text" : "numeric";
}
document.querySelectorAll("input[name=pinKind]").forEach((x) => { x.onchange = pinRule; });
$("pinForm").oninput = () => say("pErr", "");
$("pShow").onclick = async () => { if ($("codeText").hidden) await $("codeShow").onclick(); $("codeText").scrollIntoView({ block: "center" }); };
$("pinForm").onsubmit = async (e) => {
  e.preventDefault();
  if ($("p1").value !== $("p2").value) return say("pErr", t("The two are not the same."));
  if (!state.lock.on && !$("pRec").checked) return say("pErr", t("Write the recovery code first, then tick the box."));
  const r = await lock("pin", { pin: $("p1").value, word: isWord() });
  say("pErr", r.ok ? "" : r.text);
  if (!r.ok) return;
  $("p1").value = $("p2").value = ""; $("pRec").checked = changing = false; $("lPin").open = false;
  if (!$("codeText").hidden) $("codeShow").onclick(); // it opens the lock
  refresh();
};
$("pNew").onclick = () => { changing = true; drawLock(state); $("p1").focus(); };
$("lPin").querySelector(".switch").onclick = async (e) => {
  e.preventDefault();
  if (!state.lock.on) { $("lPin").open = true; $("p1").focus(); return; }
  if (!confirm(t("Turn off the lock? The PIN or password and the fingerprint are erased."))) return;
  const r = await lock("off");
  if (r.ok) keepKey(""); else if (r.code !== "cancelled") oops(r.text);
  changing = false;
  refresh();
};
$("lBio").querySelector(".switch").onclick = async (e) => {
  e.preventDefault();
  if (state.lock.bio) { const r = await lock("bio.off"); if (!r.ok && r.code !== "cancelled") oops(r.text); }
  else if (location.hostname !== "localhost") { location.href = `http://localhost:${location.port}/admin#security`; return; }
  else { const text = await passkey(true); say("bErr", text); $("lBio").open = !!text; }
  refresh();
};
$("lBio").querySelector("summary").addEventListener("click", (e) => { if (!state || !state.lock.on) e.preventDefault(); });
$("after").onchange = async () => { const r = await lock("after", { minutes: +$("after").value }); if (!r.ok && r.code !== "cancelled") oops(r.text); $("after").blur(); refresh(); };
async function shut() { await call("/admin/lock/leave", "{}").catch(() => {}); keepKey(""); location.reload(); }
$("lkNow").onclick = shut;
setInterval(() => { if (!gated && !stopped && state && state.lock.on && Date.now() - usedAt > state.lock.minutes * 60000) shut(); }, 5000);

// ---- problem reports ----

const APP = { android: t("Android app"), ios: t("iPhone app"), windows: t("Lockdown Chat for Windows"), server: t("This server") };
const KIND = { crash: t("stopped by mistake"), error: t("error"), hang: t("did not respond"), killed: t("was closed by the system") };
const repOpen = new Set();
let repV = -1, repShown = "", repOwnShown = false, repTimer = 0;
async function rep(action, body = {}) {
  try {
    const r = await post("/admin/reports/" + action, body);
    if (r.ok) return await r.json();
    oops((await r.text()).trim() === "gone" ? t("This report is no longer here.") : t("The request failed: {0}", action));
  } catch { oops(t("The server is not responding.")); }
  return null;
}
const clockText = (n) => new Intl.DateTimeFormat(document.documentElement.lang || "en", { dateStyle: "medium", timeStyle: "short" }).format(n);
function drawReports(s) {
  const r = s.reports;
  $("crashed").hidden = !r.crash;
  for (const [id, on] of [["repSite", r.site], ["repAlso", !r.here]]) $(id).checked = on;
  if (document.activeElement !== $("repOwn")) $("repOwn").value = r.own;
  $("repAlso").closest("label").hidden = r.own !== "auto";
  if (!$("page-options").hidden && repV !== r.v) { repV = r.v; loadReports(); }
}
async function loadReports() {
  const list = await rep("list");
  if (!list) { repV = -1; return; }
  const all = list.flatMap((g) => g.list), wait = all.filter((x) => x.site && !x.state).length, r = state.reports;
  $("repClear").hidden = !all.length;
  $("repList").replaceChildren(...(list.length ? list.map(repGroup) : [el("li", "soft", t("No reports."))]));
  $("repState").textContent = [t("Waiting to be sent: {0}", wait), r.ok ? t("Last sent: {0}", clockText(r.ok)) : "", r.bad ? t("Last failure: {0}", clockText(r.bad)) + " (" + ({ offline: t("no connection to the site"), busy: t("the site takes no more for now"), refused: t("the site refused a report") }[r.why] || t("unexpected answer")) + ")" : ""].filter(Boolean).join(" · ");
}
function repGroup(g) {
  const li = el("li"), d = el("details", "way"), sum = el("summary"), body = el("ul", "list"), key = [g.app, g.kind, g.code, g.type, g.num, g.where].join(" ");
  sum.append(el("b", "", (APP[g.app] || g.app) + ": " + (KIND[g.kind] || g.kind)), el("span", "now", String(g.list.length)));
  d.append(sum, el("small", "ltr", [g.code, g.type, g.num === "0" ? "" : g.num, g.where].filter(Boolean).join(" · ")), body);
  d.open = repOpen.has(key);
  d.ontoggle = () => { if (d.open) repOpen.add(key); else repOpen.delete(key); };
  for (const x of g.list) {
    const row = el("li"), text = el("span", "grow", isolate([x.ver, x.os, x.model].filter(Boolean).join(" · ")));
    text.append(el("small", "", " " + [x.day, x.note ? t("with a note") : "", x.state === "sent" ? t("sent to lockdown.chat") : x.state === "refused" ? t("refused by lockdown.chat") : x.site ? t("waiting") : t("stays on this computer")].filter(Boolean).join(" · ")));
    const see = el("button", "", t("Show")), del = el("button", "danger", t("Delete"));
    see.onclick = () => showReport(x.id);
    del.onclick = async () => { if (await rep("del", { id: x.id })) refresh(); };
    row.append(text, see, del);
    body.append(row);
  }
  if (g.list.length > 1) {
    const b = el("button", "danger", t("Delete these {0}", g.list.length)), row = el("li");
    b.onclick = async () => { if (confirm(t("Delete these reports now?")) && await rep("del", { id: g.list.map((x) => x.id).join(" ") })) refresh(); };
    row.append(b);
    body.append(row);
  }
  li.append(d);
  return li;
}
function openReport(own, out) {
  repOwnShown = own;
  repShown = out.id;
  $("repH").textContent = own ? t("Report a problem") : t("Problem report");
  for (const id of ["repWhat", "repNoteBox", "repGoBox", "repSend"]) $(id).hidden = !own;
  $("repSaid").hidden = own || !out.note;
  $("repSaid").textContent = own ? "" : out.note;
  $("repText").textContent = out.text;
  $("repCopy").hidden = !navigator.clipboard;
  $("repSend").disabled = $("repDrop").disabled = false;
  if (!$("repDlg").open) $("repDlg").showModal();
}
async function showReport(id) { const out = await rep("get", { id }); if (out) openReport(false, { id, ...out }); }
async function newDraft() { const out = await rep("draft", { note: $("repNote").value }); if (out) openReport(true, out); return !!out; }
$("repNew").onclick = $("crashSee").onclick = () => { $("repNote").value = ""; $("repGo").checked = true; newDraft(); };
$("repNote").oninput = () => { // nothing is sent that is not shown
  $("repSend").disabled = $("repDrop").disabled = true;
  clearTimeout(repTimer);
  repTimer = setTimeout(newDraft, 400);
};
$("repSend").onclick = async () => { $("repSend").disabled = true; if (await rep("send", { id: repShown, on: $("repGo").checked })) $("repDlg").close(); refresh(); };
$("repDrop").onclick = async () => { if (await rep(repOwnShown ? "drop" : "del", { id: repShown })) $("repDlg").close(); refresh(); };
$("repClose").onclick = () => $("repDlg").close();
$("repDlg").onclose = () => clearTimeout(repTimer);
$("repCopy").onclick = () => navigator.clipboard.writeText($("repText").textContent).then(() => { $("repCopy").textContent = t("Copied"); setTimeout(() => { $("repCopy").textContent = t("Copy"); }, 2000); });
$("repClear").onclick = async () => { if (confirm(t("Delete all reports now? Those that wait are not sent."))) { await rep("clear"); refresh(); } };
$("crashNo").onclick = async () => { await rep("later"); refresh(); };
$("repSite").onchange = async () => { await rep("site", { on: $("repSite").checked }); refresh(); };
async function repChoice() {
  const id = $("repOwn").value, was = state.reports.own;
  if (id === "auto" && was !== "auto" && !confirm(t("Make a report by itself when an error was noted? At most one a day, without a note. It holds the error, the version of this program, and the model and system of this computer. It leaves this computer only if you also allow sending to lockdown.chat."))) { $("repOwn").value = was; return; }
  await rep("own", { id, on: $("repAlso").checked });
  $("repOwn").blur();
  refresh();
}
$("repOwn").onchange = $("repAlso").onchange = repChoice;

// An error in this page goes into the journal of the server: its class, file and line, and never its text.
let faults = 0;
function fault(error, file, line) {
  if (gated || stopped || ++faults > 5) return;
  const real = error instanceof Error, at = real && /([a-z0-9-]+\.js)(?:\?[^:]*)?:(\d+)/.exec(error.stack || "");
  call("/admin/reports/page", JSON.stringify({ id: real ? String(error.name) : "", note: String(file || (at ? at[1] : "")).split(/[?#]/)[0].split("/").pop(), line: line || (at ? +at[2] : 0) })).catch(() => {});
}
addEventListener("error", (e) => { if (e.error || e.lineno) fault(e.error, e.filename, e.lineno); });
addEventListener("unhandledrejection", (e) => fault(e.reason));

$("nextGo").onclick = () => nextDo && nextDo();
addEventListener("hashchange", show);
show();
refresh();
setInterval(() => { if (!stopped && !document.hidden) refresh(); }, 3000);
