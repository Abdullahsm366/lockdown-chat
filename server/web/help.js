"use strict";
// Help requests in the chat page (PROTOCOL.md, section 9).
const isolate = (s) => "\u2068" + s + "\u2069"; // a name cannot turn the words around it
const HOUR = 36e5, BUILT = Date.UTC(2026, 11, 31);
let help = load("help", {}); // sender|r -> the newest state of a request, and what this page remembers about it
let sounds = load("sounds", { rescue: true, medical: true });
let rings = load("rings", []); // alarms of the last hour
const view = { at: "list", filter: "", key: "", form: null, eta: 10 };
for (const q of Object.values(help)) for (const [id, o] of Object.entries(q.offers || {})) if (o.card && !cards.has(id)) cards.set(id, o.card);

function saveHelp() { try { save("help", help); return true; } catch { return false; } }
const isMine = (q) => q.from === myId();
const needTime = () => Date.now() < BUILT ? clock() : Date.now(); // the device's own clock counts
const timeOf = (q) => isMine(q) ? needTime() : clock();
const bornAt = (q) => q.shown ? q.came : Math.min(q.created, q.came || q.created); // a date ahead gains no time
const lifeOf = (q) => NEED.life[q.c] * HOUR;
const stale = (q) => !NEED.ended(q.s) && timeOf(q) > bornAt(q) + lifeOf(q);
const late = (q) => q.s === "helped" && timeOf(q) > bornAt(q) + (q.e || 30) * 60000;
const isOpen = (q) => q.s === "open" || late(q);
const gone = (q) => timeOf(q) > bornAt(q) + (NEED.ended(q.s) ? 8 * DAY : NEED.urgent(q.c) ? 7 * DAY : lifeOf(q));
const isBlocked = (q) => barred[q.from] === "blocked";
const shown = (q) => !gone(q) && !q.hid && !(isBlocked(q) && (!NEED.urgent(q.c) || NEED.ended(q.s)));
const known = (id) => accepted[id] || !isNew(id);
const mineOpen = () => Object.entries(help).filter(([, q]) => isMine(q) && !NEED.ended(q.s) && !gone(q));
const askedLately = () => Object.values(help).some((q) => isMine(q) && (!NEED.ended(q.s) || needTime() - bornAt(q) < 2 * HOUR));
const helpCount = () => Object.values(help).filter((q) => !isMine(q) && shown(q) && NEED.urgent(q.c) && isOpen(q) && !stale(q)).length;
const agoOf = (q) => { const m = Math.max(0, Math.round((timeOf(q) - bornAt(q)) / 60000)); return m < 1 ? t("now") : m < 90 ? tn(m, "{0} min ago", "{0} min ago") : m < 2880 ? tn(Math.round(m / 60), "{0} h ago", "{0} h ago") : tn(Math.round(m / 1440), "{0} day ago", "{0} days ago"); };

function sweepHelp() {
  let n = 0;
  for (const [key, q] of Object.entries(help)) {
    if (timeOf(q) > bornAt(q) + (NEED.ended(q.s) || NEED.urgent(q.c) ? 8 * DAY : lifeOf(q))) { delete help[key]; helpOver(q); n++; }
    else if (NEED.ended(q.s) && q.offers && needTime() - bornAt(q) > 2 * HOUR) { delete q.offers; n++; }
  }
  if (n) saveHelp();
}

// Whom I offered help is accepted only until their request ends or I withdraw. Whoever I write to after that stays.
function helpOver(q) {
  const was = q.lent;
  delete q.lent;
  if (!was) return;
  const other = Object.values(help).find((x) => x !== q && x.from === q.from && x.my?.on && !NEED.ended(x.s));
  if (other) { other.lent ||= was; return; }
  delete accepted[q.from]; delete kept[q.from];
  if (was !== "new") barred[q.from] = was;
  save("accepted", accepted); save("cards", kept); save("barred", barred);
}

// ---- what arrives ----
function takeNeed(e, n) { // true once it is saved, or not worth keeping
  const key = e.from + "|" + n.r, old = help[key], self = e.from === myId();
  const q = { ...n, from: e.from, id: e.id, created: e.created, came: self ? needTime() : clock(), ...(self && { st: "stored", reach: 1 }) };
  if (old && (old.id === q.id || !NEED.beats(q, old, clock() + DAY)) || !old && gone(q)) return true;
  if (old) for (const k of ["hid", "offers", "my", "met", "rang", "lent"]) if (old[k] !== undefined) q[k] = old[k];
  const before = { ...help }, first = !old && !NEED.ended(q.s);
  help[key] = q;
  if (!self) makeRoom(q);
  if (first && help[key] && !msgs.some((x) => x.need === key)) { msgs.push({ id: e.id, from: e.from, to: "room", at: Math.min(e.created, clock()), text: n.place || n.details || NEED.name[n.c], need: key, ...(self && { mine: true }) }); keep(); }
  if (!saveHelp()) { help = before; warn(t("Browser storage is full, so the new message was not saved.")); return false; }
  if (NEED.ended(q.s) && q.lent) { helpOver(q); saveHelp(); }
  if (help[key] && !self && !NEED.ended(q.s) && !stale(q) && !isBlocked(q) && !q.hid && (!old || NEED.urgent(q.c) && !q.rang)) alarm(key, q);
  drawPeople(); drawTalk();
  return true;
}
// makeRoom keeps three open requests of one person, 500 in all, and 20 and 2000 finished ones. An urgent one is never pushed out by another kind.
function makeRoom(q) {
  const done = NEED.ended(q.s), weight = (x) => (NEED.urgent(x.c) && !done ? 2 : 0) + (known(x.from) ? 1 : 0);
  const all = Object.entries(help).filter(([, x]) => NEED.ended(x.s) === done && !isMine(x)).sort(([, a], [, b]) => weight(a) - weight(b) || bornAt(a) - bornAt(b));
  const his = all.filter(([, x]) => x.from === q.from);
  for (const [l, most] of [[his, done ? 20 : 3], [all, done ? 2000 : 500]]) for (const [key, x] of l.slice(0, Math.max(0, l.length - most))) { delete help[key]; if (x.lent) helpOver(x); }
}

function takeOffer(e, p) {
  const q = help[myId() + "|" + p.r];
  takeCard(p.card, e.from);
  if (accepted[e.from]) sendReceipt(e.from, e.id); // nobody else learns that it was read
  if (!q || NEED.ended(q.s) && needTime() - bornAt(q) > 2 * HOUR) return true;
  const list = q.offers ||= {}, was = list[e.from];
  if (was && was.at >= e.created) return true;
  if (!was && Object.keys(list).length >= 200) {
    const out = known(e.from) && Object.keys(list).reverse().find((id) => !known(id));
    if (!out) return true;
    delete list[out];
  }
  const words = typeof p.text === "string" ? [...NEED.plain(p.text)].slice(0, 200).join("") : "", full = Object.values(list).filter((o) => o.text).length >= 30 && !known(e.from);
  list[e.from] = { at: e.created, ...(p.s === "off" ? { off: true } : { ...(Number.isInteger(p.eta) && p.eta > 0 && p.eta <= 240 && { eta: p.eta }), ...(words && !full && { text: words }) }), ...(was?.rang && { rang: true }), ...(p.card && cards.has(e.from) && { card: cards.get(e.from) }) };
  if (p.s !== "off" && !was?.rang && !NEED.ended(q.s) && NEED.urgent(q.c)) {
    if (known(e.from) || Object.keys(list).filter((id) => list[id].rang && !known(id)).length < 3) { list[e.from].rang = true; beep(1); }
  }
  if (!saveHelp()) return false;
  drawPeople(); drawTalk();
  return true;
}

// ---- alarms ----
let audio = null, alarmKey = "";
for (const k of ["pointerdown", "keydown"]) addEventListener(k, () => { // browsers allow sound only after a touch
  audio ||= window.AudioContext ? new AudioContext() : null;
  if (audio?.state === "suspended") audio.resume().then(() => { if (view.at !== "form") drawHelp(); });
});
let quietUntil = 0;
function beep(kind) { // 2 for urgent requests, 1 for the rest
  if (audio?.state !== "running" || Date.now() < quietUntil) return;
  quietUntil = Date.now() + 5000;
  navigator.vibrate?.(kind === 2 ? [400, 150, 400, 150, 400] : 200);
  for (let i = 0; i < (kind === 2 ? 8 : 2); i++) {
    const o = audio.createOscillator(), g = audio.createGain(), at = audio.currentTime + i * 0.3;
    o.type = kind === 2 ? "square" : "sine"; o.frequency.value = i % 2 ? 660 : 880;
    g.gain.setValueAtTime(0.0001, at); g.gain.linearRampToValueAtTime(0.25, at + 0.02); g.gain.linearRampToValueAtTime(0.0001, at + 0.26);
    o.connect(g).connect(audio.destination); o.start(at); o.stop(at + 0.28);
  }
}
function alarm(key, q) {
  const at = Date.now(), k = known(q.from), urgent = NEED.urgent(q.c);
  if (urgent) q.rang = true;
  rings = rings.filter((x) => at - x.at < HOUR);
  const same = rings.filter((x) => x.from === q.from).length, burst = rings.filter((x) => at - x.at < 6e5 && x.known === !!k && !x.friend).length;
  const may = accepted[q.from] || same < (k ? 3 : 1) && burst < 5;
  if (urgent || sounds[q.c]) {
    if (may && sounds[q.c]) { rings.push({ at, from: q.from, known: !!k, friend: !!accepted[q.from] }); save("rings", rings); beep(urgent ? 2 : 1); }
    if (urgent && (may || $("alarm").hidden)) showAlarm(key);
  }
  saveHelp();
}
function showAlarm(key) {
  const q = help[key], box = $("alarm"), row = el("div", "row");
  alarmKey = key;
  box.className = q.c;
  box.replaceChildren(NEED.icon(q.c), el("b", "", t("{0} request from {1}", NEED.name[q.c], nameOf(q.from))), el("p", "", q.place || t("No place given")), row);
  const close = () => { box.hidden = true; };
  row.append(button(t("Later"), "", close), button(t("Show request"), "main", () => { close(); openHelp(key); }));
  box.hidden = false;
}

// ---- what I publish ----
const cut = (s, n) => { s = NEED.plain(s.replace(/\s+/g, " ")); while (bytes(s) > n) s = [...s].slice(0, -1).join(""); return s; };
function publish(key, change) {
  const q = help[key] = { ...help[key], ...change };
  q.v = Math.min(1000, (q.v || 0) + 1);
  if (q.s !== "helped") delete q.e;
  const done = NEED.ended(q.s);
  if (done) { q.place = q.details = ""; delete q.g; }
  while (bytes(JSON.stringify(needBody(q))) > 500 && q.details) q.details = [...q.details].slice(0, -1).join("").trimEnd();
  delete q.shown;
  sealNeed(q, needTime());
  if (!saveHelp()) warn(t("Browser storage is full, so this message will be gone after you close the page."));
  if (ready) tell({ t: "send", env: q.env });
  drawPeople(); drawHelp(true);
}
const needBody = (q) => ({ k: "text", text: NEED.ended(q.s) ? t("{0}: finished", NEED.name[q.c]) : [NEED.title(q.c, q.n), q.place, q.details].join("\n").trimEnd(), req: { r: q.r, v: q.v, c: q.c, s: q.s, ...(q.e && { e: q.e }), ...(q.n && { n: q.n }), ...(q.g && { g: q.g }) } });
function sealNeed(q, at) {
  const id = LDC.randomBytes(16);
  Object.assign(q, { id: LDC.hex(id), created: at, came: needTime(), st: "wait", reach: 0 });
  q.env = LDC.b64(LDC.seal({ type: LDC.ROOM, id, to: null, created: at, ttl: TTL, signSeed: LDC.unhex(me.sign) }, needBody(q)));
}
function newNeed() {
  const f = view.form, r = LDC.hex(LDC.randomBytes(8)), key = myId() + "|" + r;
  if (hidden) setHidden(false);
  help[key] = { from: myId(), r, v: 0, c: f.c, s: "open", place: cut(f.place, 80), details: cut(f.details, 240), ...(f.c !== "help" && f.c !== "general" && { n: f.n }) };
  view.form = null; view.at = "det"; view.key = key;
  publish(key, {});
  msgs.push({ id: help[key].id, from: myId(), to: "room", at: clock(), mine: true, text: help[key].place || help[key].details || NEED.name[f.c], need: key }); keep();
  drawHead();
}
function finish(key) {
  const met = (help[key].met || []).filter((id) => accepted[id]);
  publish(key, { s: "done", met: [] });
  if (!met.length) return;
  $("keepList").replaceChildren(...met.map((id) => { const l = el("label", "choice"), b = el("input"); b.type = "checkbox"; b.value = id; l.append(b, el("span", "", nameOf(id))); return l; }));
  $("keepBox").showModal();
}
$("keepOk").onclick = () => $("keepBox").close();
$("keepBox").onclose = () => {
  for (const b of $("keepList").querySelectorAll("input")) if (!b.checked) { delete accepted[b.value]; delete kept[b.value]; }
  save("accepted", accepted); save("cards", kept);
  draw();
};
// Someone who becomes accepted only because I answer their offer is asked about when the request ends.
function helpMet(id) {
  if (accepted[id]) return;
  for (const [, q] of mineOpen()) if (q.offers?.[id]) { q.met = [...(q.met || []), id]; saveHelp(); return; }
}
function helpHidden() {
  const open = mineOpen();
  if (open.length && confirm(t("Your open help request still shows your name and place to everyone. Finish it now?"))) for (const [key] of open) finish(key);
}
function sendOffer(key, on, eta, text) {
  const q = help[key], id = LDC.hex(LDC.randomBytes(16));
  const env = envelope(LDC.PRIVATE, q.from, { k: "offer", r: q.r, s: on ? "on" : "off", ...(on && eta && { eta }), ...(on && text && { text }) }, id);
  if (!env) { warn(explain("unknown_recipient")); return; }
  if (on && !accepted[q.from] && !q.lent) q.lent = barred[q.from] || "new"; // what they were before
  if (on) accept(q.from); // they may answer until their request ends
  q.my = { on, id, env, st: "wait" };
  if (!on) helpOver(q);
  saveHelp();
  if (ready) tell({ t: "send", env });
  draw();
}

const helpBy = (id) => Object.entries(help).find(([, q]) => q.id === id && isMine(q) || q.my?.id === id) || [];
function helpStored(id) {
  const [, q] = helpBy(id);
  if (!q) return false;
  const x = q.my?.id === id ? q.my : q;
  x.st = "stored"; delete x.env;
  if (x === q) q.reach = Math.max(q.reach || 0, 1);
  saveHelp(); drawTalk();
  return true;
}
function helpReach(m) {
  const [, q] = helpBy(m.id);
  if (!q || q.id !== m.id || !Number.isInteger(m.servers) || m.servers < 1) return;
  q.reach = m.servers; saveHelp(); drawTalk();
}
function helpFailed(m) {
  const [, q] = helpBy(m.id);
  if (!q) return false;
  const x = q.my?.id === m.id ? q.my : q;
  if (m.code === "slow_down") setTimeout(flush, 8000);
  else if (x === q && (m.code === "expired" || m.code === "bad_time") && !(Math.abs(clock() - q.shown) < 60000)) {
    // Its clock may be the wrong one: the same state once more with its time, for this server alone.
    q.shown = clock();
    sealNeed(q, q.shown);
    tell({ t: "send", env: q.env });
  }
  else x.st = "refused";
  saveHelp(); drawTalk();
  return true;
}
function helpFlush() {
  for (const q of Object.values(help)) for (const x of [q, q.my]) if (x?.env && x.st === "wait") tell({ t: "send", env: x.env });
}
function helpAgain() { for (const q of Object.values(help)) for (const x of [q, q.my]) if (x?.env) x.st = "wait"; } // another connection may take it

// ---- screens ----
const button = (text, cls, f) => { const b = el("button", cls, text); b.type = "button"; b.dataset.f = text; b.onclick = f; return b; };
const go = (at, more) => { Object.assign(view, more, { at }); $("help").scrollTop = 0; drawHead(); drawHelp(true); };
function openHelp(key) { current = "help"; view.at = "det"; view.key = key; $("chat").classList.add("open"); closeWifi(); warn(""); draw(); }
const helpBack = () => go(view.at === "form" ? "pick" : "list");

const copied = (n) => tn(n, "Copied to one computer in the neighbourhood", "Copied to {0} computers in the neighbourhood");
function status(q) { // what is known, its colour, and what it means
  const own = isMine(q), offers = Object.values(q.offers || {}).filter((o) => !o.off).length;
  if (own && q.st === "refused") return [t("This server refused your request"), "warned", t("It is tried again when this page connects anew. Try another server or the app too.")];
  if (own && q.env) return [t("Not sent yet. It is saved on this device"), "warned", t("It is sent by itself as soon as the connection returns. Keep this page open.")];
  if (NEED.ended(q.s)) return [t("Finished"), "", t("This page has erased the place and details.")];
  if (stale(q)) return own ? [t("Do you still need this?"), "warned", t("Others now see that there is no news from you.")] : [t("No news since {0}", time(bornAt(q))), "warned", t("They did not say it is finished. They may be unable to answer.")];
  if (late(q)) return [t("Nobody confirmed that help arrived"), NEED.urgent(q.c) ? "alert" : "", own ? t("Did anyone arrive?") : t("If you can help, do not wait for others.")];
  if (q.s === "helped") return [t("Somebody said they are coming"), "good", own ? t("The neighbourhood sees this. Your request stays visible until you finish it.") : t("They have not arrived yet. You can still offer help.")];
  if (own) return [offers ? t("You have an offer of help") : copied(q.reach || 1), "", t("We do not know who has read it, and cannot promise that someone comes.")];
  if (q.my?.on) return [t("You offered help"), "", t("The request stays open to others until they confirm.")];
  return [q.c === "general" ? t("No answer yet") : t("Nobody confirmed yet"), NEED.urgent(q.c) ? "alert" : "", t("If you can help, do not wait for others.")];
}
const needRank = (q) => NEED.order.indexOf(q.c) + (q.s === "helped" && !late(q) ? NEED.urgent(q.c) ? 0.5 : 10 : 0);
const asksAgain = (q) => isMine(q) && !NEED.ended(q.s) && timeOf(q) > bornAt(q) + lifeOf(q) * 0.75;

function chips(list, now, pick) {
  const box = el("div", "chips");
  box.append(...list.map(([v, text]) => { const b = button(text, "chip", () => pick(v)); b.setAttribute("aria-pressed", v === now); return b; }));
  return box;
}
function helpRow([key, q]) {
  const b = button("", "helpRow", () => go("det", { key })), box = el("span", "grow"), [text, cls] = status(q), blocked = isBlocked(q);
  b.dataset.f = key;
  box.append(el("b", "", NEED.title(q.c, q.n)), el("span", "", (blocked ? [q.place] : [q.details, q.place]).filter(Boolean).map(isolate).join(t(". ")) || (NEED.ended(q.s) ? "" : blocked ? t("Press to read it") : t("No details"))),
    el("small", "state " + (blocked ? "" : cls), blocked ? t("You blocked this person") : text));
  if (!isMine(q)) box.append(el("small", "", isolate(nameOf(q.from)) + (known(q.from) ? "" : " · " + t("New on the network"))));
  b.append(NEED.icon(q.c), box, el("small", "", agoOf(q)));
  return b;
}
function drawList(box) {
  const all = Object.entries(help).filter(([, q]) => shown(q) && (!view.filter || q.c === view.filter)), old = ([, q]) => stale(q);
  const others = all.filter(([, q]) => !isMine(q) && !NEED.ended(q.s));
  const groups = [[t("Your requests"), all.filter(([, q]) => isMine(q) && !NEED.ended(q.s))],
    [t("Most urgent first"), others.filter((x) => !old(x)).sort(([, a], [, b]) => needRank(a) - needRank(b) || !known(a.from) - !known(b.from) || bornAt(b) - bornAt(a))],
    [t("No news"), others.filter(old)], [t("Finished requests"), all.filter(([, q]) => NEED.ended(q.s)).sort(([, a], [, b]) => bornAt(b) - bornAt(a)).slice(0, 30)]];
  box.append(button(t("Ask for help"), "ask", () => go("pick")),
    chips([["", t("All")], ...NEED.order.map((c) => [c, NEED.name[c]])], view.filter, (filter) => go("list", { filter })));
  for (const [name, l] of groups) if (l.length) box.append(el("h3", "", name), ...l.map(helpRow));
  if (!groups.some(([, l]) => l.length)) box.append(el("p", "soft", view.filter ? t("No requests of this kind now.") : t("No one is asking for help now.")));
  const hid = Object.values(help).filter((q) => q.hid && !gone(q));
  if (hid.length) box.append(button(t("Show the requests that I hid ({0})", hid.length), "quiet", () => { hid.forEach((q) => { delete q.hid; }); saveHelp(); draw(); }));
  box.append(button(t("Alarm sounds"), "quiet", () => go("alarm")));
}
const EXAMPLES = { rescue: t("Trapped, fire, collapse"), medical: t("Injury, medicine, birth"), water: t("To drink or use"), food: t("A meal, baby milk"), help: t("Transport, repair, care"), general: t("A question or notice") };
const QUICK = { rescue: [t("Trapped inside"), t("Fire"), t("Collapse"), t("Flood")], medical: [t("Bleeding"), t("Trouble breathing"), t("Out of medicine"), t("Giving birth")], water: [t("Drinking water"), t("Empty tank")],
  food: [t("A meal"), t("Baby milk"), t("Bread")], help: [t("Transport"), t("Repair"), t("Care for an elder")], general: [t("A question"), t("A notice")] };
function drawPick(box) {
  const grid = el("div", "cats");
  grid.append(...NEED.order.map((c) => { const b = button("", "cat " + c, () => go("form", { form: { c, n: 1, place: "", details: "" } })); b.append(NEED.icon(c), el("b", "", NEED.name[c]), el("small", "", EXAMPLES[c])); return b; }));
  box.append(el("h3", "", t("What do you need?")), grid, el("p", "soft", t("Your request reaches everyone on the neighbourhood network, without permission.")));
}
function drawForm(box) {
  const f = view.form, urgent = NEED.urgent(f.c), count = el("b", "", f.n), h = el("div", "row");
  h.append(NEED.icon(f.c), el("h3", "grow", NEED.name[f.c]));
  box.append(h);
  if (urgent) box.append(el("p", "warned box", t("If you can call an ambulance or the fire service, call first. The app does not reach them.")));
  const field = (tag, k, max, most, label, hint) => {
    const w = el("div"), l = el("label", "", label), i = el(tag);
    i.id = "f" + k; l.htmlFor = i.id; i.maxLength = max; i.placeholder = hint; i.value = f[k];
    if (tag === "textarea") i.rows = 2; else i.type = "text";
    i.oninput = () => { if (bytes(i.value) > most) { let s = i.value; while (bytes(s) > most) s = [...s].slice(0, -1).join(""); i.value = s; } f[k] = i.value; };
    w.append(l, i);
    return w;
  };
  const what = field("textarea", "details", 120, 240, t("What happened? (optional)"), t("A few words"));
  what.children[0].after(chips(QUICK[f.c].map((x) => [x, x]), f.details, (x) => { f.details = f.details === x ? "" : x; drawHelp(true); }));
  box.append(what, field("input", "place", 40, 80, t("Where? (optional)"), t("House number or description")));
  if (f.c !== "help" && f.c !== "general") {
    const row = el("div", "row"), step = (d) => () => { f.n = Math.max(1, Math.min(999, f.n + d)); count.textContent = f.n; };
    const less = button("−", "", step(-1)), more = button("+", "", step(1));
    less.setAttribute("aria-label", t("Fewer")); more.setAttribute("aria-label", t("More")); count.setAttribute("aria-live", "polite");
    row.append(el("b", "grow", t("How many people?")), less, count, more);
    box.append(row);
  }
  if (offset) box.append(el("p", "warned box", t("The clocks of this device and of the server differ. Your request is published with this time: {0}. If it is wrong, set the clock of your device first.", time(needTime()))));
  box.append(el("p", "soft", f.c === "medical" ? t("Everyone on the network can read the request, the place and your name. Keep private health details for the chat.") : t("Everyone on the network can read the request, the place and your name. It cannot be taken back.")));
  box.append(button(hidden ? t("Leave hidden mode and publish") : t("Publish now"), urgent ? "ask" : "main big", newNeed));
}
const inMin = (n) => tn(n, "In {0} minute", "In {0} minutes");
const etaText = (n) => n ? tn(n, "There in {0} minute", "There in {0} minutes") : t("I can help");
function drawDetail(box) {
  const key = view.key, q = help[key];
  if (!q || gone(q)) { box.append(el("p", "soft", t("This request is no longer listed."))); return; }
  const own = isMine(q), done = NEED.ended(q.s), [text, cls, sub] = status(q), blocked = isBlocked(q);
  const card = el("div", "needCard " + q.c), h = el("div", "row");
  h.append(NEED.icon(q.c), el("b", "", NEED.title(q.c, q.n)));
  card.append(h);
  if (q.details) card.append(el("p", "", q.details));
  if (q.place) card.append(el("p", "", t("Place: {0}", isolate(q.place))));
  if (q.g) { const p = el("p", "pass", q.g.split(",").slice(0, 2).join(", ")); p.dir = "ltr"; card.append(p); }
  box.append(card, el("p", "soft", (own ? t("Your request") : t("By {0}", isolate(nameOf(q.from)))) + " · " + agoOf(q) + (own ? "" : blocked ? " · " + t("You blocked this person") : known(q.from) ? "" : " · " + t("New on the network"))));
  const st = el("div", "box " + cls); st.setAttribute("role", "status"); st.append(el("b", "", text), el("p", "", sub));
  box.append(st);
  if (own && q.shown) box.append(el("p", "warned box", t("The clock of this server differs from the clock of this device. Your request was published here with this time: {0}.", time(q.shown))));
  if (own) {
    const offers = Object.entries(q.offers || {}).filter(([, o]) => !o.off).sort(([a, x], [b, y]) => !accepted[a] - !accepted[b] || !known(a) - !known(b) || x.at - y.at);
    if (!done || offers.length) box.append(el("h3", "", offers.length ? t("Offers of help") : t("No offers of help yet")));
    for (const [id, o] of offers) {
      const d = el("div", "req stack"), row = el("div", "row"), name = isolate(nameOf(id));
      d.append(el("b", "", nameOf(id) + (known(id) ? "" : " · " + t("New on the network"))), el("p", "", [etaText(o.eta), o.text].filter(Boolean).join(t(". "))), row);
      const talk = button(t("Message"), "", () => { current = id; draw(); });
      talk.setAttribute("aria-label", t("Message") + " " + name); row.append(talk);
      if (!done && (q.s === "open" || late(q))) { const b = button(t("They are coming"), "main", () => publish(key, { s: "helped", e: o.eta })); b.dataset.f += id; row.append(b); }
      box.append(d);
    }
    if (done) return;
    if (asksAgain(q)) box.append(button(t("Yes, I still need it"), "main big", () => publish(key, {})));
    if (q.s === "helped") box.append(button(t("Nobody came"), "big", () => publish(key, { s: "open" })));
    box.append(button(t("Finish request"), "big" + (q.s === "helped" ? " main" : ""), () => { if (confirm(t("Finish this request? Everyone sees that you no longer need help."))) finish(key); }));
    return;
  }
  if (done) return;
  const talk = button(t("Message"), "big", () => { current = q.from; draw(); });
  if (q.my?.on) {
    box.append(el("p", "soft", q.my.st === "refused" ? t("Your offer was not sent.") : q.my.env ? t("Your offer is waiting for the server.") : t("Your offer was sent to {0}.", isolate(nameOf(q.from)))), talk, button(t("I cannot help any more"), "big", () => sendOffer(key, false)));
    return;
  }
  box.append(button(t("I can help"), "main big", () => {
    if (barred[q.from] && !confirm(t("You blocked or refused {0}. Offering help lets them write to you again.", nameOf(q.from)))) return;
    view.eta = 10; $("offerText").value = ""; drawEtas(); $("offerBox").showModal();
  }), button(t("Hide this request for me"), "quiet", () => { q.hid = true; saveHelp(); go("list"); drawPeople(); }));
}
function drawEtas() {
  $("etas").replaceChildren(...chips([[10, inMin(10)], [30, inMin(30)], [60, inMin(60)], [0, t("Not sure")]], view.eta, (v) => { view.eta = v; drawEtas(); }).children);
}
$("offerSend").onclick = () => { $("offerBox").close(); sendOffer(view.key, true, view.eta, [...NEED.plain($("offerText").value)].slice(0, 200).join("")); };
$("offerNo").onclick = () => $("offerBox").close();

function drawSounds(box) {
  box.append(el("h3", "", t("Alarm sounds")), el("p", "", t("All requests always reach you and appear in the list. Choose here which ones make a sound.")));
  for (const c of NEED.order) {
    const row = el("div", "row soundRow"), two = chips([[true, t("Sound")], [false, t("Silent")]], !!sounds[c], (on) => { sounds[c] = on; save("sounds", sounds); drawHelp(true); if (on) beep(NEED.urgent(c) ? 2 : 1); });
    two.setAttribute("role", "group"); two.setAttribute("aria-label", NEED.name[c]);
    two.childNodes.forEach((b) => { b.dataset.f += c; });
    row.append(NEED.icon(c), el("b", "grow", NEED.name[c]), two);
    box.append(row);
  }
  box.append(el("p", "warned box", t("This page can ring only while it is open and the screen is on. The silent mode of your phone still applies.")),
    el("p", "soft", t("If many alarms come from people new on the network, only their sound pauses for a while. Their requests stay in the list.")));
}
const SCREENS = { list: drawList, pick: drawPick, form: drawForm, det: drawDetail, alarm: drawSounds };
function drawHelp(now) {
  const box = $("help");
  if (current !== "help" || !me || !now && view.at === "form" && box.dataset.at === "form") return; // typing goes on
  const f = box.contains(document.activeElement) ? document.activeElement.dataset.f : "", top = box.scrollTop;
  if (!document.hidden && (view.at === "list" || view.at === "det" && view.key === alarmKey)) $("alarm").hidden = true; // it is in sight
  box.dataset.at = view.at;
  box.replaceChildren();
  SCREENS[view.at](box);
  box.scrollTop = top;
  if (f) [...box.querySelectorAll("button")].find((b) => b.dataset.f === f)?.focus({ preventScroll: true });
}
function helpLine(x) { // in the public room
  const q = help[x.need], b = button("", "msg helpMsg" + (x.mine ? " mine" : ""), () => openHelp(x.need));
  if (!x.mine) b.append(el("small", "", nameOf(x.from)));
  b.append(el("b", "", q ? t("Help request: {0}", NEED.title(q.c, q.n)) : t("Help request")), el("small", "", (q ? status(q)[0] : t("No longer listed")) + " · " + time(x.at)));
  return b;
}
setInterval(() => { if (!me) return; sweepHelp(); if (!$("chat").hidden) { drawPeople(); if (current === "help") drawHelp(); } }, 30000);
if (me) sweepHelp();
start();
