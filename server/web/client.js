"use strict";
const $ = (id) => document.getElementById(id);
const WEEK = 7 * 864e5, KEEP_KEYS = 30 * 864e5, TTL = 7 * 86400, MAX_MSGS = 1500;
const load = (k, d) => { try { return JSON.parse(localStorage.getItem("ldc." + k)) ?? d; } catch { return d; } };
const save = (k, v) => localStorage.setItem("ldc." + k, JSON.stringify(v));

// ---- identity ----
let me = load("me", null); // {sign, name, ts, keys: [{seed, since, until}]}
let msgs = load("msgs", []);
let accepted = load("accepted", null); // id -> 1: people who may write to me
let barred = load("barred", {}); // id -> "refused" or "blocked"
let requests = load("requests", {}); // id -> {at, list: envelopes}
let dropped = load("dropped", 0);
let who = load("who", "ask"), hidden = load("hidden", false);
let agreed = load("agreed", {}); // server id -> the terms of its record that I agreed to
if (!accepted) { // the rule is new here: whoever I talk to already stays, and hidden people become blocked
  accepted = {};
  for (const x of msgs) if (x.to !== "room") accepted[x.mine ? x.to : x.from] = 1;
  for (const id of load("muted", [])) barred[id] = "blocked";
  save("accepted", accepted); save("barred", barred); localStorage.removeItem("ldc.muted");
}
let rooms = load("rooms", {}); // server id -> last public room position
const cards = new Map(), online = new Set(), area = new Set(), unread = {};
let ws, ready = false, hello, serverName = "", current = "room", retry = 1000, stopped = "", offset = 0, membersAfter = 0, serverSeen = "";
const kept = load("cards", {}), firstSeen = load("first", {}); // cards of people I talk to; when each card came here
for (const c of Object.values(kept)) cards.set(LDC.hex(LDC.unb64(c.signKey)), c);
const waitingTickets = new Map();
const params = new URLSearchParams(location.hash.slice(1));

const myId = () => LDC.hex(LDC.signPub(LDC.unhex(me.sign)));
const seeds = () => me.keys.map((k) => LDC.unhex(k.seed));
const myCard = () => LDC.makeCard(LDC.unhex(me.sign), LDC.unhex(me.keys[0].seed), me.name, me.ts);
const clock = () => Date.now() + offset;

// A new encryption key every week. Old ones are erased after 30 days, so older recorded messages stay closed.
function rotate() {
  const at = Date.now();
  if (!me.keys.length || at - me.keys[0].since > WEEK) {
    if (me.keys.length) me.keys[0].until = at + KEEP_KEYS;
    me.keys.unshift({ seed: LDC.hex(LDC.newSeed()), since: at });
    me.ts = Math.max(clock(), me.ts + 1);
  }
  me.keys = me.keys.filter((k) => !k.until || k.until > at);
  save("me", me);
}

function keep() {
  if (msgs.length > MAX_MSGS) msgs = msgs.slice(-MAX_MSGS);
  try { save("msgs", msgs); return true; } catch { return false; }
}

// ---- connection ----
const ERR = {
  bad_code: t("The join code is wrong."), join_closed: t("The server owner has closed joining."), blocked: t("The owner of this server has blocked you."),
  rate_limited: t("Too many attempts. Wait a minute, then try again."), server_full: t("The server is full."), replaced: t("The chat was opened in another page."),
  bad_card: t("This name is not accepted. Change it and try again."), bad_version: t("This page is out of date. Reload it."), unknown_recipient: t("This person is not known on the network right now."),
  queue_full: t("This person has too many messages waiting. Try later."), slow_down: t("You sent a lot in a short time. It will be sent again shortly."),
  log: t("You did not agree to the record that this server keeps, so you are not connected. Press Join to read it again."),
  bad_time: t("Your device clock is wrong. Set it, then try again."), expired: t("The message expired before it was sent."), too_large: t("The file is larger than 25 MB."), storage_full: t("File storage is full, or you reached your daily limit."),
};
const explain = (code) => ERR[code] || t("The server had an error.");
const FATAL = ["bad_code", "join_closed", "blocked", "server_full", "replaced", "bad_card", "bad_version", "bad_request", "bad_signature"];

function connect() {
  stopped = "";
  ws = new WebSocket((location.protocol === "https:" ? "wss://" : "ws://") + location.host + "/v1/ws");
  const mine = ws;
  ws.onmessage = (e) => { if (mine === ws) receive(JSON.parse(e.data)); };
  ws.onclose = () => {
    if (mine !== ws) return;
    ready = false;
    showState();
    if (!stopped && !$("join").hidden) $("joinErr").textContent = t("Cannot reach the server. Retrying.");
    for (const f of waitingTickets.values()) f({ error: "server_error" });
    waitingTickets.clear();
    if (!stopped) setTimeout(connect, retry = Math.min(retry * 1.6, 15000));
  };
}
const tell = (o) => ws.send(JSON.stringify(o));

function receive(m) {
  switch (m.t) {
    case "hello": {
      hello = m;
      if (m.log && !hasAgreed(m)) { stopped = "log"; ws.close(); askLog(); break; }
      offset = Math.abs(m.now - Date.now()) > 60000 ? m.now - Date.now() : 0;
      if (serverSeen !== m.serverId) { membersAfter = 0; serverSeen = m.serverId; }
      rotate();
      const card = myCard();
      const auth = { t: "auth", v: 1, card, sig: LDC.sign(LDC.unhex(me.sign), `LDC1-auth\n${m.serverId}\n${m.nonce}`), roomAfter: rooms[m.serverId] || 0, membersAfter };
      if (m.req) auth.req = 1; // earlier servers refuse a number here
      const code = ($("code").value || params.get("c") || "").toUpperCase().replace(/[^A-Z0-9]/g, "");
      if (m.join === "code" && code) auth.joinProof = LDC.joinProof(m.nonce, code, card.signKey);
      if (hidden) auth.hide = true;
      if (m.log) Object.assign(auth, { log: m.log, device: device() });
      tell(auth);
      break;
    }
    case "ready":
      ready = true; retry = 1000; serverName = m.name || hello.name;
      save("joined", true);
      $("join").hidden = true; $("chat").hidden = false;
      $("saveNote").hidden = load("saved", false);
      helpAgain();
      online.clear(); area.clear();
      showState(); draw();
      flush();
      break;
    case "log":
      hello.log = m.log;
      if (m.log && !hasAgreed(hello)) askLog();
      else if (m.log) tell({ t: "log.ok", log: m.log, device: device() });
      else if ($("logBox").open) $("logBox").close();
      showState();
      break;
    case "members": {
      let fresh = false;
      for (const c of m.list) {
        const id = LDC.hex(LDC.unb64(c.signKey));
        takeCard(c, id);
        if (!firstSeen[id.slice(0, 12)]) { firstSeen[id.slice(0, 12)] = Date.now(); fresh = true; }
      }
      if (fresh) try { save("first", firstSeen); } catch { /* everyone counts as new then */ }
      if (!m.seq) drawHelp(); // the cards that belong to urgent requests come first
      else { membersAfter = m.seq; drawPeople(); drawHead(); drawTalk(); flush(); } // old messages also get their names now
      break;
    }
    case "presence":
      if (m.online) m.online.forEach((x) => online.add(x));
      else if (m.on) online.add(m.id); else online.delete(m.id);
      drawPeople(); drawHead();
      break;
    case "area":
      m.off.forEach((x) => area.delete(x)); m.on.forEach((x) => area.add(x));
      drawPeople(); drawHead();
      break;
    case "env": { const s = ws, ok = () => s.readyState === 1 && s.send(JSON.stringify({ t: "ack", seq: m.seq })); if (incoming(m.env, ok)) ok(); break; }
    case "room": { const id = hello.serverId, ok = () => { rooms[id] = Math.max(rooms[id] || 0, m.seq); save("rooms", rooms); }; if (incoming(m.env, ok)) ok(); break; }
    case "urgent": incoming(m.env, () => {}); break; // it comes again as "room"
    case "reach": helpReach(m); break;
    case "stored": {
      if (helpStored(m.id)) break;
      const x = msgs.find((q) => q.id === m.id && q.mine);
      if (x && x.st === "wait") { x.st = "stored"; delete x.env; keep(); drawTalk(); }
      break;
    }
    case "blob.ticket": waitingTickets.get(m.req)?.(m); waitingTickets.delete(m.req); break;
    case "error": failed(m); break;
  }
}

function failed(m) {
  if (m.id && helpFailed(m)) return;
  if (!ready || FATAL.includes(m.code)) {
    stopped = m.code;
    if ($("chat").hidden || m.code === "bad_code" || m.code === "bad_card") {
      $("chat").hidden = true; $("join").hidden = false;
      $("joinErr").textContent = explain(m.code);
      if (m.code === "bad_code") $("codeBox").hidden = false;
      if (m.code === "rate_limited") $("go").disabled = false;
    }
    showState();
    return;
  }
  const x = msgs.find((q) => q.id === m.id && q.mine);
  if (m.code === "slow_down") { setTimeout(flush, 8000); }
  else if (x) { x.st = "fail"; delete x.env; keep(); drawTalk(); }
  warn(explain(m.code));
}

// Unsent messages are sent again with the same bytes, so the other side can drop repeats.
let lastFlush = 0;
function flush() {
  if (!ready || Date.now() - lastFlush < 1000) return;
  lastFlush = Date.now();
  for (const x of msgs) if (x.mine && x.st === "wait" && x.env) tell({ t: "send", env: x.env });
  helpFlush();
}

// ---- voice messages ----
// They are too large for localStorage, so their sound is kept in a small database of its own.
const VOICE_MAX = 65536;
let clipDB;
function clips(mode, run) {
  clipDB ||= new Promise((ok, no) => {
    const r = indexedDB.open("ldc", 1);
    r.onupgradeneeded = () => r.result.createObjectStore("clips");
    r.onsuccess = () => ok(r.result); r.onerror = () => { clipDB = null; no(r.error); };
  });
  return clipDB.then((db) => new Promise((ok, no) => {
    const tx = db.transaction("clips", mode), r = run(tx.objectStore("clips"));
    tx.oncomplete = () => ok(r.result); tx.onerror = tx.onabort = () => no(tx.error);
  }));
}
const clipKey = (x) => x.from + x.id;
function dropOldClips() {
  clips("readwrite", (s) => {
    const r = s.getAllKeys();
    r.onsuccess = () => { const used = new Set(msgs.filter((x) => x.voice).map(clipKey)); r.result.forEach((k) => used.has(k) || saving.has(k) || s.delete(k)); };
    return r;
  }).catch(() => {});
}
const length = (ms) => Math.floor(ms / 60000) + ":" + String(Math.floor(ms / 1000) % 60).padStart(2, "0");

const saving = new Map(); // message key -> the server positions to confirm once it is saved
function incomingVoice(x, data, confirm) {
  const k = clipKey(x);
  if (saving.has(k)) { saving.get(k).push(confirm); return; }
  saving.set(k, [confirm]);
  clips("readwrite", (s) => s.put(data, k)).then(() => add(x), () => { warn(t("Browser storage is full, so the new message was not saved.")); return false; })
    .then((ok) => { const l = saving.get(k); saving.delete(k); if (ok) l.forEach((f) => f()); });
}

async function playVoice(x, button) {
  button.disabled = true;
  try {
    const data = await clips("readonly", (s) => s.get(clipKey(x))), f = data && Ogg.file(data);
    if (!f) throw new Error("no sound");
    showMedia(x, "audio", f.bytes, "audio/ogg");
  } catch { button.disabled = false; button.textContent = t("This sound cannot be played"); }
}

function showMedia(x, kind, bytes, type) {
  const url = URL.createObjectURL(new Blob([bytes], { type })), node = el(kind);
  node.controls = true; node.playsInline = true; node.src = url;
  node.onerror = () => { node.replaceWith(el("span", "soft", t("This browser cannot play it. Save it and open it with another app."))); };
  opened.set(x.id, { url, node });
  drawTalk();
  node.play().catch(() => {});
}

// ---- messages ----
// incoming returns true once the message is safely saved, or is not worth keeping.
// Voice is saved a moment later, and then calls confirm itself.
function incoming(b64, confirm) {
  const e = LDC.parse(LDC.unb64(b64));
  const self = myId();
  if (!e || (e.type !== LDC.ROOM && e.to !== self)) return true;
  if (e.type !== LDC.ROOM) { // a server is told the same, and as fast, whatever happens here
    if (barred[e.from]) return true;
    if (!accepted[e.from] && e.type === LDC.PRIVATE && e.from !== self && (who !== "nobody" || askedLately())) {
      const p = LDC.open(e, seeds());
      if (p?.k === "offer") return takeOffer(e, p);
    }
    if (!accepted[e.from] && e.type === LDC.PRIVATE && e.from !== self && who !== "everyone") { if (who === "ask") request(e, b64); return true; }
  }
  if (e.type === LDC.RECEIPT) {
    const p = LDC.open(e, seeds());
    takeCard(p?.card, e.from);
    if (p?.k === "receipt" && Array.isArray(p.ids)) {
      for (const x of msgs) if (x.mine && x.to === e.from && p.ids.includes(x.id)) x.st = "got";
      keep(); drawTalk();
    }
    return true;
  }
  const need = NEED.read(e);
  if (need) return takeNeed(e, need);
  if (msgs.some((x) => x.id === e.id && x.from === e.from)) return true;
  if (e.from === self) return true; // sent from this identity before the page lost its history
  const p = LDC.open(e, seeds()), room = e.type === LDC.ROOM;
  const x = { id: e.id, from: e.from, to: room ? "room" : self, at: Math.min(e.created, clock()) };
  if (!room) takeCard(p?.card, e.from);
  if (p?.k === "offer" && !room) return takeOffer(e, p);
  if (!p) x.broken = true;
  else if (p.k === "text" && typeof p.text === "string") x.text = p.text;
  else if (p.k === "file" && typeof p.blob === "string") x.file = { name: String(p.name).slice(0, 200), mime: String(p.mime), size: Number(p.size) || 0, blob: p.blob, key: String(p.key), ...(p.ms > 0 && { ms: Number(p.ms) }), ...(typeof p.thumb === "string" && p.thumb.length <= 8192 && { thumb: p.thumb }) };
  else if (p.k === "wifi") {
    if (room) return true; // a password never belongs in the public room
    if (goodWifi(p)) x.wifi = { ssid: p.ssid, pass: p.sec === "open" ? "" : p.pass, sec: p.sec }; else x.broken = true;
  }
  else if (p.k === "voice" && typeof p.data === "string") {
    let data; try { data = LDC.unb64(p.data); } catch { data = new Uint8Array(); }
    const f = data.length <= VOICE_MAX && Ogg.file(data);
    if (f) { x.voice = f.ms; incomingVoice(x, data, confirm); return false; }
    x.broken = true;
  } else x.unknown = true;
  return add(x);
}

// ---- who may write to me ----
function takeCard(c, id) {
  const old = cards.get(id);
  try { if (!c || typeof c.name !== "string" || !c.name.trim() || [...c.name].length > 40 || /[\p{Cc}\p{Cf}]/u.test(c.name) || !(c.ts > 0) || LDC.unb64(c.boxKey).length !== 1216 || LDC.hex(LDC.unb64(c.signKey)) !== id || old && c.ts <= old.ts && kept[id] || !LDC.checkCard(c)) return; } catch { return; }
  if (!old || c.ts > old.ts) cards.set(id, c);
  keepCard(id);
}
// The card of someone I talk to stays here, because a hidden person is on no list.
function keepCard(id) {
  const c = cards.get(id);
  if (!c || !accepted[id] || kept[id]?.ts === c.ts) return;
  kept[id] = c;
  try { save("cards", kept); } catch { delete kept[id]; }
}
function accept(id) {
  if (accepted[id] && !barred[id]) return;
  accepted[id] = 1; delete barred[id];
  save("accepted", accepted); save("barred", barred);
  keepCard(id);
  const r = requests[id];
  if (!r) return;
  delete requests[id]; saveRequests();
  for (const env of r.list) incoming(env, () => {});
}
function bar(id, how) {
  barred[id] = how; delete requests[id];
  save("barred", barred); saveRequests();
}
function saveRequests() { try { save("requests", requests); return true; } catch { return false; } }

const MAX_REQ = 50, MAX_NEW = 35, MAX_EACH = 5, MAX_REQ_SIZE = 1500000, DAY = 864e5;
const isNew = (id) => !(Date.now() - firstSeen[id.slice(0, 12)] > DAY);
const reqSize = () => Object.values(requests).reduce((n, r) => n + r.list.reduce((k, e) => k + e.length, 0), 0);
function request(e, b64) {
  const lose = () => { dropped++; save("dropped", dropped); drawPeople(); };
  let r = requests[e.from];
  if (r?.list.some((q) => LDC.parse(LDC.unb64(q)).id === e.id)) return;
  if (r && r.list.length >= MAX_EACH) return lose();
  if (!LDC.open(e, seeds())) return; // not for this device any more
  if (!r) {
    const ids = Object.keys(requests), young = ids.filter(isNew).sort((a, b) => requests[a].at - requests[b].at);
    if (ids.length >= MAX_REQ || isNew(e.from) && young.length >= MAX_NEW) {
      if (!young.length) return lose();
      dropped += requests[young[0]].list.length;
      delete requests[young[0]];
    }
    r = requests[e.from] = { at: Date.now(), list: [] };
  }
  r.list.push(b64);
  for (let n = reqSize(); n > MAX_REQ_SIZE; n = reqSize()) { // the largest gives way, so that sound cannot push out text
    const [id, i] = Object.entries(requests).flatMap(([k, q]) => q.list.map((x, j) => [k, j, x.length])).sort((a, b) => b[2] - a[2])[0];
    requests[id].list.splice(i, 1); dropped++;
    if (!requests[id].list.length) delete requests[id];
  }
  if (!saveRequests()) { r.list = r.list.filter((x) => x !== b64); if (!r.list.length) delete requests[e.from]; saveRequests(); return lose(); }
  save("dropped", dropped);
  drawPeople();
  if (current === "requests") drawTalk();
}
function oldRequests() {
  for (const [id, r] of Object.entries(requests)) if (Date.now() - r.at > 30 * DAY) delete requests[id];
  saveRequests();
}
const peeked = new Map();
function peek(b64) { // what a request says, without opening anything in it
  if (!peeked.has(b64)) {
    const e = LDC.parse(LDC.unb64(b64)), p = LDC.open(e, seeds());
    takeCard(p?.card, e.from);
    const size = (n) => n > 1048576 ? t("{0} MB", (n / 1048576).toFixed(1)) : t("{0} KB", Math.max(1, Math.ceil(n / 1024)));
    peeked.set(b64, { at: e.created, text: p?.k === "text" && typeof p.text === "string" ? p.text : "",
      kind: p?.k === "voice" ? t("Voice message ({0})", size(b64.length * 0.75)) : p?.k === "file" ? t("File ({0})", size(Number(p.size) || 0)) : p?.k === "wifi" ? t("A Wi-Fi password") : p?.k === "missed" ? t("Missed call") : p?.k === "text" ? "" : t("This page does not support this kind of message.") });
  }
  return peeked.get(b64);
}
const plainName = (s) => s.normalize("NFKC").replace(/[\p{Cf}\s]/gu, "").toLowerCase();
function drawRequests(box) {
  const ids = Object.keys(requests).sort((a, b) => requests[b].at - requests[a].at);
  box.replaceChildren(...ids.map((id) => {
    const d = el("div", "req stack"), list = requests[id].list.map(peek); // also takes the name that came inside
    const h = el("div", "row"); h.append(el("b", "", nameOf(id)), el("small", "ltr", id.slice(0, 8)));
    d.append(h);
    const twin = Object.keys(accepted).find((a) => a !== id && cards.has(a) && cards.has(id) && plainName(nameOf(a)) === plainName(nameOf(id)));
    if (twin) d.append(el("p", "warn", t("You already talk to someone called {0}. This is a different person.", nameOf(twin))));
    for (const m of list) d.append(el("p", m.kind ? "soft" : "", m.kind || m.text), el("small", "", time(m.at)));
    const row = el("div", "row");
    for (const [text, cls, f] of [[t("Accept"), "main", () => { accept(id); current = id; }], [t("Refuse"), "", () => bar(id, "refused")], [t("Block"), "danger", () => bar(id, "blocked")]]) {
      const b = el("button", cls, text);
      b.setAttribute("aria-label", text + " " + nameOf(id));
      b.onclick = () => { if (!ready) return warn(t("Not connected to the server right now.")); f(); draw(); };
      row.append(b);
    }
    d.append(row);
    return d;
  }));
  if (!ids.length) box.append(el("p", "soft", t("No requests.")));
  if (dropped) { const p = el("p", "soft", tn(dropped, "{0} message from a stranger did not fit and was dropped.", "{0} messages from strangers did not fit and were dropped.") + " "), b = el("button", "", t("Got it")); b.onclick = () => { dropped = 0; save("dropped", 0); draw(); }; p.append(b); box.append(p); }
}

// ---- the record that a server may keep ----
const hasAgreed = (h) => { const a = agreed[h.serverId]; return !!a && a.v === h.log.v && a.days >= h.log.days; };
function device() {
  const u = navigator.userAgent, os = /Android [\d.]+/.exec(u)?.[0] || (/iPhone|iPad/.test(u) ? "iOS" : /Windows/.test(u) ? "Windows" : /Mac OS X/.test(u) ? "Mac" : /Linux/.test(u) ? "Linux" : "");
  return { os, app: "browser page" };
}
function askLog(again) {
  $("logText").textContent = tn(hello.log.days, "The owner of this server keeps a record of its members for {0} day: who calls whom, when, for how long, and whether it was voice or video; and for each connection the time, the IP and MAC address, and the device's model, system and app version.", "The owner of this server keeps a record of its members for {0} days: who calls whom, when, for how long, and whether it was voice or video; and for each connection the time, the IP and MAC address, and the device's model, system and app version.");
  $("logYes").hidden = $("logNo").hidden = !!again; $("logClose").hidden = !again;
  if (!$("logBox").open) $("logBox").showModal();
}
$("logYes").onclick = () => {
  agreed[hello.serverId] = hello.log; save("agreed", agreed);
  $("logBox").close();
  if (ready && ws.readyState === 1) tell({ t: "log.ok", log: hello.log, device: device() }); else if (stopped) connect();
  showState();
};
$("logNo").onclick = () => {
  $("logBox").close();
  stopped = "log"; ready = false; ws.close();
  $("chat").hidden = true; $("join").hidden = false;
  $("joinErr").textContent = explain("log");
};
$("logBox").oncancel = (e) => { if ($("logClose").hidden) e.preventDefault(); };
$("logClose").onclick = () => $("logBox").close();
$("logSign").onclick = () => askLog(true);

const bytes = (s) => new TextEncoder().encode(s).length;
function goodWifi(p) {
  return typeof p.ssid === "string" && p.ssid !== "" && bytes(p.ssid) <= 32 && !/[\p{Cc}]/u.test(p.ssid)
    && (p.sec === "open" || ["wpa", "sae"].includes(p.sec) && typeof p.pass === "string" && p.pass !== "" && bytes(p.pass) <= 128 && !/[\p{Cc}]/u.test(p.pass));
}

function add(x) {
  const room = x.to === "room";
  msgs.push(x);
  if (!keep()) { msgs.pop(); warn(t("Browser storage is full, so the new message was not saved.")); return false; }
  if (!room && (!x.broken || x.voice)) sendReceipt(x.from, x.id);
  const chat = room ? "room" : x.from;
  if (barred[x.from] !== "blocked" && (chat !== current || document.hidden)) unread[chat] = (unread[chat] || 0) + 1;
  drawPeople(); drawTalk();
  return true;
}

function envelope(type, to, payload, id) {
  const c = to && cards.get(to);
  if (to && !c) return null;
  if (to && hidden) payload = { ...payload, card: myCard() }; // no server hands it out
  return LDC.b64(LDC.seal({ type, id: LDC.unhex(id), to: c ? { signKey: LDC.unb64(c.signKey), boxKey: LDC.unb64(c.boxKey) } : null, created: clock(), ttl: TTL, signSeed: LDC.unhex(me.sign) }, payload));
}

function sendReceipt(to, id) {
  const env = envelope(LDC.RECEIPT, to, { k: "receipt", ids: [id] }, LDC.hex(LDC.randomBytes(16)));
  if (env) tell({ t: "send", env });
}

function sendPayload(payload, extra) {
  const room = current === "room", id = LDC.hex(LDC.randomBytes(16));
  if (room && hidden) return false;
  const env = envelope(room ? LDC.ROOM : LDC.PRIVATE, room ? null : current, payload, id);
  if (!env) { warn(explain("unknown_recipient")); return false; }
  if (env.length > 131072) { warn(t("The message is too long. Split it.")); return false; }
  msgs.push({ id, from: myId(), to: current, at: clock(), mine: true, st: "wait", env, ...extra });
  if (!room) { helpMet(current); accept(current); } // whoever I write to may answer
  if (!keep()) warn(t("Browser storage is full, so this message will be gone after you close the page."));
  if (ready) tell({ t: "send", env });
  drawTalk();
  return true;
}

// plainPicture draws a picture again, which leaves out what cameras write into the file: the place, the time and the
// device. It gives nothing when the browser cannot do that.
async function plainPicture(f) {
  const type = f.type === "image/png" || f.type === "image/webp" ? f.type : "image/jpeg";
  try {
    const b = await createImageBitmap(f, { imageOrientation: "from-image" }), c = document.createElement("canvas");
    c.width = b.width; c.height = b.height;
    c.getContext("2d").drawImage(b, 0, 0);
    b.close();
    const out = await new Promise((ok) => c.toBlob(ok, type, 0.92));
    if (!out || out.type !== type) return null;
    return new File([out], type === f.type ? f.name : f.name.replace(/\.[^.]*$/, "") + ".jpg", { type });
  } catch { return null; }
}

async function sendFile(f) {
  if (!ready) return warn(t("Not connected to the server right now."));
  if (f.size > 25 * 1048576 - 16) return warn(explain("too_large"));
  if (!f.size) return warn(t("The file is empty."));
  const chat = current;
  if (/^image\/(?!gif|svg)/.test(f.type) || /\.(jpe?g|hei[cf]|avif|tiff?)$/i.test(f.name)) {
    const plain = await plainPicture(f);
    if (!plain && !confirm(t("The place and time of this picture could not be removed from the file. Send it anyway?"))) return;
    if (plain) f = plain;
    if (f.size > 25 * 1048576 - 16) return warn(explain("too_large"));
  } else if ((/^video\//.test(f.type) || /\.(mp4|m4v|mov|3gp|3g2|mkv|avi|webm)$/i.test(f.name)) && !confirm(t("A video file can contain the place where it was taken. Send it?"))) return;
  warn(t("Uploading the file…"));
  try {
    const key = LDC.randomBytes(32), data = LDC.sealFile(key, new Uint8Array(await f.arrayBuffer()));
    const req = LDC.hex(LDC.randomBytes(8));
    const ticket = await new Promise((ok) => { waitingTickets.set(req, ok); tell({ t: "blob.new", req, size: data.length }); });
    if (ticket.error) return warn(explain(ticket.error));
    await putFile(ticket.id, data);
    const file = { name: f.name, mime: f.type, size: f.size, blob: ticket.id, key: LDC.b64(key) };
    const back = current;
    current = chat;
    sendPayload({ k: "file", ...file }, { file });
    current = back;
    drawTalk();
    warn("");
  } catch { warn(t("The upload did not finish. Try again.")); }
}

// putFile goes on from where the link broke instead of sending the whole file again.
async function putFile(id, data) {
  const url = "/v1/blob/" + id;
  for (let from = 0, tries = 0; ; tries++) {
    try {
      const r = await fetch(url + (from ? "?from=" + from : ""), { method: "PUT", body: from ? data.subarray(from) : data });
      if (r.ok) return;
    } catch { /* the link broke */ }
    if (tries === 8) throw new Error("upload");
    await new Promise((ok) => setTimeout(ok, Math.min(500 * 2 ** tries, 15000)));
    const r = await fetch(url + "/have").catch(() => null); // null: still away, the next try asks again
    if (!r) continue;
    if (!r.ok) throw new Error("upload");
    const s = await r.json();
    if (s.done) return;
    from = s.have;
  }
}

const opened = new Map();
async function getFile(x, button) {
  button.disabled = true; button.textContent = t("Downloading…");
  try {
    const r = await fetch("/v1/blob/" + x.file.blob);
    if (!r.ok) throw new Error(r.status);
    const data = LDC.openFile(LDC.unb64(x.file.key), new Uint8Array(await r.arrayBuffer()));
    const media = /^(audio|video)\/(mp4|webm|ogg|mpeg|aac|wav|quicktime|3gpp)$/.exec(x.file.mime);
    if (media) return showMedia(x, media[1], data, x.file.mime);
    const image = /^image\/(png|jpeg|gif|webp)$/.test(x.file.mime);
    opened.set(x.id, { url: URL.createObjectURL(new Blob([data], { type: image ? x.file.mime : "application/octet-stream" })), image });
    drawTalk();
  } catch { button.disabled = false; button.textContent = t("File not available now. Try again"); }
}

function thumb(x) {
  const k = "thumb " + x.id;
  if (!opened.has(k)) { let b; try { b = LDC.unb64(x.file.thumb); } catch { b = new Uint8Array(); } opened.set(k, URL.createObjectURL(new Blob([b], { type: "image/jpeg" }))); }
  return opened.get(k);
}

// ---- screen ----
function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined) e.textContent = text;
  return e;
}
const nameOf = (id) => id === "room" ? t("Public room") : id === "requests" ? t("Message requests") : id === "help" ? t("Help requests") : cards.get(id)?.name || t("Person {0}", id.slice(0, 6));
const time = (at) => new Date(at).toLocaleString(LANG, { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
function warn(text) { $("err").textContent = text; $("err").hidden = !text; }

function showState() {
  $("me").textContent = me?.name || "";
  $("state").textContent = stopped ? explain(stopped) : ready ? t("Connected to {0}", serverName) : t("Not connected. Retrying automatically.");
  $("logSign").hidden = !ready || !hello.log;
}

const here = (id) => online.has(id) || area.has(id);
function drawPeople() {
  const box = $("people"), q = $("find").value.trim().toLowerCase(), self = me && myId();
  const last = {};
  for (const x of msgs) last[x.to === "room" ? "room" : x.mine ? x.to : x.from] = x.at;
  const ids = [...new Set([...cards.keys(), ...Object.keys(last)])].filter((i) => i !== self && i !== "room" && barred[i] !== "blocked" && !requests[i] && (!q || nameOf(i).toLowerCase().includes(q)));
  ids.sort((a, b) => (last[b] || 0) - (last[a] || 0) || here(b) - here(a) || nameOf(a).localeCompare(nameOf(b), LANG));
  const dup = {};
  for (const i of ids) dup[nameOf(i)] = (dup[nameOf(i)] || 0) + 1;
  const asking = Object.keys(requests).length;
  box.replaceChildren(...["help", "room", ...(asking || dropped || current === "requests" ? ["requests"] : []), ...ids.slice(0, 300)].map((id) => {
    const b = el("button", "person" + (id === current ? " sel" : ""));
    if (id.length === 64) b.append(el("span", "dot" + (here(id) ? " on" : "")));
    b.append(el("span", "grow", nameOf(id) + (dup[nameOf(id)] > 1 ? " (" + id.slice(0, 6) + ")" : "")));
    const n = id === "requests" ? asking : id === "help" ? helpCount() : unread[id];
    if (n) b.append(el("span", "count" + (id === "help" ? " urgent" : ""), n));
    b.onclick = () => { if (current !== id) closeWifi(); if (id === "help") view.at = "list"; current = id; delete unread[id]; $("chat").classList.add("open"); $("safety").hidden = true; warn(""); draw(); };
    return b;
  }));
  const out = Object.keys(barred);
  $("barredBox").hidden = !out.length;
  if (!$("barred").contains(document.activeElement)) $("barred").replaceChildren(...out.map((id) => {
    const li = el("li"), b = el("button", "", t("Undo")), name = el("span", "grow", nameOf(id));
    name.append(el("small", "", " " + (barred[id] === "blocked" ? t("blocked") : t("refused"))));
    b.setAttribute("aria-label", t("Undo") + " " + nameOf(id));
    b.onclick = () => { b.blur(); delete barred[id]; save("barred", barred); draw(); };
    li.append(name, b);
    return li;
  }));
  if (ids.length > 300) box.append(el("p", "soft top", t("Showing 300 people. Use search to find others.")));
}

function drawHead() {
  const room = current === "room", help = current === "help", asks = help || current === "requests";
  $("title").textContent = nameOf(current);
  $("sub").textContent = help ? t("They reach everyone on the network, without permission.") : asks ? t("New people who wrote to you. They are not told what you choose.") : room ? t("Everyone on the network can read this.") : online.has(current) ? t("Here now · encrypted") : area.has(current) ? t("On a neighbour's server · encrypted") : t("Away · gets your message on return");
  $("verify").hidden = $("block").hidden = $("wifi").hidden = room || asks;
  $("hiddenNote").hidden = !(room && hidden);
  $("write").hidden = asks || room && hidden;
  $("msgs").hidden = help; $("help").hidden = !help;
  $("back").classList.toggle("show", help && view.at !== "list");
}

const STATE = { wait: t("Waiting for the server"), stored: t("Stored on the server"), got: t("Received"), fail: t("Not sent") };
function drawTalk() {
  if (current === "help") return drawHelp();
  if (current === "requests") return drawRequests($("msgs"));
  const box = $("msgs"), end = box.scrollHeight - box.scrollTop - box.clientHeight < 80;
  const list = msgs.filter((x) => (current === "room" ? x.to === "room" : x.mine ? x.to === current : x.to !== "room" && x.from === current) && barred[x.from] !== "blocked");
  list.sort((a, b) => a.at - b.at);
  box.replaceChildren(...list.slice(-300).map((x) => {
    if (x.need) return helpLine(x);
    const d = el("div", "msg" + (x.mine ? " mine" : ""));
    if (current === "room" && !x.mine) d.append(el("small", "", nameOf(x.from)));
    if (x.text !== undefined) d.append(el("span", "", x.text));
    if (x.broken) d.append(el("span", "bad", t("This message could not be opened. Ask for it again.")));
    if (x.unknown) d.append(el("span", "soft", t("This page does not support this kind of message.")));
    if (x.voice) {
      const f = opened.get(x.id);
      if (f) d.append(f.node);
      else { const b = el("button", "", t("Play voice message ({0})", length(x.voice))); b.onclick = () => playVoice(x, b); d.append(b); }
    }
    if (x.wifi) {
      d.append(el("small", "", t("Wi-Fi network name")), el("b", "", x.wifi.ssid));
      if (x.wifi.sec === "open") d.append(el("small", "", t("No password")));
      else { const p = el("code", "pass", x.wifi.pass); p.dir = "ltr"; d.append(el("small", "", t("Wi-Fi password")), p); }
    }
    if (x.file) {
      const f = opened.get(x.id);
      if (f?.node) d.append(f.node);
      else if (!f && x.file.thumb) { const i = el("img"); i.src = thumb(x); i.alt = ""; d.append(i); }
      if (f?.image) { const i = el("img"); i.src = f.url; i.alt = x.file.name; d.append(i); }
      if (f) { const a = el("a", "", t("Save {0}", x.file.name)); a.href = f.url; a.download = x.file.name; d.append(a); }
      else {
        const b = el("button", "", t("Open {0} ({1})", x.file.name, x.file.size > 1048576 ? t("{0} MB", (x.file.size / 1048576).toFixed(1)) : t("{0} KB", Math.ceil(x.file.size / 1024))));
        b.onclick = () => getFile(x, b);
        d.append(b);
      }
    }
    d.append(el("small", "", time(x.at) + (x.mine ? " · " + STATE[x.st] : "")));
    return d;
  }));
  if (current !== "room" && list.length && list.every((x) => x.mine && x.st !== "got")) box.append(el("small", "soft", t("If you are new to this person, they see this as a request. “Received” appears once they accept.")));
  if (!list.length) box.append(el("p", "soft", t(current === "room" ? "No messages yet. What you write here reaches everyone on the network." : "No messages yet.")));
  if (end) box.scrollTop = box.scrollHeight;
}
function draw() { drawPeople(); drawHead(); drawTalk(); $("msgs").scrollTop = $("msgs").scrollHeight; }

$("go").onclick = () => {
  const name = $("name").value.replace(/[\p{Cc}\p{Cf}]/gu, "").trim();
  if (!name) { $("joinErr").textContent = t("Write your name first."); return; }
  if (!me) me = { sign: LDC.hex(LDC.newSeed()), name, ts: Date.now(), keys: [] };
  else if (me.name !== name) { me.name = name; me.ts = Math.max(Date.now(), me.ts + 1); }
  rotate();
  $("joinErr").textContent = t("Connecting…");
  connect();
};
$("name").onkeydown = $("code").onkeydown = (e) => { if (e.key === "Enter") $("go").click(); };
$("write").onsubmit = (e) => {
  e.preventDefault();
  const text = $("text").value.trim();
  if (text && sendPayload({ k: "text", text }, { text })) { $("text").value = ""; $("msgs").scrollTop = $("msgs").scrollHeight; }
  $("text").focus();
};
$("text").onkeydown = (e) => { if (e.key === "Enter" && !e.shiftKey && !e.isComposing && matchMedia("(pointer: fine)").matches) { e.preventDefault(); $("write").requestSubmit(); } };
const closeWifi = () => { $("wifiForm").reset(); $("wifiForm").hidden = true; };
$("wifi").onclick = () => { if ($("wifiForm").hidden) { $("wifiForm").hidden = false; $("wfName").focus(); } else closeWifi(); };
$("wfCancel").onclick = closeWifi;
$("wifiForm").onsubmit = (e) => {
  e.preventDefault();
  if (current === "room") return closeWifi();
  const ssid = $("wfName").value.trim(), pass = $("wfPass").value, n = bytes(pass);
  const wifi = { ssid, pass, sec: pass ? "wpa" : "open" };
  if (!goodWifi(wifi)) return warn(t("Write the network name. It can hold up to 32 letters, fewer in some languages."));
  if (pass && (n < 8 || n > 64)) return warn(t("A Wi-Fi password has at least 8 characters."));
  if (sendPayload({ k: "wifi", ...wifi }, { wifi })) { warn(""); closeWifi(); $("msgs").scrollTop = $("msgs").scrollHeight; }
};
$("attach").onclick = () => $("file").click();
$("file").onchange = () => { const f = $("file").files[0]; $("file").value = ""; if (f) sendFile(f); };
// The account text holds the private keys. A browser keeps them per address, so this is how a person stays the same at another one.
$("moveShow").onclick = () => {
  const box = $("moveOut");
  box.hidden = !box.hidden;
  box.value = box.hidden ? "" : "LDC-ACCOUNT-" + btoa(JSON.stringify({ sign: me.sign, name: encodeURIComponent(me.name), ts: me.ts, keys: me.keys, accepted: Object.keys(accepted).slice(0, 300), barred: Object.fromEntries(Object.entries(barred).slice(0, 300)) }));
  if (!box.hidden) { box.select(); save("saved", true); $("saveNote").hidden = true; }
};
$("saveNow").onclick = () => { $("moveBox").open = true; if ($("moveOut").hidden) $("moveShow").click(); $("moveOut").scrollIntoView(); };
$("saveLater").onclick = () => { $("saveNote").hidden = true; save("saved", true); };
$("moveGo").onclick = () => {
  let a = null, ok = [], no = [];
  try {
    const raw = JSON.parse(atob($("moveIn").value.replace(/\s/g, "").replace(/^LDC-ACCOUNT-/, "")));
    const hex = (s) => typeof s === "string" && /^[0-9a-f]{64}$/.test(s);
    const keys = raw.keys.filter((k) => hex(k.seed) && Number.isFinite(k.since)).map((k) => ({ seed: k.seed, since: k.since, ...(Number.isFinite(k.until) ? { until: k.until } : {}) }));
    if (hex(raw.sign) && keys.length && Number.isFinite(raw.ts)) a = { sign: raw.sign, name: decodeURIComponent(raw.name).slice(0, 40), ts: raw.ts, keys };
    ok = (raw.accepted || []).filter(hex); no = Object.entries(raw.barred || {}).filter(([k, v]) => hex(k) && (v === "refused" || v === "blocked"));
  } catch { /* told below */ }
  if (!a) { $("joinErr").textContent = t("This is not a complete account text. Copy all of it."); return; }
  if (me && me.sign !== a.sign && !confirm(t("Replace the account on this page? Its messages here will be erased."))) return;
  if (me && me.sign !== a.sign) { msgs = []; keep(); help = {}; saveHelp(); accepted = {}; barred = {}; requests = {}; saveRequests(); }
  ok.forEach((id) => { accepted[id] = 1; }); no.forEach(([id, how]) => { barred[id] = how; });
  save("accepted", accepted); save("barred", barred);
  me = a; save("me", me); $("name").value = me.name; $("moveIn").value = "";
  $("go").click();
};
$("back").onclick = () => { if (current === "help" && view.at !== "list") helpBack(); else $("chat").classList.remove("open"); };
$("find").oninput = drawPeople;
$("who").value = who;
$("who").onchange = () => { who = $("who").value; save("who", who); };
$("hidden").checked = hidden;
function setHidden(on) {
  if (on && !confirm(t("Turn on hidden mode? Others will not find you in the member list, and you will look away to people who know you. People you write to see your name. The owner of the server still sees you in the member list and in its records, and servers see who you write to."))) { $("hidden").checked = false; return; }
  hidden = $("hidden").checked = on;
  save("hidden", hidden);
  if (ready) tell({ t: "hide", on });
  if (on) helpHidden();
  draw();
}
$("hidden").onchange = () => setHidden($("hidden").checked);
$("showMe").onclick = () => setHidden(false);
$("verify").onclick = () => {
  const c = cards.get(current), s = $("safety");
  s.hidden = !s.hidden;
  s.textContent = c ? t("Safety number: {0}. Compare it face to face with the number on {1}'s device. If they match, no one is impersonating them.", ltr(LDC.safetyNumber(LDC.signPub(LDC.unhex(me.sign)), LDC.unb64(c.signKey))), c.name) : explain("unknown_recipient");
};
$("block").onclick = () => {
  if (!confirm(t("Block {0}? You will no longer see what they write, here or in the public room. They are not told. You can undo it under “Who can reach me”.", nameOf(current)))) return;
  bar(current, "blocked");
  current = "room"; $("chat").classList.remove("open"); draw();
};
document.addEventListener("visibilitychange", () => { if (!document.hidden) { delete unread[current]; if (me) drawPeople(); } });

if (me) $("name").value = me.name;
dropOldClips();
oldRequests();
function start() { if (me && load("joined", false)) $("go").click(); } // called once the other files are here
fetch("/app.apk", { method: "HEAD" }).then((r) => { $("apk").hidden = !r.ok; }).catch(() => {});
