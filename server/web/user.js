"use strict";
// The page of a person on this computer. It only shows what the program keeps and passes on what is pressed:
// keys and messages are never stored in the browser.
const $ = (id) => document.getElementById(id);
const PATHS = { radar: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="4.5"/><circle cx="12" cy="12" r=".6"/>', phone: '<path d="M5 4h4l2 5-3 2a12 12 0 0 0 5 5l2-3 5 2v4a1.500 1.500 0 0 1-1.500 1.500A16 16 0 0 1 3.500 5.500 1.500 1.500 0 0 1 5 4z"/>', cam: '<rect x="3" y="6" width="12" height="12" rx="2"/><path d="M15 11l6-4v10l-6-4"/>', mic: '<rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3"/>', chats: '<path d="M4 5h16v11H9l-5 4z"/>', help: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="4"/><path d="M5.6 5.6l3.6 3.6M14.8 14.8l3.6 3.6M18.4 5.6l-3.6 3.6M9.2 14.8l-3.6 3.6"/>', ways: '<path d="M4 7h9M17 7h3M4 17h3M11 17h9"/><circle cx="15" cy="7" r="2"/><circle cx="9" cy="17" r="2"/>', account: '<circle cx="12" cy="8" r="4"/><path d="M4 21c1-5 4-7 8-7s7 2 8 7"/>', stop: '<path d="M12 3v9"/><path d="M6.5 6.5a8 8 0 1 0 11 0"/>', clip: '<path d="M20 11l-8.500 8.500a5 5 0 0 1-7-7L13 4a3.300 3.300 0 0 1 4.700 4.700L9.500 17a1.600 1.600 0 0 1-2.300-2.300L14.500 7.500"/>', home: '<path d="M4 11l8-7 8 7v9H4z"/><path d="M10 20v-6h4v6"/>', both: '<path d="M3 11l6-5 6 5v8H3z"/><path d="M18 8a6 6 0 0 1 0 8M20.500 5.500a10 10 0 0 1 0 13"/>', key: '<circle cx="8" cy="15" r="4"/><path d="M11 12l9-9M16 7l3 3"/>', plus: '<path d="M12 5v14M5 12h14"/>', room: '<path d="M4 20v-7l4-3 4 3v7M12 13l4-3 4 3v7M2 20h20"/>', pc: '<rect x="3" y="4" width="18" height="12" rx="2"/><path d="M9 20h6M12 16v4"/>' };

// h builds markup. Everything put into it is escaped unless h or raw made it.
class Safe { constructor(s) { this.s = s; } toString() { return this.s; } }
const raw = (s) => new Safe(s);
const esc = (v) => v instanceof Safe ? v.s : Array.isArray(v) ? v.map(esc).join("") : v === null || v === undefined || v === false ? "" : String(v).replace(/[&<>"']/g, (c) => "&#" + c.charCodeAt(0) + ";");
const h = (s, ...v) => new Safe(s.reduce((a, x, i) => a + x + (i < v.length ? esc(v[i]) : ""), ""));
const put = (e, x) => { e.innerHTML = esc(x); };
const icon = (n) => raw(`<svg class="i" viewBox="0 0 24 24" aria-hidden="true">${PATHS[n]}</svg>`);
const needIcon = (c) => raw(NEED.icon(NEED.path[c] ? c : "general").outerHTML);
const iso = (s) => "\u2068" + s + "\u2069"; // a name cannot turn the words around it
const letter = (s) => [...(s || "?").trim()][0] || "?";
const nameOf = (id, name) => name || t("Person {0}", id.slice(0, 6));
const when = (at) => { const d = new Date(at), same = d.toDateString() === new Date().toDateString(); return d.toLocaleString(LANG, same ? { hour: "numeric", minute: "2-digit" } : { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" }); };
const ago = (at) => { const m = Math.max(0, Math.round((Date.now() - at) / 60000)); return m < 1 ? t("now") : m < 90 ? tn(m, "{0} min ago", "{0} min ago") : m < 2880 ? tn(Math.round(m / 60), "{0} h ago", "{0} h ago") : tn(Math.round(m / 1440), "{0} day ago", "{0} days ago"); };
const size = (n) => n > 1048576 ? t("{0} MB", (n / 1048576).toFixed(1)) : t("{0} KB", Math.max(1, Math.ceil(n / 1024)));

const ERR = {
  bad_code: t("The join code is wrong."), join_closed: t("The server owner has closed joining."), blocked: t("The owner of this server has blocked you."), rate_limited: t("Too many attempts. Wait a minute, then try again."),
  server_full: t("The server is full."), replaced: t("Your account was opened on another device with the recovery code or the account text, and only one of the two can be connected. To use both, link them in “My account”."), bad_card: t("This name is not accepted. Change it and try again."), bad_name: t("This name is not accepted. Change it and try again."),
  old_login: t("This server is too old to connect to safely. Update it."), bad_version: t("This program and the server do not fit together. Update both."), other_server: t("Another server answers at this address."), old_server: t("This server is too old for hidden mode, so you are not connected to it."),
  unknown_recipient: t("This person is not known on the network right now."), not_online: t("This person is not known on the network right now."), queue_full: t("This person has too many messages waiting. Try later."), too_long: t("The message is too long. Split it."),
  bad_time: t("Your device clock is wrong. Set it, then try again."), expired: t("The message expired before it was sent."), too_large: t("The file is larger than 25 MB."), storage_full: t("File storage is full, or you reached your daily limit."),
  upload: t("The upload did not finish. Try again."), no_file: t("File not available now. Try again"), bad_file: t("File not available now. Try again"), no_server_now: t("Not connected to a server right now."), hidden: t("In hidden mode nothing is written in public. Turn it off in “My account”."),
  bad_address: t("This is not an address. Copy it as the server shows it, such as 192.168.1.20:7480."), away: t("Nothing answers there. Check the address, and that both computers are on the same network."), no_server: t("There is no Lockdown Chat server at this address."),
  other_cert: t("The number has changed since it was shown. Someone may be impersonating the server. Ask its owner."), blocked_by_me: t("You blocked this person. Undo it first."), open_need: t("Your open help request still shows your name and place to everyone. Finish it first."),
  exists: t("There is already an account here."), wrong_pin: t("This is wrong."), pin_short: t("At least 6 digits."), word_short: t("At least 8 characters."), pin_easy: t("This is too easy to guess."), wait: t("Too many wrong attempts. Wait a little."), wrong_code: t("The recovery code is not right. Check every letter."), code_first: t("Write the recovery code first, then tick the box."),
  bio_failed: t("The system did not confirm it. Try again."), server_has_it: t("The server on this computer controls this. Open its page."), bad_ssid: t("The network name is empty or not accepted."), bad_password: t("This password is not accepted. Use 8 to 63 English letters or digits."), enterprise: t("This network needs special settings. Connect to it from the system settings, and it will then show here."),
  not_connected: t("The computer did not connect. Check the password, and that the network is near."), no_wifi: t("This computer has no working Wi-Fi."), wifi_off: t("Wi-Fi is off on this computer."), location: t("Windows hides nearby networks until you allow location for desktop apps."), unsupported: t("This system does not allow that."), denied: t("The system refused. Do it from the system settings."),
};
Object.assign(ERR, { not_update: t("This is not a Lockdown Chat update file, or it is damaged."), bad_signature: t("This update was changed or is not from the makers of Lockdown Chat. It was refused."), old_update: t("This computer already has this version or a newer one."), other_edition: t("This update is for another edition of Lockdown Chat."),
  no_program: t("This update has nothing for this kind of computer."), does_not_run: t("The new version does not run on this computer. The present one stays."), update_failed: t("The update did not work. The present version stays.") });
Object.assign(ERR, LINK_ERR, { no_mic_allowed: t("The browser does not let this page use the microphone. Allow it next to the address, then try again."), no_mic: t("No microphone was found on this computer."), mic_busy: t("Another program is using the microphone."), no_record: t("This browser cannot record. Open the page in Chrome or Edge.") });
const explain = (code) => ERR[code] || t("That did not work ({0}).", code);

// ---- the program ----
let session = "", cut = false, lockKey = "", S = null, usedAt = 0, gone = false;
try { session = sessionStorage.getItem("ldc_user") || ""; lockKey = sessionStorage.getItem("ldc_key") || ""; } catch { /* locked again after a reload */ }
const keepKey = (k) => { lockKey = k; try { if (k) sessionStorage.setItem("ldc_key", k); else sessionStorage.removeItem("ldc_key"); } catch { /* as above */ } };
for (const k of ["pointerdown", "keydown"]) addEventListener(k, () => { usedAt = Date.now(); }, true);

// genuine asks whoever listens there now to prove that it is the program that gave this page its session. After the
// program ended, that could be somebody else on this computer. It gives null when nobody answers.
const hex = (b) => [...new Uint8Array(b)].map((x) => x.toString(16).padStart(2, "0")).join("");
async function genuine() {
  const n = hex(crypto.getRandomValues(new Uint8Array(32))), e = new TextEncoder();
  let list;
  try { list = await (await fetch("/u/alive?n=" + n, { cache: "no-store" })).json(); } catch (x) { return x instanceof SyntaxError ? false : null; }
  const key = await crypto.subtle.importKey("raw", e.encode(hex(await crypto.subtle.digest("SHA-256", e.encode(session)))), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const ok = Array.isArray(list) && list.includes(hex(await crypto.subtle.sign("HMAC", key, e.encode("LDC1-alive\n" + n))));
  if (ok) cut = false;
  return ok;
}
async function check() {
  if (!cut) return;
  const ok = await genuine();
  if (ok) return;
  if (ok === null) away(); else noSession();
  throw new Refused("program");
}

class Refused extends Error { constructor(code) { super(code); this.code = code; } }
async function call(path, body, more = {}) {
  await check();
  const used = Date.now() - usedAt < 10000;
  let r;
  try { r = await fetch(path, { method: "POST", body, ...more, headers: { "X-LDC-User": session || "new", "X-LDC-Key": lockKey, "X-LDC-Admin": "1", ...(used && { "X-LDC-Used": "1" }), ...more.headers } }); } catch { cut = true; away(); throw new Refused("program"); }
  if (r.ok) return r;
  const code = (await r.text()).trim();
  if (r.status === 403 && code === "session") { noSession(); throw new Refused("session"); }
  if (r.status === 401) { showLock(); throw new Refused("locked"); }
  throw new Refused(code);
}
const api = async (action, body = {}) => (await call("/u/api/" + action, JSON.stringify(body))).json();
const quiet = ["session", "locked", "program", "cancelled"];
async function act(action, body) { // true when it worked; what went wrong is said on the page
  try { await api(action, body); return true; } catch (e) { fail(e); return false; }
}
const fail = (e) => { if (!(e instanceof Refused)) throw e; if (!quiet.includes(e.code)) toast(explain(e.code)); };
let toastTimer = 0;
function toast(text) { $("toast").textContent = text; $("toast").hidden = false; clearTimeout(toastTimer); toastTimer = setTimeout(() => { $("toast").hidden = true; }, 7000); }

function step(title, body) {
  $("app").hidden = true; $("first").hidden = false; $("fh").textContent = title; put($("step"), body); $("step").append($("foot").firstElementChild.cloneNode(true)); $("first").scrollTop = 0;
}
function noSession() { gone = true; closeAsk(); step(t("Open the program again"), h`<p class="mid">${t("This page opens only from the program itself, so that nobody else on this computer can read your messages. Double-click Lockdown Chat, and a new page opens.")}</p>`); }
let awayTimer = 0;
function away() {
  if (gone || awayTimer) return;
  closeAsk();
  step(t("The program is not running"), h`<p class="mid">${t("Open Lockdown Chat on this computer. This page comes back by itself.")}</p>`);
  awayTimer = setInterval(async () => { const ok = await genuine(); if (ok === null || !awayTimer) return; clearInterval(awayTimer); awayTimer = 0; if (ok) begin(); else noSession(); }, 2000);
}

// ---- what arrives ----
let ws = null;
function listen() {
  if (ws) { ws.onclose = null; ws.close(); }
  const mine = ws = new WebSocket(`ws://${location.host}/u/events`);
  mine.onopen = () => mine.send(JSON.stringify({ session, key: lockKey }));
  mine.onmessage = (e) => { for (const x of JSON.parse(e.data)) news(x); };
  mine.onclose = () => {
    if (mine !== ws || gone) return;
    cut = true;
    setTimeout(async () => { if (mine !== ws || gone || awayTimer) return; try { await check(); } catch { return; } listen(); refresh(); }, 1500);
  };
}
const due = new Set();
let dueTimer = 0;
function news(x) {
  const [kind, ...rest] = x.split(":"), key = rest.join(":");
  if (kind === "alarm") { if (key) showAlarm(key); else { beep(2); notify(t("Help request"), t("Open the page to read it.")); } }
  if (kind === "ring" && lockShown) { beep(2); toast(t("Someone is calling. Unlock the page to answer.")); notify(t("Someone is calling"), t("Unlock the page to answer.")); }
  if (kind === "quiet") showAlarm(key, true);
  if (kind === "offer") { beep(1); notify(t("You have an offer of help"), ""); }
  due.add(kind);
  clearTimeout(dueTimer); dueTimer = setTimeout(refresh, 60);
}
let busy = false, again = false;
async function refresh() {
  if (gone || busy) { again = busy; return; }
  busy = true;
  try {
    const before = S && S.unread;
    S = await api("state");
    Call.see(S.call || null);
    if (S.account && before && total(S.unread) > total(before) && document.hidden) { beep(1); notify(t("New message"), ""); }
    const kinds = new Set(due); due.clear();
    await draw(kinds);
  } catch (e) { if (!(e instanceof Refused)) throw e; } finally { busy = false; }
  if (again) { again = false; refresh(); }
}
const total = (o) => Object.values(o || {}).reduce((a, b) => a + b, 0);

// ---- first run ----
let firstAt = "";
async function first() {
  if (!S.account) return chooseAccount();
}
function chooseAccount() {
  firstAt = "account";
  step(t("Do you have an account in Lockdown Chat?"), h`<div class="pick">
<button id="new">${icon("plus")}<b>${t("No, I am new")}</b><span>${t("This computer is enough: no phone, no number and no email.")}</span></button>
<button id="rec">${icon("key")}<b>${t("Yes, bring it back here")}</b><span>${t("With the recovery code, or with the account text of the browser page.")}</span></button>
<button id="lnk">${icon("pc")}<b>${t("Yes, on another device")}</b><span>${t("Link the two, with the same name and messages here and there. A phone can be linked when its app offers it.")}</span></button></div>
${S.wiped ? h`<p class="top note w">${t("This computer was removed from its account, and the messages here were erased.")}</p>` : ""}`);
  $("lnk").onclick = async () => { if (await act("make.link")) enter("join"); };
  $("new").onclick = () => {
    firstAt = "name";
    step(t("What is your name?"), h`<form class="stack narrow" id="nf"><label for="nm">${t("The name that people see")}</label><input type="text" id="nm" maxlength="40" autocomplete="nickname"><small>${t("Those near you who have the app see it, also on the same network and by Bluetooth. Hidden mode in “My account” stops that.")}</small><small>${t("Someone else may use the same name. The safety number tells for sure whom you are writing to.")}</small><button class="main">${t("Start")}</button><button type="button" class="txt" id="bk">${t("Back")}</button></form>`);
    $("nm").focus(); $("bk").onclick = chooseAccount;
    $("nf").onsubmit = async (e) => { e.preventDefault(); if (await act("make", { name: $("nm").value })) enter("join"); };
  };
  $("rec").onclick = () => {
    firstAt = "restore";
    step(t("Bring back your account"), h`<form class="stack narrow" id="rf"><label for="rc">${t("Recovery code or account text")}</label><textarea id="rc" class="ltr" rows="3" autocomplete="off" spellcheck="false"></textarea><label for="rn">${t("Your name")} <small>${t("empty: the old one returns from the server")}</small></label><input type="text" id="rn" maxlength="40">
<small>${t("With the recovery code you are the same person to everyone again. Old messages and the list of those who may write to you do not come back.")}</small><small>${t("Do not bring it back on two devices. Link the second one instead.")}</small><button class="main">${t("Bring it back")}</button><button type="button" class="txt" id="bk">${t("Back")}</button></form>`);
    $("rc").focus(); $("bk").onclick = chooseAccount;
    $("rf").onsubmit = async (e) => { e.preventDefault(); if (await act("restore", { code: $("rc").value, name: $("rn").value })) enter("join"); };
  };
}
async function enter(at) { firstAt = ""; location.hash = at; S = await api("state"); listen(); draw(new Set()); }

// ---- joining a server ----
let near = [];
async function loadNear() { near = await api("look"); }
const joinCards = () => h`${near.length ? near.map((s) => h`<div class="req"><span class="ic">${icon("home")}</span><div class="grow"><b>${s.name || t("A server without a name")}</b><small>${s.id === S.server.id && S.server.on ? t("Connected") : s.known ? t("You joined it before") : s.join === "code" ? t("On your network. Its owner gives a join code") : s.join === "closed" ? t("On your network. It takes nobody new") : t("On your network")}</small>${s.twin ? h`<small class="bad">${t("Another server that you know has the same name. Compare the number.")}</small>` : ""}</div>${s.id === S.server.id && S.server.on ? "" : h`<button class="main" data-join="${s.id}">${s.known ? t("Connect") : t("Join network")}</button>`}</div>`) : h`<p>${S.stopped || S.off.server ? t("The search is off. Turn it on in “Ways to connect”.") : t("Looking for servers on your network… None has answered yet.")}</p>`}`;
function joinPage() {
  step(t("Servers near you"), h`<div class="stack"><div class="stack" id="srvs">${joinCards()}</div><div class="row"><button id="ad">${t("Type the address of a server")}</button><button class="${S.server.on ? "main" : "txt"}" id="no">${S.server.on ? t("Go on") : t("Go on without a server")}</button></div><small>${t("Without a server you reach people near you by Bluetooth or on the same network. You can join a server at any time.")}</small></div>`);
  $("no").onclick = () => go(S.linking ? "link" : "radar"); if (S.linking) { $("no").textContent = t("Back"); $("no").onclick = () => linkPress("leave"); } $("ad").onclick = typeAddress; $("srvs").onclick = joinClick;
}
const joinClick = (e) => { const b = e.target.closest("[data-join]"); if (b) joinOne(near.find((s) => s.id === b.dataset.join)); };
async function joinOne(s) {
  if (s.known) { if (await act("join", { id: s.id, s: s.check })) toast(t("Connecting…")); return refresh(); }
  await ask(t("Join {0}?", iso(s.name || t("this server"))), h`<p>${t("Compare this number with the one on the server's screen. If they match, it is the right server.")}</p><div class="nums small">${s.check}</div>${s.join === "code" && !S.linking ? h`<label for="jc">${t("Join code")} <small>${t("from the server owner")}</small></label><input type="text" id="jc" class="ltr" autocomplete="off">` : ""}<small>${t("Everyone on its network will see your name.")}</small>`, t("The numbers match, join"),
    () => api("join", { id: s.id, s: s.check, code: $("jc")?.value || "" }));
  refresh();
}
async function typeAddress() {
  let v = null;
  const text = {};
  await ask(t("Address of the server"), h`<label for="ip">${t("As the server's screen shows it, or its whole invitation link")}</label><input type="text" id="ip" class="ltr" autocomplete="off" placeholder="192.168.1.20:7480">`, t("Find it"), async () => { text.t = $("ip").value; v = await api("peek", { text: text.t }); });
  if (!v) return;
  await ask(v.name ? t("Join {0}?", iso(v.name)) : t("Join this server?"), h`<p>${v.sure ? t("The link names one exact server. If you got it from someone you trust, go on.") : t("Compare this number with the one on the server's screen. If they match, it is the right server.")}</p><div class="nums small">${v.check}</div>${v.code || v.known || S.linking ? "" : h`<label for="jc">${t("Join code")} <small>${t("if it asks for one")}</small></label><input type="text" id="jc" class="ltr" autocomplete="off">`}<small>${t("Everyone on its network will see your name.")}</small>`, v.sure ? t("Join") : t("The numbers match, join"),
    () => api("join", { text: text.t, s: v.check, code: $("jc")?.value || "" }));
  refresh();
}
let asked = "";
async function serverQuestions() {
  const s = S.server;
  if (s.ask && asked !== s.id && !$("dlg").open) {
    asked = s.id;
    const ok = await ask(t("This server keeps a record"), h`<p>${tn(s.ask.days, "The owner of this server keeps a record of its members for {0} day: who calls whom, when, for how long, and whether it was voice or video; and for each connection the time, the IP and MAC address, and the device's model, system and app version.", "The owner of this server keeps a record of its members for {0} days: who calls whom, when, for how long, and whether it was voice or video; and for each connection the time, the IP and MAC address, and the device's model, system and app version.")}</p><p>${t("The content of calls and messages is not recorded, and the server cannot read it. Neighbouring servers do not get this record.")}</p>`, t("I agree, go on"), () => api("agree", { id: s.id, v: s.ask.v, days: s.ask.days }), t("Leave"));
    if (!ok) await act("use", {}); else asked = "";
    refresh();
  }
  if (!s.ask) asked = "";
}

// ---- dialog ----
let closeAsk = () => {};
function ask(title, body, yes, then, no) { // gives true once "then" worked
  closeAsk();
  const d = $("dlg");
  put(d, h`<form class="stack" id="df"><h2>${title}</h2>${body}<p class="bad" id="de" role="alert"></p><div class="row"><button class="main">${yes}</button>${then ? h`<button type="button" class="txt" id="dn">${no || t("Cancel")}</button>` : ""}</div></form>`);
  return new Promise((done) => {
    let result = false;
    closeAsk = () => { closeAsk = () => {}; if (d.open) d.close(); done(result); };
    d.onclose = () => { if (!d.open) closeAsk(); }; // it comes late, when the next question may be open already
    if (then) $("dn").onclick = () => closeAsk();
    $("df").onsubmit = async (e) => {
      e.preventDefault();
      const b = d.querySelector("button.main"), me = closeAsk;
      b.disabled = true;
      try { if (then) await then(); result = true; if (me === closeAsk) closeAsk(); } catch (x) { if (!(x instanceof Refused)) throw x; if (!quiet.includes(x.code) && $("de")) $("de").textContent = explain(x.code); } finally { b.disabled = false; }
    };
    d.showModal();
    d.querySelector("input:not([type=radio]),textarea")?.focus();
  });
}

// ---- the frame ----
const PAGES = ["radar", "chats", "help", "ways", "account"];
const go = (v) => { if (location.hash === "#" + v) draw(new Set()); else location.hash = v; };
const place = () => { const [v, ...x] = location.hash.slice(1).split("/"); return [PAGES.includes(v) || v === "join" || v === "link" ? v : "radar", x.join("/")]; };
function connected() {
  if (S.stopped) return t("Stopped");
  if (S.server.on) return t("Connected to {0}", iso(S.server.name));
  const n = S.links.bt + S.links.lan;
  return n ? tn(n, "Linked to {0} device", "Linked to {0} devices") : t("Looking for others");
}
function nav(v) {
  const list = [["radar", t("Radar")], ["chats", t("Chats"), total(S.unread) + S.asks], ["help", t("Help requests"), S.urgent, "r"], ["ways", t("Ways to connect")], ["account", t("My account")]];
  put(document.querySelector("nav"), h`<div class="who"><span class="av">${letter(S.me.name)}</span><div><b>${S.me.name}</b><small>${connected()}</small></div></div>${list.map(([k, n, c, r]) => h`<a href="#${k}" ${v === k ? raw('aria-current="page"') : ""}>${icon(k)}${n}${c ? h`<span class="n ${r}">${c}</span>` : ""}</a>`)}<button id="stop" class="${S.stopped ? "off" : ""}" aria-label="${S.stopped ? t("Turn the connection on") : t("Stop the connection")}">${icon("stop")}<span>${S.stopped ? t("Turn the connection on") : t("Stop the connection")}</span></button>`);
  $("stop").onclick = async () => {
    if (S.stopped) { await act("stop", { on: false }); return refresh(); }
    await ask(t("Stop sending and receiving?"), h`<p>${t("Messages and calls for help and rescue will not reach you. You can still read and write, and what you write waits until you turn it on again.")}</p>`, t("Stop"), () => api("stop", { on: true }));
    refresh();
  };
}
function banner() {
  const s = S.server, out = [];
  if (S.report.crash && !S.call && !S.urgent) out.push(h`<div class="halt"><span class="grow">${t("Lockdown Chat stopped by an error last time.")}</span><button data-do="report">${t("See the report")}</button><button class="txt" data-do="reportlater">${t("Not now")}</button></div>`);
  if (S.old) out.push(h`<div class="halt"><span class="grow">${t("The messages have a program of their own now, Lockdown Chat, in the file lockdown-chat-windows.zip. Extract it and start it once on this computer, and it takes over your account and your messages.")}</span></div>`);
  if (S.report.draft && S.report.server && !S.call && !S.urgent) out.push(h`<div class="halt"><span class="grow">${t("Your saved report can be sent now.")}</span><button data-do="report">${t("See the report")}</button></div>`);
  if (S.newer) out.push(h`<div class="halt"><span class="grow">${t("A new version is on this computer.")}</span><button data-do="restart">${t("Start it now")}</button></div>`);
  const up = S.update || {};
  if (up.version && !S.newer) out.push(h`<div class="halt"><span class="grow">${up.failed === up.version ? t("Version {0} did not start on this computer, so the earlier version was put back.", up.failed) : t("Version {0} is ready to install. This computer runs {1}.", up.version, S.version)}</span><button data-do="update" ${up.busy ? "disabled" : ""}>${up.busy ? t("Updating…") : up.failed === up.version ? t("Try again") : t("Update")}</button></div>`);
  if (S.stopped) out.push(h`<div class="halt">${t("Sending and receiving are stopped. What you write waits.")}</div>`);
  else if (s.id && !s.on && s.err && s.err !== "away") out.push(h`<div class="halt"><span class="grow">${s.err === "log" ? t("You did not agree to the record that this server keeps, so you are not connected.") : explain(s.err)}</span><button data-do="retry">${s.err === "replaced" ? t("Use it here") : t("Try again")}</button></div>`);
  out.push(...mergeNotice(), ...devicesNotice());
  if (!S.me.saved && S.devices.primary) out.push(h`<div class="halt"><span class="grow">${t("Save your recovery code. Without it, your account is lost with this computer.")}</span><button data-do="code">${t("Show the code")}</button></div>`);
  if (S.me.noName) out.push(h`<div class="halt"><span class="grow">${t("Your old name has not come back yet. People see “{0}”.", S.me.name)}</span><button data-do="name">${t("Write your name")}</button></div>`);
  return out;
}
let shownPage = "", listening = false;
async function draw(kinds) {
  if (gone) return;
  if (!S.account) { if (!firstAt) await first(); return; }
  if (!listening) { listening = true; listen(); }
  const [v, x] = place();
  if (S.devices.removed || S.server.err === "device_removed") { shownPage = "removed"; return removedPage(); }
  if (S.linking && S.server.id && v !== "join") { shownPage = "link"; return linkDraw(step); }
  if (S.linking && v !== "join") return go("join");
  if (v === "join") { await loadNear(); if (shownPage !== "join" || !$("srvs")) joinPage(); else { put($("srvs"), joinCards()); if (S.server.on) { go("radar"); return; } if (S.linking && S.server.id) { go("link"); return; } } shownPage = "join"; return serverQuestions(); }
  $("first").hidden = true; $("app").hidden = false;
  const focus = document.activeElement?.id || document.activeElement?.dataset?.f;
  nav(v);
  await VIEWS[v](x, shownPage !== v + "/" + x, kinds);
  shownPage = v + "/" + x;
  if (focus && document.activeElement === document.body) (document.getElementById(focus) || document.querySelector(`[data-f="${CSS.escape(focus)}"]`))?.focus({ preventScroll: true });
  serverQuestions();
}
const inPage = (body) => { const m = $("main"), top = m.scrollTop; put(m, h`${banner()}${body}`); m.scrollTop = shownPage.split("/")[0] === place()[0] ? top : 0; };

// ---- radar ----
let radar = null, sel = "";
const bars = (n) => n ? h`<span class="sig" role="img" aria-label="${t("Signal {0} of 4", n)}">${[1, 2, 3, 4].map((i) => h`<i class="s${i} ${i <= n ? "on" : ""}"></i>`)}</span>` : "";
const fromRSSI = (r) => r > -55 ? 4 : r > -67 ? 3 : r > -80 ? 2 : 1;
const wayWords = (w) => w === "bt" ? t("Bluetooth") : t("the same network");
function blips() {
  const list = [];
  for (const p of radar.near) list.push({ key: "p" + p.id, id: p.id, n: nameOf(p.id, p.name), k: "app", s: p.rssi ? fromRSSI(p.rssi) : 0, r: p.rssi ? 5 - fromRSSI(p.rssi) : 1.6, d: t("Uses the app. Linked by {0}", p.near.map(wayWords).join(t(", "))), can: t("You can write now, also without a server.") });
  for (const s of radar.servers) list.push({ key: "s" + s.id, srv: s, n: s.name || t("A server without a name"), k: "srv", s: 0, r: 1.3, d: s.id === S.server.id && S.server.on ? t("A server. You are connected to it") : t("A server on your network"), can: t("It delivers your messages to everyone on its network, and files go through it.") });
  for (const w of radar.wifi) { const n = Math.max(1, Math.ceil(w.signal / 25)); list.push({ key: "w" + w.ssid, wifi: w, n: w.ssid, k: "wifi", s: n, r: 5 - n, d: w.on ? t("Wi-Fi network. This computer is on it") : t("Wi-Fi network") }); }
  for (const b of radar.devices) { const n = fromRSSI(b.rssi); list.push({ key: "b" + b.key, n: b.name || t("Device without a name"), k: "bt", app: b.app, s: n, r: 5 - n, d: b.app ? t("Has the app. Not linked yet") : t("Bluetooth device without the app") }); }
  return list;
}
const spin = (s) => { let x = 7; for (const c of s) x = (x * 31 + c.codePointAt(0)) % 9973; return x / 9973 * Math.PI * 2; };
function mark(p, x, y) {
  if (p.k === "srv") return raw(`<rect class="sh" x="${x - 20}" y="${y - 20}" width="40" height="40" rx="9" fill="#fff"/><path d="M${x - 9} ${y + 9}v-10l9-8 9 8v10z" fill="#0B65A0"/>`);
  if (p.k === "app") return h`<rect class="sh" x="${x - 17}" y="${y - 17}" width="34" height="34" rx="6" fill="#BDB8FF" transform="rotate(45 ${x} ${y})"/><text class="in" x="${x}" y="${y + 6}">${letter(p.n)}</text>`;
  return p.k === "wifi" ? raw(`<circle class="sh" cx="${x}" cy="${y}" r="9" fill="#0A4C7C" stroke="#5FE0CF" stroke-width="2.500"/>`) : raw(`<rect class="sh" x="${x - 7}" y="${y - 7}" width="14" height="14" fill="${p.app ? "#BDB8FF" : "#0A4C7C"}" stroke="#BDB8FF" stroke-width="2.500" transform="rotate(45 ${x} ${y})"/>`);
}
const mini = (p) => raw(`<svg class="mini" width="28" height="28" viewBox="0 0 28 28" aria-hidden="true">${p.k === "srv" ? '<rect class="srv" x="3" y="3" width="22" height="22" rx="6"/><path class="srvi" d="M9 20v-6l5-5 5 5v6z"/>' : p.k === "wifi" ? '<circle class="wf" cx="14" cy="14" r="8" fill="none" stroke-width="2.500"/>' : `<rect class="bt ${p.k === "app" || p.app ? "app" : ""}" x="7" y="7" width="14" height="14" fill="none" transform="rotate(45 14 14)" stroke-width="2.500"/>`}</svg>`);
const STARS = (() => { let s = "", z = 5; for (let i = 0; i < 46; i++) { z = (z * 48271) % 2147483647; const a = z % 628 / 100, q = 236 + z % 90; s += `<circle cx="${(300 + q * 1.25 * Math.cos(a)).toFixed()}" cy="${(260 + q * Math.sin(a)).toFixed()}" r="${1 + z % 2 * 0.6}" fill="#fff" opacity=".45"/>`; } return raw(s); })();
let radarTimer = 0;
async function radarView() {
  radar = await api("radar");
  const all = blips(), used = [], p = all.find((q) => q.key === sel);
  const spots = all.slice(0, 40).map((q) => {
    let a = spin(q.key), x, y;
    const r = 92 + (q.r - 1) * 42;
    for (let i = 0; i < 24; i++, a += 0.45) { x = Math.round(300 + r * 1.05 * Math.cos(a)); y = Math.round(255 + r * Math.sin(a)); if (!used.some(([u, v]) => Math.abs(u - x) < 78 && Math.abs(v - y) < 46)) break; }
    used.push([x, y]);
    return [q, x, y];
  });
  const short = (s) => [...s].length > 16 ? [...s].slice(0, 15).join("") + "…" : s;
  const via = S.stopped ? t("Your messages reach nobody now.") : S.server.on ? t("Connected to {0}. Your messages reach everyone on its network.", iso(S.server.name)) : S.links.bt + S.links.lan ? t("No server. Your messages reach the linked devices, and travel on with them.") : t("Nobody is reachable yet. What you write is sent as soon as someone is.");
  const noWifi = !S.stopped && !S.off.wifi && radar.wifiErr;
  inPage(h`<div class="radar"><section class="field"><div class="cap"><div><h1>${t("Radar")}</h1><small>${S.stopped ? t("The search is stopped") : t("Searching now. Signals near you: {0}", all.length)}</small></div><small>${t("Closer to the middle is a stronger signal. The position does not show the direction.")}</small></div>
<svg class="r" viewBox="0 0 600 520" role="group" aria-label="${t("Radar of the devices near you")}">${STARS}${[85, 155, 225].map((r) => raw(`<circle cx="300" cy="260" r="${r}" fill="none" stroke="#7CCBFF" stroke-opacity=".38"/>`))}${S.stopped ? "" : raw('<circle class="pulse" cx="300" cy="260" r="225" fill="none" stroke="#7CCBFF" stroke-width="2"/>')}<circle cx="300" cy="260" r="25" fill="#7CCBFF"/><path d="M289 251h22v14h-22zM295 270h10" fill="none" stroke="#04192B" stroke-width="2.500"/>
${spots.map(([q, x, y]) => h`<g class="p ${sel === q.key ? "sel" : ""}" data-p="${q.key}" data-f="g${q.key}" tabindex="0" role="button" aria-label="${q.n}">${mark(q, x, y)}<text x="${x}" y="${y + (q.k === "app" || q.k === "srv" ? 42 : 27)}">${short(q.n)}</text></g>`)}</svg><div class="via">${icon(S.server.on ? "home" : "radar")}<span class="grow">${via}</span>${S.server.on || S.stopped ? "" : h`<button data-do="servers">${t("Find a server")}</button>`}</div></section>
<aside class="list">${p ? h`<div class="info"><div class="row">${mini(p)}<h2 class="grow">${p.n}</h2>${bars(p.s)}</div><p>${p.d}. ${p.can || ""}</p><div class="row">${p.id ? h`<button class="main" data-chat="${p.id}">${t("Write")}</button>` : p.srv && !(p.srv.id === S.server.id && S.server.on) ? h`<button class="main" data-server="${p.srv.id}">${p.srv.known ? t("Connect") : t("Join network")}</button>` : p.wifi && !p.wifi.on && S.can.join && !S.beside ? h`<button data-net="${p.wifi.ssid}">${t("Connect this computer to it")}</button>` : ""}</div></div>` : ""}
<h2>${t("Near you")}</h2>${noWifi ? h`<div class="info"><p>${t("Wi-Fi networks:")} ${explain(noWifi)}</p>${noWifi === "location" ? h`<button data-set="location">${t("Open the location setting in Windows")}</button>` : ""}</div>` : ""}${all.length ? all.map((q) => h`<button class="it ${sel === q.key ? "sel" : ""}" data-p="${q.key}" data-f="l${q.key}">${mini(q)}<span class="grow"><b>${q.n}</b><small>${q.d}</small></span>${bars(q.s)}</button>`) : h`<p class="pad">${t("Nothing yet.")}</p>`}
${radar.far.length ? h`<h2>${t("On the network, through the server")}</h2>${radar.far.map((q) => h`<button class="it" data-chat="${q.id}" data-f="f${q.id}"><span class="av">${letter(q.name)}</span><span class="grow"><b>${q.name}</b><small>${q.on ? t("Here now. The strength of the signal is not known") : t("On a neighbour's server")}</small></span></button>`)}` : ""}</aside></div>`);
  clearTimeout(radarTimer); radarTimer = setTimeout(() => { if (place()[0] === "radar" && !document.hidden) refresh(); }, 4000);
}
async function joinWifi(ssid) {
  const w = radar.wifi.find((x) => x.ssid === ssid);
  if (!w) return;
  const pass = !w.known && (w.sec === "psk" || w.sec === "sae");
  if (await ask(t("Connect this computer to {0}?", iso(ssid)), h`<p>${t("If it is on another Wi-Fi network, it leaves it.")}</p>${pass ? h`<label for="wp">${t("Password")}</label><input type="text" id="wp" class="ltr" autocomplete="off">` : ""}`, t("Connect"), () => api("wifi.join", { dev: w.dev, ssid, sec: w.sec, pass: $("wp")?.value || "", on: w.known }))) toast(t("The computer is connected to {0}.", iso(ssid)));
}

// ---- chats ----
let P = { people: [], asks: [], room: null }, C = null, find = "", drafts = {};
const media = new Map(); // seq -> what was opened
const STATE = { wait: t("Waiting for a way"), near: t("With a device near you"), stored: t("Stored on the server"), got: t("Received"), fail: t("Not sent") };
const VIA = { bt: t("by Bluetooth"), lan: t("on the same network"), device: t("from a linked device"), server: "" };
const lastLine = (m) => !m ? t("No messages yet.") : m.need ? t("Help request") : m.text || (m.file ? m.file.name : m.voice ? t("Voice message") : m.wifi ? t("A Wi-Fi password") : m.kind === "missed" || m.kind === "call" ? callLine(m) : m.kind === "joined" ? t("Joined two accounts") : t("Message"));
const here = (p) => p.near?.length || p.on || p.area;
function people() {
  const q = find.trim().toLowerCase(), dup = {};
  for (const p of P.people) dup[p.name] = (dup[p.name] || 0) + 1;
  const list = P.people.filter((p) => p.bar !== "blocked" && !P.asks.some((a) => a.id === p.id) && (!q || nameOf(p.id, p.name).toLowerCase().includes(q))).sort((a, b) => (b.last?.at || 0) - (a.last?.at || 0) || !!here(b) - !!here(a) || (a.name || "").localeCompare(b.name || "", LANG));
  const now = place()[1];
  return h`<button class="it ${now === "room" ? "sel" : ""}" data-chat="room" data-f="croom"><span class="av">${icon("room")}</span><span class="grow"><b>${t("Public room")}</b><small>${lastLine(P.room)}</small></span>${S.unread.room ? h`<span class="n">${S.unread.room}</span>` : ""}</button>
${P.asks.length || S.dropped ? h`<button class="it ${now === "asks" ? "sel" : ""}" data-chat="asks" data-f="casks"><span class="av">${icon("key")}</span><span class="grow"><b>${t("Message requests")}</b><small>${t("New people who wrote to you")}</small></span><span class="n">${P.asks.length}</span></button>` : ""}
${list.slice(0, 300).map((p) => h`<button class="it ${now === p.id ? "sel" : ""}" data-chat="${p.id}" data-f="c${p.id}"><span class="av">${letter(p.name)}</span><span class="grow"><b><span class="dot ${here(p) ? "on" : ""}"></span>${nameOf(p.id, p.name)}${dup[p.name] > 1 ? ` (${p.id.slice(0, 6)})` : ""}</b><small>${p.last ? lastLine(p.last) : here(p) ? t("Here now") : t("No messages yet.")}</small></span>${p.unread ? h`<span class="n">${p.unread}</span>` : ""}</button>`)}${list.length > 300 ? h`<p class="pad">${t("Showing 300 people. Use search to find others.")}</p>` : ""}`;
}
function body(m, seq) {
  const f = media.get(seq);
  if (m.need) return h`<button class="needline" data-need="${m.need}">${icon("help")}<b>${t("Help request")}</b> ${m.text}</button>`;
  if (m.kind === "broken") return h`<span class="bad">${t("This message could not be opened. Ask for it again.")}</span>`;
  if (m.kind === "joined") return h`<b>${t("{0} joined two accounts into this one.", iso(nameOf(m.from, C.person?.name)))}</b>`;
  if (m.kind === "missed" || m.kind === "call") return callLine(m);
  if (m.kind) return t("This page does not support this kind of message.");
  if (m.wifi) return h`<small>${t("Wi-Fi network name")}</small><b>${m.wifi.ssid}</b><small>${m.wifi.sec === "open" ? t("No password") : t("Wi-Fi password")}</small><b class="ltr">${m.wifi.pass}</b>`;
  if (m.voice) return f ? h`<span data-media="${seq}"></span>` : h`<button data-play="${seq}">${t("Play voice message ({0})", m.ms ? clock(m.ms) : size(m.voice))}</button>`;
  if (m.file) return h`${f ? h`<span data-media="${seq}"></span><a href="${f.url}" download="${m.file.name}">${t("Save {0}", m.file.name)}</a>` : h`<button data-file="${seq}">${t("Open {0} ({1})", m.file.name, size(m.file.size))}</button>`}`;
  return h`<p dir="auto">${m.text}</p>`;
}
function talk() {
  const list = C.list, room = C.id === "room";
  let out = list.map(({ m, seq, name }) => h`<div class="m ${m.mine ? "me" : ""} ${m.st === "wait" ? "wait" : ""}">${room && !m.mine ? h`<small>${nameOf(m.from, name)}</small>` : ""}${body(m, seq)}<small>${when(m.at)}${m.mine && m.st ? " · " + STATE[m.st] + (m.st === "fail" || m.why ? " · " + explain(m.why) : "") : VIA[m.via] ? " · " + VIA[m.via] : ""}</small></div>`);
  if (!list.length) out = h`<p class="mid">${room ? t("No messages yet. What you write here reaches everyone on the network.") : t("No messages yet.")}</p>`;
  else if (!room && list.every(({ m }) => m.mine && m.st !== "got")) out = [out, h`<small>${t("If you are new to this person, they see this as a request. “Received” appears once they accept.")}</small>`];
  return out;
}
function presence(p) {
  if (S.stopped) return t("Sending is stopped");
  if (p.near?.length) return t("Near you, {0} · encrypted", p.near.map(wayWords).join(t(", ")));
  return p.on ? t("Here now · encrypted") : p.area ? t("On a neighbour's server · encrypted") : t("Away · gets your message on return");
}
function drawMsgs(end) {
  const box = $("ms"), at = end || box.scrollHeight - box.scrollTop - box.clientHeight < 90;
  for (const x of box.querySelectorAll("[data-media]")) media.get(+x.dataset.media).keep = x.firstElementChild;
  put(box, talk());
  for (const x of box.querySelectorAll("[data-media]")) x.replaceChildren(media.get(+x.dataset.media).node);
  if (at) box.scrollTop = box.scrollHeight;
}
const playing = () => [...media.values()].some((x) => x.node.paused === false);
async function chatsView(id, fresh) {
  P = await api("people");
  if (!id) { inPage(h`<div class="chat pickn"><aside class="list"><div class="find"><input type="text" id="find" placeholder="${t("Search names")}" aria-label="${t("Search names")}"></div><div id="ppl">${people()}</div></aside><section class="talk"><p class="mid">${t("Choose a conversation.")}</p></section></div>`); return bindFind(); }
  if (id === "asks") { inPage(h`<div class="chat"><aside class="list"><div class="find"><input type="text" id="find" placeholder="${t("Search names")}" aria-label="${t("Search names")}"></div><div id="ppl">${people()}</div></aside><section class="talk"><div class="head"><button class="txt back" data-do="chats" aria-label="${t("Back")}">${icon("chats")}</button><div class="grow"><h2>${t("Message requests")}</h2><small>${t("New people who wrote to you. They are not told what you choose.")}</small></div></div><div class="msgs">${asks()}</div></section></div>`); return bindFind(); }
  const next = await api("chat", { id });
  if (place()[1] !== id) return;
  C = { id, ...next };
  if (S.unread[id] && !document.hidden) { await act("read", { id }); delete S.unread[id]; nav("chats"); P.people.forEach((p) => { if (p.id === id) p.unread = 0; }); }
  const room = id === "room", p = C.person || { id };
  const title = room ? t("Public room") : nameOf(id, p.name), sub = room ? t("Everyone on the network can read this.") : presence(p);
  if (!fresh && $("ms")) { $("ti").textContent = title; $("su").textContent = sub; put($("ppl"), people()); if (!playing()) drawMsgs(); put($("bn"), banner()); return; }
  put($("main"), h`<div id="bn">${banner()}</div><div class="chat"><aside class="list"><div class="find"><input type="text" id="find" placeholder="${t("Search names")}" aria-label="${t("Search names")}"></div><div id="ppl">${people()}</div></aside>
<section class="talk" id="talk"><div class="head"><button class="txt back" data-do="chats" aria-label="${t("Back")}">${icon("chats")}</button><span class="av">${room ? icon("room") : letter(p.name)}</span><div class="grow"><h2 id="ti">${title}</h2><small id="su">${sub}</small></div>${room ? "" : h`<button class="txt" data-do="call">${icon("phone")} ${t("Call")}</button><button class="txt" data-do="video">${icon("cam")} ${t("Video call")}</button><button class="txt" data-do="verify">${t("Verify")}</button><button class="txt" data-do="block">${t("Block")}</button>`}</div>
<div class="msgs" id="ms" tabindex="0" aria-label="${t("Conversation")}"></div>${room && S.me.hidden ? h`<p class="note w">${explain("hidden")}</p>` : h`<form class="write" id="wr"><button type="button" class="txt" id="fl" aria-label="${t("Send a file")}">${icon("clip")}</button><textarea id="tx" rows="1" aria-label="${t("Message text")}" placeholder="${t("Write a message")}"></textarea>${room ? "" : h`<button type="button" class="txt" id="mi" aria-label="${t("Record a voice message")}">${icon("mic")}</button>`}<button class="main">${t("Send")}</button></form><div class="write rec" id="rec" hidden><span class="grow row" role="status"><b class="bad">${t("Recording")}</b><span id="rt" class="ltr">0:00</span><meter id="rl" min="0" max="1" aria-hidden="true"></meter></span><button type="button" class="txt" id="rx">${t("Cancel")}</button><button type="button" class="main" id="rs">${t("Send")}</button></div>`}</section></div>`);
  drawMsgs(true); bindFind();
  if (!$("wr")) return;
  const tx = $("tx");
  tx.value = drafts[id] || "";
  tx.oninput = () => { drafts[id] = tx.value; };
  tx.onkeydown = (e) => { if (e.key === "Enter" && !e.shiftKey && !e.isComposing) { e.preventDefault(); $("wr").requestSubmit(); } };
  $("wr").onsubmit = async (e) => {
    e.preventDefault();
    const text = tx.value.trim();
    if (!text || tx.readOnly) return;
    tx.readOnly = true;
    if (await act("say", { chat: id, text })) { tx.value = drafts[id] = ""; await refresh(); const m = $("ms"); if (m) m.scrollTop = m.scrollHeight; }
    tx.readOnly = false; tx.focus();
  };
  $("fl").onclick = () => { $("pick").value = ""; $("pick").onchange = () => sendFile(id, $("pick").files[0]); $("pick").click(); };
  if ($("mi")) { $("mi").onclick = recStart; $("rx").onclick = recStop; $("rs").onclick = recSend; recView(); }
  const box = $("talk");
  box.ondragover = (e) => { e.preventDefault(); box.classList.add("drop"); };
  box.ondragleave = () => box.classList.remove("drop");
  box.ondrop = (e) => { e.preventDefault(); box.classList.remove("drop"); if (e.dataTransfer.files[0]) sendFile(id, e.dataTransfer.files[0]); };
  tx.focus({ preventScroll: true });
}
function bindFind() { const f = $("find"); f.value = find; f.oninput = () => { find = f.value; put($("ppl"), people()); }; }
// bare draws a picture again, so that nothing hidden in the file goes with it: where it was taken, when, with which device.
async function bare(f) {
  const type = { "image/jpeg": "image/jpeg", "image/png": "image/png", "image/webp": "image/webp" }[f.type];
  if (!type) return null;
  try {
    const p = await createImageBitmap(f), c = document.createElement("canvas");
    c.width = p.width; c.height = p.height;
    c.getContext("2d").drawImage(p, 0, 0);
    p.close();
    const b = await new Promise((ok) => c.toBlob(ok, type, 0.92));
    if (!b) return null;
    const end = "." + b.type.slice(6).replace("jpeg", "jpg");
    return new File([b], b.type === f.type ? f.name : f.name.replace(/\.[^.]*$/, "") + end, { type: b.type });
  } catch { return null; }
}
async function sendFile(chat, f) {
  if (!f) return;
  if (!S.server.on) return toast(t("Files need a server. You are not connected to one right now."));
  if (!f.size) return toast(t("The file is empty."));
  const clean = await bare(f), told = clean ? t("Hidden details in the photo, such as where it was taken, are removed.") : /^(image|video)\//.test(f.type) || /\.(hei[cf]|dng|tiff?|mov|mp4|3gp)$/i.test(f.name) ? t("This file goes as it is. It may hold the place where it was taken.") : "";
  f = clean || f;
  if (f.size > 25 * 1048576 - 16) return toast(explain("too_large"));
  if (!await ask(t("Send this file?"), h`<p><b>${f.name}</b> · ${size(f.size)}</p>${told ? h`<p>${told}</p>` : ""}${chat === "room" ? h`<p>${t("Everyone on the network can read this.")}</p>` : ""}`, t("Send"), () => {})) return;
  toast(t("Uploading the file…"));
  try { await call("/u/file?" + new URLSearchParams({ chat, name: f.name, mime: f.type }), f); $("toast").hidden = true; refresh(); } catch (e) { fail(e); }
}
async function openMedia(seq, b) {
  const m = C.list.find((x) => x.seq === seq)?.m;
  if (!m) return;
  const old = b.textContent;
  b.disabled = true; b.textContent = t("Downloading…");
  try {
    let data = new Uint8Array(await (await call(m.voice ? "/u/api/clip" : "/u/api/file", JSON.stringify({ seq }))).arrayBuffer()), kind = "", type = "application/octet-stream";
    if (m.voice) { const o = Ogg.file(data); if (!o) { b.textContent = t("This sound cannot be played"); return; } data = o.bytes; kind = "audio"; type = "audio/ogg"; }
    else { const x = /^(audio|video)\/(mp4|webm|ogg|mpeg|aac|wav|quicktime|3gpp)$/.exec(m.file.mime); if (x) { kind = x[1]; type = m.file.mime; } else if (/^image\/(png|jpeg|gif|webp)$/.test(m.file.mime)) { kind = "img"; type = m.file.mime; } }
    const url = URL.createObjectURL(new Blob([data], { type })), node = document.createElement(kind || "span");
    if (kind) node.src = url;
    if (kind === "img") node.alt = m.file.name; else if (kind) { node.controls = true; node.onerror = () => node.replaceWith(t("This browser cannot play it. Save it and open it with another app.")); }
    media.set(seq, { url, node });
    drawMsgs();
    if (kind === "audio" || kind === "video") node.play().catch(() => {});
  } catch (e) { b.disabled = false; b.textContent = old; fail(e); }
}
const plainName = (s) => (s || "").normalize("NFKC").replace(/[\p{Cf}\s]/gu, "").toLowerCase();
function asks() {
  const kind = (m) => m.kind === "text" ? m.text : m.kind === "voice" ? t("Voice message ({0})", size(m.size)) : m.kind === "file" ? t("File ({0})", size(m.size)) : m.kind === "wifi" ? t("A Wi-Fi password") : m.kind === "missed" ? t("Missed call") : t("This page does not support this kind of message.");
  return h`${P.asks.map((a) => { const twin = P.people.find((p) => p.ok && p.id !== a.id && a.name && plainName(p.name) === plainName(a.name)); return h`<div class="askcard"><div class="row"><b class="grow">${nameOf(a.id, a.name)}</b><small class="ltr">${a.id.slice(0, 8)}</small></div>${twin ? h`<p class="bad">${t("You already talk to someone called {0}. This is a different person.", iso(twin.name))}</p>` : ""}${a.list.map((m) => h`<p dir="auto">${kind(m)}</p><small>${m.at ? when(m.at) : ""}</small>`)}<div class="row"><button class="main" data-ask="accept" data-id="${a.id}">${t("Accept")}</button><button data-ask="refuse" data-id="${a.id}">${t("Refuse")}</button><button class="del" data-ask="block" data-id="${a.id}">${t("Block")}</button></div></div>`; })}${P.asks.length ? "" : h`<p class="mid">${t("No requests.")}</p>`}${S.dropped ? h`<div class="note row"><span class="grow">${tn(S.dropped, "{0} message from a stranger did not fit and was dropped.", "{0} messages from strangers did not fit and were dropped.")}</span><button data-do="dropped">${t("Got it")}</button></div>` : ""}`;
}

// ---- help requests ----
let N = [], form = null;
const etaText = (n) => n ? tn(n, "There in {0} minute", "There in {0} minutes") : t("I can help");
const copied = (n) => tn(Math.max(n, 1), "Copied to one computer in the neighbourhood", "Copied to {0} computers in the neighbourhood");
function status(q) { // what is known, its colour, and what it means
  const urgent = NEED.urgent(q.c), done = NEED.ended(q.s), offers = q.offers.filter((o) => !o.off).length;
  if (q.mine && q.st === "refused") return [t("This server refused your request"), "w", t("Try another server or the app too.")];
  if (q.mine && q.st === "wait") return [t("Not sent yet. It is saved on this computer"), "w", t("It is sent by itself as soon as there is a way.")];
  if (done) return [t("Finished"), "", t("The place and details are erased here.")];
  if (q.stale) return q.mine ? [t("Do you still need this?"), "w", t("Others now see that there is no news from you.")] : [t("No news since {0}", when(q.at)), "w", t("They did not say it is finished. They may be unable to answer.")];
  if (q.late) return [t("Nobody confirmed that help arrived"), "w", q.mine ? t("Did anyone arrive?") : t("If you can help, do not wait for others.")];
  if (q.s === "helped") return [t("Somebody said they are coming"), "ok", q.mine ? t("The neighbourhood sees this. Your request stays visible until you finish it.") : t("They have not arrived yet. You can still offer help.")];
  if (q.mine) return [offers ? t("You have an offer of help") : q.st === "near" ? t("With a device near you") : copied(q.reach || 1), offers ? "ok" : "", t("We do not know who has read it, and cannot promise that someone comes.")];
  if (q.my?.on) return [t("You offered help"), "ok", q.my.st === "wait" ? t("Your offer is waiting for a way to them.") : q.my.st === "refused" ? t("Your offer was not sent.") : t("The request stays open to others until they confirm.")];
  return [urgent ? t("Nobody confirmed yet") : t("No answer yet"), urgent ? "w" : "", t("If you can help, do not wait for others.")];
}
function reqCard(q) {
  const [text, cls, sub] = status(q), done = NEED.ended(q.s), k = q.key;
  const by = q.mine ? t("Your request") : q.own ? t("Yours, from another device. Change it there") : t("By {0}", iso(nameOf(q.from, q.name)));
  return h`<div class="req open" id="q${k.slice(-16)}">${needIcon(q.c)}<div class="grow"><b>${NEED.title(q.c, q.n)}${q.place ? t(", ") + iso(q.place) : ""}</b>${q.details ? h`<p dir="auto">${q.details}</p>` : ""}${q.g ? h`<small class="ltr">${q.g.split(",").slice(0, 2).join(", ")}</small>` : ""}<small>${by} · ${ago(q.at)}${q.mine || q.own ? "" : q.blocked ? " · " + t("You blocked this person") : q.known ? "" : " · " + t("New on the network")}</small>
<p class="st ${cls}">${text}</p><small>${sub}</small></div><div class="stack s">${done || q.own ? "" : q.mine ? h`${q.again ? h`<button class="main" data-n="open" data-k="${k}" data-f="a${k}">${t("Yes, I still need it")}</button>` : ""}${q.s === "helped" ? h`<button data-n="open" data-k="${k}" data-f="o${k}">${t("Nobody came")}</button>` : ""}<button data-n="done" data-k="${k}" data-f="d${k}">${t("Finish request")}</button>` : h`${q.my?.on ? h`<button data-chat="${q.from}">${t("Message")}</button><button data-n="off" data-k="${k}">${t("I cannot help any more")}</button>` : h`<button class="main" data-n="offer" data-k="${k}" data-f="h${k}">${t("I can help")}</button>`}<button class="txt" data-n="hide" data-k="${k}">${t("Hide")}</button>`}</div>
${q.mine && !done ? q.offers.map((o) => h`<div class="offer"><span class="av">${letter(o.name)}</span><div class="grow"><b>${nameOf(o.id, o.name)}</b><small>${o.off ? t("Cannot help any more") : etaText(o.eta)}${o.known ? "" : " · " + t("New on the network")}</small>${o.text ? h`<p dir="auto">${o.text}</p>` : ""}</div><button data-chat="${o.id}">${t("Message")}</button>${o.off || q.s === "helped" && !q.late ? "" : h`<button class="main" data-n="helped" data-k="${k}" data-e="${o.eta || 30}">${t("They are coming")}</button>`}</div>`) : ""}</div>`;
}
async function helpView() {
  N = await api("needs");
  const live = N.filter((q) => !q.hid && !NEED.ended(q.s)), rank = (q) => NEED.order.indexOf(q.c) + (q.s === "helped" && !q.late ? NEED.urgent(q.c) ? 0.5 : 10 : 0);
  const my = (q) => q.mine || q.own, mine = live.filter(my), others = live.filter((q) => !my(q) && !q.stale).sort((a, b) => rank(a) - rank(b) || b.known - a.known || b.at - a.at), old = live.filter((q) => !my(q) && q.stale), done = N.filter((q) => NEED.ended(q.s) && !q.hid).sort((a, b) => b.at - a.at).slice(0, 30), hid = N.filter((q) => q.hid).length;
  const part = (name, l) => l.length ? h`<section class="stack"><h2>${name}</h2>${l.map(reqCard)}</section>` : "";
  inPage(h`<div class="page"><h1>${t("Help requests")}</h1><section class="stack"><h2>${t("Ask for help")}</h2><div class="cats">${NEED.order.map((c) => h`<button class="${c}" data-c="${c}">${needIcon(c)}${NEED.name[c]}</button>`)}</div><small>${t("If you can call an ambulance or the fire service, call first. The app does not reach them.")}</small></section>
${part(t("Your requests"), mine)}${part(t("Most urgent first"), others)}${live.length ? "" : h`<p>${t("No one is asking for help now.")}</p>`}${part(t("No news"), old)}${part(t("Finished requests"), done)}
${hid ? h`<div><button class="txt" data-do="unhide">${t("Show the requests that I hid ({0})", hid)}</button></div>` : ""}
<section class="stack"><h2>${t("Alarm sounds")}</h2>${NEED.order.map((c) => h`<div class="way">${needIcon(c)}<div class="grow"><b id="z${c}">${NEED.name[c]}</b></div>${sw("quiet", c, !S.quiet[c], "z" + c)}</div>`)}<small>${t("All requests always appear in the list. They ring only while this page is open in the browser, also in the background.")}</small></section></div>`);
}
async function newNeed(c) {
  const many = c !== "help" && c !== "general";
  let n = 1, key = "";
  const p = ask(NEED.name[c], h`<label for="pl">${t("Where? (optional)")}</label><input type="text" id="pl" maxlength="40" placeholder="${t("House number or description")}"><label for="dt">${t("What happened? (optional)")}</label><input type="text" id="dt" maxlength="120" placeholder="${t("A few words")}">${many ? h`<div class="count"><b class="grow">${t("How many people?")}</b><button type="button" id="less" aria-label="${t("Fewer")}">−</button><b id="cn" aria-live="polite">1</b><button type="button" id="more" aria-label="${t("More")}">+</button></div>` : ""}<small>${c === "medical" ? t("Everyone on the network can read the request, the place and your name. Keep private health details for the chat.") : t("Everyone on the network can read the request, the place and your name. It cannot be taken back.")}</small>`, S.me.hidden ? t("Leave hidden mode and publish") : t("Publish now"),
    async () => { key = (await api("need", { c, place: $("pl").value, details: $("dt").value, n: many ? n : 0, on: true })).key; });
  if (many) for (const [id, d] of [["less", -1], ["more", 1]]) $(id).onclick = () => { n = Math.max(1, Math.min(999, n + d)); $("cn").textContent = n; };
  if (await p) { await refresh(); $("q" + key.slice(-16))?.scrollIntoView({ block: "center" }); }
}
async function needAct(what, key, eta) {
  const q = N.find((x) => x.key === key);
  if (!q) return;
  if (what === "hide") await act("need.hide", { key, on: true });
  else if (what === "open") await act("need.set", { key, s: "open" });
  else if (what === "helped") await act("need.set", { key, s: "helped", eta });
  else if (what === "off") await act("offer", { key, on: false });
  else if (what === "done") {
    if (await ask(t("Finish this request?"), h`<p>${t("Everyone sees that you no longer need help.")}</p>`, t("Finish request"), () => api("need.set", { key, s: "done" })) && q.met.length) {
      let keep = [];
      await ask(t("Whom do you want to keep in your chats?"), h`${q.met.map((p) => h`<label class="opt"><input type="checkbox" value="${p.id}"><span><b>${nameOf(p.id, p.name)}</b></span></label>`)}<p>${t("Anyone you do not choose can write to you again only by asking first.")}</p>`, t("Done"), async () => { keep = [...$("dlg").querySelectorAll("input:checked")].map((x) => x.value); });
      for (const p of q.met) if (!keep.includes(p.id)) await act("part", { id: p.id });
    }
  } else if (what === "offer") {
    await ask(t("When can you be there?"), h`${q.blocked ? h`<p class="bad">${t("You blocked or refused {0}. Offering help lets them write to you again.", iso(nameOf(q.from, q.name)))}</p>` : ""}<p>${t("Only the person who asked sees your offer and your name, and can write to you.")}</p><select id="et" aria-label="${t("When can you be there?")}">${[10, 30, 60].map((n) => h`<option value="${n}">${tn(n, "In {0} minute", "In {0} minutes")}</option>`)}<option value="0">${t("Not sure")}</option></select><label for="ot">${t("A few words")} <small>${t("optional")}</small></label><input type="text" id="ot" maxlength="200">`, t("Send the offer"),
      () => api("offer", { key, on: true, eta: +$("et").value, text: $("ot").value }));
  }
  refresh();
}

// ---- alarms ----
let audio = null, loudAt = 0;
for (const k of ["pointerdown", "keydown"]) addEventListener(k, () => { audio ||= window.AudioContext ? new AudioContext() : null; if (audio?.state === "suspended") audio.resume(); }); // browsers allow sound only after a touch
function beep(kind) { // 2 for urgent requests, 1 for the rest
  if (audio?.state !== "running" || Date.now() < loudAt) return;
  loudAt = Date.now() + 5000;
  for (let i = 0; i < (kind === 2 ? 8 : 2); i++) {
    const o = audio.createOscillator(), g = audio.createGain(), at = audio.currentTime + i * 0.3;
    o.type = kind === 2 ? "square" : "sine"; o.frequency.value = i % 2 ? 660 : 880;
    g.gain.setValueAtTime(0.0001, at); g.gain.linearRampToValueAtTime(0.25, at + 0.02); g.gain.linearRampToValueAtTime(0.0001, at + 0.26);
    o.connect(g).connect(audio.destination); o.start(at); o.stop(at + 0.28);
  }
}
function notify(title, text) { if (window.Notification?.permission === "granted" && document.hidden) try { new Notification(title, { body: text, icon: "/brand/favicon.svg" }).onclick = () => window.focus(); } catch { /* not in this browser */ } }
async function showAlarm(key, silent) {
  try { N = await api("needs"); } catch { return; }
  const q = N.find((x) => x.key === key), urgent = q && NEED.urgent(q.c);
  if (!q || silent && !urgent) return;
  if (!silent) { beep(urgent ? 2 : 1); notify(t("{0} request from {1}", NEED.name[q.c], iso(nameOf(q.from, q.name))), q.place); }
  if (!urgent || silent && !$("alarm").hidden) return;
  put($("alarm"), h`<div class="row">${needIcon(q.c)}<b class="grow">${t("{0} request from {1}", NEED.name[q.c], iso(nameOf(q.from, q.name)))}</b></div><p>${q.place || t("No place given")}</p><div class="row"><button id="later">${t("Later")}</button><button class="main" id="seeit">${t("Show request")}</button></div>`);
  $("alarm").hidden = false;
  $("later").onclick = () => { $("alarm").hidden = true; };
  $("seeit").onclick = async () => { $("alarm").hidden = true; go("help"); await new Promise((ok) => setTimeout(ok, 400)); $("q" + key.slice(-16))?.scrollIntoView({ block: "center" }); };
}

// ---- ways ----
const sw = (what, x, on, by, off) => h`<button class="sw" role="switch" aria-checked="${on ? "true" : "false"}" aria-labelledby="${by}" data-sw="${what}" data-x="${x}" data-f="${what}${x}" ${off ? raw("disabled") : ""}></button>`;
async function waysView() {
  const off = S.off, stop = S.stopped, bt = { off: t("Off"), starting: t("Starting…"), working: S.links.bt ? t("Linked: {0}", S.links.bt) : t("Searching"), no_radio: t("The Bluetooth of this computer is off or missing"), failed: t("Stopped by an error. It is tried again"), unsupported: t("Not in this version") }[S.radio] || t("Starting…");
  const hot = S.hotspot, hotText = { off: t("Off"), starting: t("Starting…"), on: t("On"), failed: hot.err === "unsupported" ? t("This computer's Wi-Fi card cannot broadcast, or it is off.") : t("Broadcasting stopped or did not start. Try again.") }[hot.state];
  const rows = [
    ["server", t("Server of the neighbourhood"), t("By Wi-Fi or cable. Files go only this way."), S.server.on ? t("Connected to {0}", iso(S.server.name)) : S.server.id ? t("Not connected. Retrying automatically.") : t("None chosen"), S.server.on],
    ["lan", t("The same network without a server"), t("Devices on the same router write to each other directly."), S.links.lan ? t("Linked: {0}", S.links.lan) : t("Searching"), S.links.lan],
    ["bt", t("Bluetooth"), S.beside ? t("The server on this computer uses the Bluetooth, and your messages go through it.") : t("Phones near you with the app. Text and voice messages."), S.beside ? t("With the server") : bt, S.links.bt, S.beside],
    ["wifi", t("Search for Wi-Fi networks"), t("Only for the radar. It sends nothing."), S.can.scan ? t("On") : t("This system does not allow that."), S.can.scan],
  ];
  inPage(h`<div class="page"><div><h1>${t("Ways to connect")}</h1><p>${t("A way that is off does not send, receive or search. Your choice is kept.")}</p></div>
<section class="stack">${rows.map(([k, n, d, s, ok, no]) => h`<div class="way"><div class="grow"><b id="w${k}">${n}</b><small>${d}</small></div><span class="st ${!stop && !off[k] && ok ? "ok" : ""}">${off[k] ? t("Off") : stop ? t("Paused") : s}</span>${sw("way", k, !off[k], "w" + k, no)}</div>`)}
<div class="way"><div class="grow"><b id="whot">${t("A network that this computer broadcasts")}</b><small>${t("For those around you when there is no router. This may take the computer off its Wi-Fi.")}</small>${hot.state === "on" ? h`<small>${t("Wi-Fi network name")}: <b class="ltr">${hot.ssid}</b></small><small>${t("Wi-Fi password")}: <b class="ltr">${hot.pass}</b></small>` : ""}</div><span class="st ${hot.state === "on" ? "ok" : ""}">${S.beside ? t("With the server") : S.can.host ? hotText : t("This system does not allow that.")}</span>${sw("hot", "", hot.state === "on" || hot.state === "starting", "whot", S.beside || !S.can.host)}</div></section>
<section class="stack"><h2>${t("Servers")}</h2>${S.places.map((p) => h`<div class="way"><div class="grow"><b>${p.name || t("A server without a name")}</b><small>${p.id === S.server.id ? S.server.on ? t("Connected") : t("Chosen. Not connected") : p.near ? t("Near now") : t("You joined it before")}</small></div>${p.id === S.server.id ? "" : h`<button data-use="${p.id}">${t("Connect")}</button>`}<button class="txt" data-forget="${p.id}">${t("Forget")}</button></div>`)}<div class="row"><button class="main" data-do="servers">${t("Find a server")}</button></div>${S.server.log ? h`<small>${tn(S.server.log, "The owner of the connected server keeps a record of connections and calls for {0} day, as it told you before you joined.", "The owner of the connected server keeps a record of connections and calls for {0} days, as it told you before you joined.")}</small>` : ""}</section>
<section class="stack"><h2>${t("Not on this computer")}</h2><div class="way no"><div class="grow"><b>Wi-Fi Aware</b><small>${t("Windows does not offer it to programs.")}</small></div></div><div class="way no"><div class="grow"><b>NFC</b><small>${t("Most computers do not have it.")}</small></div></div><div class="way no"><div class="grow"><b>${t("LoRa and two-way radio")}</b><small>${t("They plug into the server. When this computer is also a server, open its page.")}</small></div></div></section></div>`);
}
async function hotspot(on) {
  if (!on) return act("hotspot", { on });
  const pass = [...crypto.getRandomValues(new Uint8Array(10))].map((x) => "abcdefghjkmnpqrstuvwxyz23456789"[x % 31]).join("");
  return ask(t("Broadcast a network?"), h`<p>${t("Works without a router or internet. It may take this computer off its Wi-Fi.")}</p><label for="hs">${t("Network name")}</label><input type="text" id="hs" maxlength="32" value="Lockdown"><label for="hp">${t("Its password")} <small>${t("8 to 63 English letters or digits")}</small></label><input type="text" id="hp" class="ltr" maxlength="63" value="${pass}">`, t("Start broadcasting"), () => api("hotspot", { on, ssid: $("hs").value, pass: $("hp").value }));
}

// ---- account ----
let barred = [];
async function accountView() {
  barred = (await api("people")).people.filter((p) => p.bar);
  const l = S.lock, row = (id, name, text, what, on, off) => h`<div class="way"><div class="grow"><b id="${id}">${name}</b><small>${text}</small></div>${sw(what, "", on, id, off)}</div>`;
  inPage(h`<div class="page"><h1>${t("My account")}</h1><section class="req"><span class="av">${letter(S.me.name)}</span><div class="grow"><b>${S.me.name}</b><small>${t("People around you see this name")}</small></div><button data-do="name">${t("Change the name")}</button></section>
${devicesPart()}
<section class="stack"><h2>${t("Security")}</h2><div class="way"><div class="grow"><b>${S.devices.primary ? t("Recovery code") : t("Code for the lock")}</b><small>${S.devices.primary ? t("Brings your account back if this computer is lost.") : t("Opens this program if you forget the PIN. It does not bring the account back: the code of the main device does that.")}</small></div><button data-do="code">${t("Show the code")}</button></div>
${row("lk", t("Lock of this program"), l.on ? l.word ? t("On: password") : t("On: PIN") : t("A PIN or a password, and your face or fingerprint if you like."), "lock", l.on)}
${l.on ? h`${row("lb", t("Face or fingerprint"), t("The check of this computer itself, such as Windows Hello."), "bio", l.bio)}<div class="way"><div class="grow"><b id="la">${t("Lock by itself")}</b></div><select id="after" class="short" aria-labelledby="la">${[5, 15, 60].map((m) => h`<option value="${m}" ${l.minutes === m ? raw("selected") : ""}>${tn(m, "After {0} minute without use", "After {0} minutes without use")}</option>`)}</select><button data-do="locknow">${t("Lock now")}</button></div>` : ""}
${row("hd", t("Hidden mode"), t("Your name is not on the radar or in the list of members. Those you write to still know you, and the server's owner sees you."), "hidden", S.me.hidden)}
<div class="way"><div class="grow"><b id="wh">${t("Who may write to me?")}</b><small>${t("Help requests always arrive.")}</small></div><select id="whos" class="short" aria-labelledby="wh">${[["ask", t("New people ask first")], ["everyone", t("Everyone")], ["nobody", t("Only those I know")]].map(([v, n]) => h`<option value="${v}" ${S.me.who === v ? raw("selected") : ""}>${n}</option>`)}</select></div></section>
${barred.length ? h`<section class="stack"><h2>${t("Blocked and refused")}</h2>${barred.map((p) => h`<div class="way"><div class="grow"><b>${nameOf(p.id, p.name)}</b><small>${p.bar === "blocked" ? t("blocked") : t("refused")}</small></div><button data-ask="unbar" data-id="${p.id}">${t("Undo")}</button></div>`)}</section>` : ""}
<section class="stack"><h2>${t("This computer")}</h2>${S.old && !S.both ? h`<div class="way"><div class="grow"><b>${t("Also a server for the house")}</b><small>${t("Everyone connects to it, and it delivers their messages.")}</small></div><button data-do="server">${t("Start the server")}</button></div>` : ""}${S.system === "Windows" ? row("au", t("Start with Windows"), t("So that messages arrive while the browser is closed."), "start", S.start) : ""}
${window.Notification && Notification.permission !== "granted" ? h`<div class="way"><div class="grow"><b>${t("Notices from the browser")}</b><small>${Notification.permission === "denied" ? t("The browser blocks them. Allow them in its settings for this page.") : t("They show messages and calls for help while this page is in the background.")}</small></div>${Notification.permission === "denied" ? "" : h`<button data-do="notices">${t("Allow")}</button>`}</div>` : ""}
${reportPart()}
<div class="way"><div class="grow"><b>${t("Close the program")}</b><small>${t("Nothing arrives until you open it again.")}</small></div><button class="del" data-do="quit">${t("Close it")}</button></div>
<div class="way"><div class="grow"><b id="lg">${t("Language")}</b></div><select class="lang short" aria-labelledby="lg" id="lang2"></select></div></section><small>${t("Version {0}", S.version)}</small></div>`);
  const pick = $("lang2");
  pick.closest(".way").hidden = LANGUAGE.all.length < 2;
  pick.replaceChildren(...LANGUAGE.all.map((x) => new Option(x.name, x.code, false, x.code === LANG)));
  pick.onchange = () => { document.cookie = `ldc_lang=${pick.value}; path=/; max-age=31536000; SameSite=Lax`; location.reload(); };
  $("rmode").onchange = (e) => reportMode(e.target.value);
  $("whos").onchange = async (e) => { await act("who", { s: e.target.value }); refresh(); };
  if ($("after")) $("after").onchange = async (e) => { await sure(() => lock("after", { minutes: +e.target.value })); refresh(); };
  document.querySelector(".page").append($("foot").firstElementChild.cloneNode(true));
}
// ---- problem reports ----
const REPORT_HOLDS = () => t("This report holds the error, the app version, and the model and system of this device. It holds no messages, names, keys, addresses or place. The owner of your server can read it. If they allow it and you leave the switch on, it goes on to the maker of Lockdown Chat at lockdown.chat.");
const reportPart = () => h`<div class="way"><div class="grow"><b id="rl">${t("Problem reports")}</b><small>${t("Errors of this program, without your messages or names. They go to your server, and on to the maker of Lockdown Chat if its owner allows it.")}${S.report.wait ? h` <b>${t("Waiting to be sent: {0}", S.report.wait)}</b>${S.report.slow ? h` ${t("Your server takes only a few reports a day. This one is sent later by itself.")}` : ""}` : ""}</small>${S.report.sent?.length ? h`<details><summary>${t("Sent reports")}</summary><small>${t("With this number you can ask for a report to be deleted from the website.")}</small>${[...S.report.sent].reverse().map((x) => h`<small class="ltr">${x.day} · ${iso(x.name)} · ${x.id}</small>${x.no ? h`<small>${t("Not accepted by the server")}</small>` : ""}`)}</details>` : ""}</div><select id="rmode" class="short" aria-labelledby="rl">${[["ask", t("Ask me")], ["auto", t("Send automatically")], ["off", t("Do not send")]].map(([v, n]) => h`<option value="${v}" ${S.report.mode === v ? raw("selected") : ""}>${n}</option>`)}</select><button data-do="report">${t("Report a problem")}</button></div>`;
const siteSwitch = (on) => h`<label class="row"><input type="checkbox" id="rsite" ${on ? raw("checked") : ""}> <span>${t("May also go to the project's website")}</span></label>`;
const NO_REPORTS = () => S.server.on ? t("This server cannot take reports yet, because it needs an update.") : t("You are not connected to a server now.");
async function reportMode(mode) {
  const s = S.report.server;
  if (mode !== "auto") await act("report.mode", { s: mode });
  else if (!s) toast(NO_REPORTS());
  else await ask(t("Send reports automatically?"), h`<p>${REPORT_HOLDS()}</p><p>${t("At most one a day, without a note, and only to {0}.", iso(s.name))}</p>${siteSwitch(S.report.site)}`, t("Send automatically"), () => api("report.mode", { s: "auto", key: s.id, on: $("rsite").checked }));
  refresh();
}
async function showReport() {
  let d;
  try { d = await api("report.new"); S = await api("state"); } catch (e) { return fail(e); }
  const s = S.report.server, r = d.report; // without a server that can be named it is only saved, and shown again later
  const clean = (x) => [...x.replace(/(?!\n)\p{Cc}|(?![\u200c\u200d])\p{Cf}/gu, "").trim()].slice(0, 500).join("");
  const shown = () => { const note = clean($("rnote").value); $("rtext").textContent = JSON.stringify({ ...r, note: note || undefined }, null, 1); };
  const sent = ask(t("Report a problem"), h`<p>${REPORT_HOLDS()}</p><p class="note w">${!s ? h`${NO_REPORTS()} ${t("The report is saved here. It is shown to you again when a server can take it, and nothing is sent before you agree.")}` : s.site ? t("It goes to {0}.", iso(s.name)) : t("It goes to {0}. The owner of this server does not pass reports on to the website now.", iso(s.name))}</p><label for="rnote">${t("What happened? (optional)")} <small>${t("Do not write names or addresses here")}</small></label><textarea id="rnote" maxlength="1000" rows="3" dir="auto">${d.note}</textarea><label for="rtext">${t("This is exactly what is sent")}</label><pre id="rtext" class="ltr report" tabindex="0"></pre>${siteSwitch(d.site)}<button type="button" class="del" id="rdrop">${t("Delete the report")}</button>`, s ? t("Send") : t("Save"), () => api(s ? "report.send" : "report.save", { id: r.id, key: s?.id, text: clean($("rnote").value), on: $("rsite").checked }));
  $("rnote").oninput = shown; shown();
  $("rdrop").onclick = async () => { closeAsk(); if (await act("report.drop", { id: r.id })) toast(t("The report was deleted.")); refresh(); };
  if (await sent) toast(s ? t("Thank you. The report goes to {0} as soon as it can take it.", iso(s.name)) : t("The report is saved on this computer."));
  await act("report.later");
  refresh();
}
// An error of this page itself: only its kind, the file and the line go to the program, never the text.
let told = 0;
function pageError(e, file = "", line = 0) {
  if (!session || gone || lockShown || told >= 20) return;
  told++;
  const at = file ? [file, line] : (/\/([a-z0-9]+\.js):(\d+)/.exec(e?.stack || "") || []).slice(1);
  fetch("/u/api/problem", { method: "POST", body: JSON.stringify({ name: /^[A-Za-z]{1,60}$/.test(e?.name || "") ? e.name : "", page: String(at[0] || "").split(/[?#]/)[0].split("/").pop(), n: +at[1] || 0 }), headers: { "X-LDC-User": session, "X-LDC-Key": lockKey, "X-LDC-Admin": "1" } }).catch(() => {});
}
addEventListener("error", (e) => pageError(e.error, e.filename, e.lineno));
addEventListener("unhandledrejection", (e) => { if (!(e.reason instanceof Refused)) pageError(e.reason instanceof Error ? e.reason : null); });

async function showCode() {
  let code = "";
  try { await sure(async () => { code = (await api("code")).code; }); } catch (e) { return fail(e); }
  if (code && await ask(t("Recovery code"), h`<div class="nums small">${code}</div><p>${t("Write it on paper. Whoever has it can use your account and open your messages on this computer.")}</p><p>${S.devices.primary ? t("It brings back your account and your name. Old messages do not come back on another computer.") : t("It opens the lock of this program. It does not bring the account back: the code of the main device does that.")}</p>`, t("I wrote it down"), () => api("code.seen"), t("Later"))) refresh();
}
const askName = async () => { await ask(t("Change the name"), h`<label for="nn">${t("Your name")}</label><input type="text" id="nn" maxlength="40" value="${S.me.name}">`, t("Save"), () => api("name", { name: $("nn").value })); refresh(); };

// ---- the lock ----
async function lock(action, body = {}) {
  const out = await (await call("/u/lock/" + action, JSON.stringify(body))).json();
  if (out.key) { keepKey(out.key); listen(); }
  return out;
}
const pinWord = (word) => word ? t("Type your password") : t("Type your PIN");
async function sure(run) { // runs it, and asks for the PIN when it was given too long ago
  try { return await run(); } catch (e) { if (e.code !== "sure") throw e; }
  let out;
  if (!await ask(pinWord(S.lock.word), h`<input type="password" id="sp" autocomplete="off" aria-label="${pinWord(S.lock.word)}">`, t("Go on"), async () => { await lock("open", { pin: $("sp").value }); })) throw new Refused("cancelled");
  out = await run();
  return out;
}
let lockShown = false;
async function showLock() {
  if (lockShown) return;
  lockShown = true; closeAsk(); $("alarm").hidden = true; Call.see(null); media.forEach((x) => URL.revokeObjectURL(x.url)); media.clear(); C = null; N = []; P = { people: [], asks: [], room: null }; put($("main"), "");
  try { await check(); } catch { lockShown = false; return; }
  const v = await (await fetch("/u/lock", { headers: { "X-LDC-User": session, "X-LDC-Key": lockKey } })).json();
  if (v.open) { lockShown = false; return refresh(); }
  step(t("Locked"), h`<form class="stack narrow" id="lf"><b>${v.name}</b><label for="lp">${pinWord(v.word)}</label><input type="password" id="lp" autocomplete="off" inputmode="${v.word ? "text" : "numeric"}"><p class="bad" id="le" role="alert"></p><button class="main">${t("Unlock")}</button>${v.bio ? h`<button type="button" id="lbio">${t("Use your face or fingerprint")}</button>` : ""}<button type="button" class="txt" id="lfg">${t("Forgot it?")}</button><small>${t("Messages still arrive while it is locked.")}</small></form>`);
  shownPage = "";
  const done = () => { lockShown = false; refresh(); }, no = (e) => { if (!(e instanceof Refused)) throw e; if ($("le")) $("le").textContent = quiet.includes(e.code) ? "" : explain(e.code); };
  $("lp").focus();
  $("lf").onsubmit = async (e) => { e.preventDefault(); try { await lock("open", { pin: $("lp").value }); done(); } catch (x) { $("lp").value = ""; no(x); } };
  if (v.bio) $("lbio").onclick = async () => { try { await passkey(false); done(); } catch (x) { no(x); } };
  $("lfg").onclick = async () => { if (await ask(t("Open with the recovery code"), h`<label for="rk">${t("Recovery code")}</label><input type="text" id="rk" class="ltr" autocomplete="off"><small>${t("This turns the lock off. Your messages stay.")}</small>`, t("Unlock"), () => lock("rescue", { code: $("rk").value }))) { keepKey(""); done(); } };
}
const from64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), to64 = (b) => btoa(String.fromCharCode(...new Uint8Array(b)));
async function passkey(fresh) {
  if (!window.PublicKeyCredential || fresh && !await PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable()) throw new Refused("no_bio");
  const q = await lock("ask", { new: fresh }), challenge = from64(q.challenge), ids = q.ids.map((id) => ({ type: "public-key", id: from64(id), transports: ["internal"] }));
  let bio;
  try {
    if (fresh) {
      const c = await navigator.credentials.create({ publicKey: { challenge, rp: { id: "localhost", name: "Lockdown Chat" }, user: { id: crypto.getRandomValues(new Uint8Array(16)), name: S.me.name, displayName: S.me.name }, pubKeyCredParams: [{ type: "public-key", alg: -7 }, { type: "public-key", alg: -257 }], attestation: "none", excludeCredentials: ids, timeout: 120000, authenticatorSelection: { authenticatorAttachment: "platform", userVerification: "required", residentKey: "discouraged" } } });
      bio = { id: to64(c.rawId), client: to64(c.response.clientDataJSON), auth: to64(c.response.getAuthenticatorData()), key: to64(c.response.getPublicKey()) };
    } else {
      const c = await navigator.credentials.get({ publicKey: { challenge, rpId: "localhost", allowCredentials: ids, userVerification: "required", timeout: 120000 } });
      bio = { id: to64(c.rawId), client: to64(c.response.clientDataJSON), auth: to64(c.response.authenticatorData), sig: to64(c.response.signature) };
    }
  } catch { throw new Refused("bio_failed"); }
  return lock(fresh ? "bio.on" : "open.bio", { bio });
}
ERR.no_bio = t("This browser finds no face or fingerprint check that is ready on this computer. Set it up in the system first, or try Chrome or Edge.");
ERR.not_same = t("The two are not the same.");
async function lockOn() {
  let code;
  try { code = (await api("code")).code; } catch (e) { return fail(e); }
  await ask(t("Lock of this program"), h`<p>${t("Write the recovery code first. It is the only way in if you forget the PIN.")}</p><div class="nums small">${code}</div><label class="opt"><input type="checkbox" id="pr"><span>${t("I wrote it down")}</span></label><label class="opt"><input type="checkbox" id="pw"><span>${t("Use a password with letters instead of a PIN")}</span></label><label for="p1">${t("New PIN or password")} <small>${t("PIN: at least 6 digits. Password: at least 8 characters.")}</small></label><input type="password" id="p1" autocomplete="new-password"><label for="p2">${t("Once more")}</label><input type="password" id="p2" autocomplete="new-password">`, t("Turn on the lock"), async () => {
    if ($("p1").value !== $("p2").value) throw new Refused("not_same");
    if (!$("pr").checked) throw new Refused("code_first");
    await api("code.seen");
    await lock("pin", { pin: $("p1").value, word: $("pw").checked });
  });
}
const lockNow = async () => { await lock("leave").catch(() => {}); keepKey(""); showLock(); };
setInterval(() => { if (S?.lock?.on && !lockShown && !gone && Date.now() - usedAt > S.lock.minutes * 60000) lockNow(); }, 5000);

// ---- what is pressed ----
const VIEWS = { link: () => linkDraw((title, body) => inPage(h`<div class="page"><h1>${title}</h1>${body}</div>`)), radar: radarView, chats: chatsView, help: helpView, ways: waysView, account: accountView };
const DO = {
  update: async () => {
    const up = S.update;
    if (await ask(t("Update to version {0}", up.version), h`${up.notes ? h`<p class="lines">${up.notes}</p>` : ""}<p>${t("The program fetches it from the server, checks its signature, closes and opens again in a new tab. Your messages stay. If the new version does not start, the present one comes back.")}</p>`, t("Update"), () => api("update"))) { gone = true; step(t("Updating…"), h`<p class="mid">${t("The program opens again in a new tab. You can close this one.")}</p>`); }
  },
  report: showReport, reportlater: async () => { await act("report.later"); refresh(); },
  server: () => ask(t("Also a server for the house?"), h`<p>${t("The control page of the server opens in a new tab. The computer has to stay on for the others.")}</p>`, t("Start the server"), () => api("server", { on: true })).then(refresh),
  restart: () => act("restart"), code: showCode, name: askName, chats: () => go("chats"), servers: () => go("join"), link: () => { linkUse = "link"; linkShown = ""; go("link"); }, merge: () => { linkUse = "merge"; linkGoes = null; linkShown = ""; go("link"); }, locknow: lockNow,
  retry: async () => { asked = ""; await act("use", { id: S.server.id }); if (S.server.err === "bad_code") { const c = near.find((s) => s.id === S.server.id); if (!c) await loadNear(); const s = near.find((x) => x.id === S.server.id); if (s) return joinOne({ ...s, known: false, join: "code" }); return typeAddress(); } refresh(); },
  dropped: async () => { await act("dropped"); refresh(); }, unhide: async () => { await act("need.hide", { on: false }); refresh(); },
  notices: async () => { await Notification.requestPermission(); refresh(); },
  call: () => Call.dial(C.id, false), video: () => Call.dial(C.id, true),
  quit: async () => { if (await ask(t("Close the program?"), h`<p>${t("Messages and calls for help will not reach you until you open it again.")}</p>`, t("Close it"), () => api("quit"))) { gone = true; step(t("The program is closed"), h`<p class="mid">${t("To start it again, open Lockdown Chat on this computer.")}</p>`); } },
  verify: () => ask(t("Safety number"), h`<div class="nums small">${C.safety}</div><p>${t("Compare it face to face with the number on {0}'s device. If they match, no one is impersonating them.", iso(nameOf(C.id, C.person?.name)))}</p>`, t("Close")),
  block: async () => { const id = C.id; if (await ask(t("Block {0}?", iso(nameOf(id, C.person?.name))), h`<p>${t("Nothing they write reaches you any more. They are not told.")}</p>`, t("Block"), () => api("block", { id }))) go("chats"); },
};
const SW = {
  way: (x, on) => act("way", { way: x, on }), quiet: async (c, on) => { await act("quiet", { c, on: !on }); if (on) { loudAt = 0; beep(NEED.urgent(c) ? 2 : 1); } }, hot: (_, on) => hotspot(on), start: (_, on) => act("start", { on }),
  hidden: (_, on) => on ? ask(t("Turn on hidden mode?"), h`<p>${t("You leave the radar and the list of members. Direct links by Bluetooth and on the same network stop, so without a server nothing arrives.")}</p>`, t("Turn it on"), () => api("hidden", { on })) : act("hidden", { on }),
  lock: async (_, on) => { if (on) return lockOn(); if (await ask(t("Turn off the lock?"), h`<p>${t("The PIN or password and the fingerprint are erased.")}</p>`, t("Turn it off"), () => {})) { try { await sure(() => lock("off")); keepKey(""); } catch (e) { fail(e); } } },
  bio: async (_, on) => { try { await sure(() => on ? passkey(true) : lock("bio.off")); } catch (e) { fail(e); } },
};
$("main").onclick = async (e) => {
  const b = e.target.closest("button,[data-p]");
  if (!b) return;
  const d = b.dataset;
  if (d.sw) { b.disabled = true; await SW[d.sw](d.x, b.getAttribute("aria-checked") !== "true"); b.disabled = false; return refresh(); }
  if (d.do) return DO[d.do]();
  if (d.p) { sel = d.p; return refresh(); }
  if (d.chat) return go("chats/" + d.chat);
  if (d.need) return go("help");
  if (d.hist) return sendOld(d.hist);
  if (d.unmerge) return unmerge(d.unmerge);
  if (d.unlink) return unlink(d.unlink);
  if (d.seen) { await act("device.seen", { id: d.seen }); return refresh(); }
  if (d.play || d.file) return openMedia(+(d.play || d.file), b);
  if (d.ask) { if (await act(d.ask, { id: d.id }) && d.ask === "accept") go("chats/" + d.id); return refresh(); }
  if (d.c) return newNeed(d.c);
  if (d.n) return needAct(d.n, d.k, +d.e);
  if (d.server) { near = radar.servers; return joinOne(near.find((s) => s.id === d.server)); }
  if (d.net) return joinWifi(d.net);
  if (d.set) return act("settings", { page: d.set });
  if (d.use) { await act("use", { id: d.use }); return refresh(); }
  if (d.forget) { if (await ask(t("Forget this server?"), h`<p>${t("You can join it again later. Its owner still has your name in the list of members.")}</p>`, t("Forget"), () => api("forget", { id: d.forget }))) refresh(); }
};
$("main").onkeydown = (e) => { const g = e.target.closest("g[data-p]"); if (g && (e.key === "Enter" || e.key === " ")) { e.preventDefault(); sel = g.dataset.p; refresh(); } };
addEventListener("hashchange", () => { if (S?.account && !lockShown) { closeAsk(); refresh(); } });
document.addEventListener("visibilitychange", () => { if (!document.hidden && !gone && S?.account && !lockShown) refresh(); });
setInterval(() => { if (!gone && !awayTimer && S?.account && !lockShown && !document.hidden && (place()[0] === "join" || place()[0] === "ways")) refresh(); }, 3000);
setInterval(() => { if (!gone && !awayTimer && S?.account && !lockShown) refresh(); }, 30000);

async function begin() {
  const k = /^#k=([0-9a-f]{64})$/.exec(location.hash);
  if (k) {
    history.replaceState(null, "", "/");
    try { const r = await fetch("/u/open", { method: "POST", headers: { "X-LDC-User": "new", "X-LDC-Gate": k[1] } }); if (r.ok) { session = (await r.json()).key; try { sessionStorage.setItem("ldc_user", session); } catch { /* until this tab is loaded again */ } } } catch { return away(); }
  }
  if (!session) return noSession();
  gone = false; firstAt = ""; shownPage = ""; listening = false;
  await refresh();
}
begin();
