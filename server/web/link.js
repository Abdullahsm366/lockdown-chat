"use strict";
// Several devices of one person: linking this computer, the list of devices, and old messages for a new one.
// It is loaded before user.js and uses its helpers.

const LINK_ERR = {
  bad_link_code: t("This is not a linking code. It has 8 letters and digits."), link_other_server: t("The other device is on another server. Both have to be on the same one."), link_other_use: t("The other device is doing something else. Start again on both."),
  link_busy: t("Another device used this code. Start again."), link_full: t("Too many people are linking on this server right now. Wait a few minutes."), not_primary: t("Only the main device of the account can do this."), slow_down: t("Too many attempts. Wait a minute, then try again."),
  old_server_link: t("This server is too old for linking. It needs an update."), wait_list: t("The server has not told yet which devices this account has. Try again in a moment."), too_many: t("An account has at most 4 devices besides the main one. Remove one first."),
  link_wait: t("Too many failed attempts. Wait 10 minutes or more, then try again."), wrong_digits: t("These are not the digits on the other device. Look again."), digits: t("The digits were wrong three times, so this attempt ended. Start again on both devices."),
  time: t("Nobody came in time. Start again on both devices."), left: t("The other device left. Start again on both."), closed: t("The other device left. Start again on both."), stopped: t("It was stopped on the other device."), too_much: t("It did not work. Start again on both devices."), link_failed: t("The two devices could not check each other. Start again on both. If it happens again, somebody may be in between."),
  merge_devices: t("This account has linked devices. Remove them first, and link them again after the accounts are one."), merge_open: t("An account is being joined already. Stop that first, or wait until it is done."), merge_hidden: t("Hidden mode is on. Turn it off on both devices first, because everyone who knows the two accounts has to hear that they become one."), bad_merge: t("The accounts could not be joined."),
  removed: t("This computer was removed from the account."), device_removed: t("This computer was removed from the account."), hist_busy: t("Old messages are being sent already."), is_account: t("This device already has an account of its own on the server."),
};

let linkShown = "", linkQR = "", linkUse = "link", linkGoes = null; // linkGoes: whether this account goes into the other one
const ONLY_PC = () => h`<p class="note w">${t("A phone can take part only when its app offers linking. Until then this works between two computers.")}</p>`;
const linkKey = () => JSON.stringify([linkUse, linkGoes, S.link, S.server.id, S.server.on, S.devices?.back]);
// linkStage gives a title and what is shown of the attempt. The same is used before there is an account and inside.
function linkStage() {
  const l = S.link, fresh = S.linking;
  const back = h`<button type="button" class="txt" data-l="stop">${t("Cancel")}</button>`;
  if (!l || l.step === "failed") {
    const why = l && !(l.why === "stopped") ? h`<p class="bad" role="alert">${l.why === "away" ? t("The connection to the server was lost. Start again on both devices.") : explain(l.why)}</p>` : "";
    if (linkUse === "merge") {
      if (linkGoes === null) return [t("Join two accounts"), h`${why}<p>${t("You have one account here and another on a second computer. Out of the two you make one: one name, and all conversations on both devices.")}</p>${ONLY_PC()}
<div class="pick"><button data-l="stays">${icon("account")}<b>${t("This account stays")}</b><span>${t("“{0}” stays, and the other account joins it.", S.me.name)}</span></button><button data-l="goes">${icon("plus")}<b>${t("The other account stays")}</b><span>${t("“{0}” joins the other account, and people see only that one.", S.me.name)}</span></button></div>
<small>${t("Keep the one that more people know. It counts after at least 3 days, and until then you can stop it on both devices.")}</small><div class="row"><button type="button" class="txt" data-l="close">${t("Back")}</button></div>`];
      return [t("Join two accounts"), h`${why}<p>${linkGoes ? t("On the other device open “My account”, then “Join two accounts”, and choose “This account stays”. Both have to be on the same server.") : t("On the other device open “My account”, then “Join two accounts”, and choose “The other account stays”. Both have to be on the same server.")}</p>
<div class="pick"><button data-l="show">${icon("key")}<b>${t("Show a code here")}</b><span>${t("You type it on the other device, or scan it if it is a phone.")}</span></button><button data-l="type">${icon("pc")}<b>${t("Type the code of the other device")}</b><span>${t("If the other device shows one.")}</span></button></div><div class="row"><button type="button" class="txt" data-l="role">${t("Back")}</button></div>`];
    }
    return [fresh ? t("Link this computer to your account") : t("Link a device"), h`${why}<p>${fresh ? t("On your other device open “My account”, then “Link a device”. Both have to be on the same server.") : t("On the new device choose “Yes, on another device”. Both have to be on the same server.")}</p>${ONLY_PC()}
${!fresh && S.devices.back ? h`<p class="note w">${t("This account was brought back with its recovery code. Devices that were linked before have to be linked again.")}</p>` : ""}
<div class="pick"><button data-l="show">${icon("key")}<b>${t("Show a code here")}</b><span>${t("You type it on the other device, or scan it if it is a phone.")}</span></button><button data-l="type">${icon("pc")}<b>${t("Type the code of the other device")}</b><span>${t("If the other device shows one.")}</span></button></div>
<small>${t("The servers and the people you write to can see how many devices your account has.")}</small><div class="row"><button type="button" class="txt" data-l="${fresh ? "leave" : "close"}">${t("Back")}</button></div>`];
  }
  switch (l.step) {
    case "open": return l.shown
      ? [t("The code"), h`<p>${l.use === "merge" ? t("Type this code on the other device or scan it there.") : fresh ? t("On your other device open “My account”, then “Link a device”, and type this code there or scan it.") : t("On the new device choose “Yes, on another device”, and type this code there or scan it.")}</p><div class="nums">${l.code}</div><div id="qr" class="qr"></div><small>${t("The code only brings the two devices together. A photo of it opens nothing.")}</small><p role="status">${t("Waiting for the other device…")}</p><div class="row">${back}</div>`]
      : [t("Looking for the other device"), h`<p role="status">${t("Waiting for the other device…")}</p><div class="row">${back}</div>`];
    case "digits": return l.new
      ? [t("Six digits"), h`<p>${t("Type these six digits on the other device.")}</p><div class="nums">${l.digits}</div>${l.type ? h`<p>${t("Then the other device shows six other digits. Type them here:")}</p><form class="row" data-lf="digits"><input type="text" id="ld" class="ltr code" inputmode="numeric" maxlength="12" autocomplete="off" aria-label="${t("Six digits")}"><button class="main">${t("Go on")}</button></form>` : h`<p role="status">${t("Waiting for the other device…")}</p>`}<div class="row">${back}</div>`]
      : [t("Is it your device?"), h`<p class="note w"><b>${t("This device will read your messages and write in your name. Go on only if it is yours and in front of you.")}</b></p>${l.use === "merge" ? h`<p>${t("Its account joins yours after at least 3 days.")}</p>` : ""}<p>${t("Type the six digits that the new device shows:")}</p><form class="row" data-lf="digits"><input type="text" id="ld" class="ltr code" inputmode="numeric" maxlength="12" autocomplete="off" aria-label="${t("Six digits")}"><button class="main">${t("Go on")}</button></form><div class="row">${back}</div>`];
    case "reply": return [t("Almost done"), h`<p>${t("If the new device asks for six digits, type these there:")}</p><div class="nums">${l.digits}</div><p>${t("Then confirm on the new device.")}</p><div class="row">${back}</div>`];
    case "confirm": if (l.use === "merge") return [t("Join the account of {0}?", iso(l.name)), h`<p>${t("Conversations there: {0}. Conversations here: {1}.", l.chats, l.mine)}</p><p>${t("After at least 3 days this account becomes part of that one. People see one person with that name, and their conversations with both become one. Whom you blocked in one is blocked in both.")}</p><p class="note w">${t("Until then you can stop it on both devices. After that it cannot be undone.")}</p><p>${t("The servers and the people who know both accounts learn at once that they belong to one person. Stopping it does not take that back.")}</p><div class="row"><button class="main" data-l="yes">${t("Yes, join them")}</button>${back}</div>`];
      return [t("Link to the account of {0}?", iso(l.name)), h`<p>${t("Messages of this account will arrive here too, and what you write here goes out in its name.")}</p>${l.label ? h`<p>${t("Its main device: {0}", iso(l.label))}</p>` : ""}<p>${t("If the main device is lost and its recovery code too, the account cannot be brought back.")}</p><div class="row"><button class="main" data-l="yes">${t("Yes, link")}</button>${back}</div>`];
    case "saving": return [t("One moment"), h`<p role="status">${t("The two devices are finishing…")}</p>`];
  }
  if (l.use === "merge") return [t("The accounts will be joined"), h`<p>${t("It counts after at least 3 days. Until then both work as before, and you can stop it on both devices.")}</p><div class="row"><button class="main" data-l="close">${t("Go on")}</button></div>`];
  return [t("Linked"), h`<p>${l.new ? t("This computer now belongs to the account of {0}.", iso(l.name)) : t("The device now belongs to your account: {0}", iso(l.label || t("a device without a name")))}</p>${l.new ? h`<p>${t("Old messages come if you allow it on the main device.")}</p>` : ""}<div class="row"><button class="main" data-l="close">${t("Go on")}</button></div>`];
}
async function linkDraw(show) { // show puts the title and the body where they belong
  const key = linkKey();
  if (key === linkShown && document.querySelector("[data-link]")) return;
  const [title, body] = linkStage(), typed = $("ld")?.value || "";
  show(title, h`<div class="stack narrow" data-link>${body}</div>`);
  linkShown = key;
  const box = document.querySelector("[data-link]");
  box.onclick = (e) => { const b = e.target.closest("[data-l]"); if (b) linkPress(b.dataset.l); };
  const f = box.querySelector("[data-lf]");
  if (f) { $("ld").value = typed; $("ld").focus(); f.onsubmit = async (e) => { e.preventDefault(); if (await act("link.type", { code: $("ld").value })) $("ld").value = ""; else $("ld").select(); refresh(); }; }
  if ($("qr") && S.link?.code) {
    try { const b = await (await call("/u/api/link.qr", "{}")).blob(), url = URL.createObjectURL(b.slice(0, b.size, "image/png")), i = new Image(220, 220); URL.revokeObjectURL(linkQR); linkQR = url; i.src = url; i.alt = t("The same code for a camera"); $("qr")?.replaceChildren(i); } catch (e) { if (!(e instanceof Refused)) throw e; }
  }
}
async function linkPress(what) {
  if (what === "stays") linkGoes = false;
  if (what === "goes") linkGoes = true;
  if (what === "role") { linkGoes = null; await act("link.stop"); }
  const how = linkUse === "merge" ? { s: "merge", on: linkGoes } : {};
  if (what === "show") { try { await sure(() => api("link", how)); } catch (e) { fail(e); } }
  if (what === "type") await ask(t("Type the code of the other device"), h`<label for="lc">${t("8 letters and digits")}</label><input type="text" id="lc" class="ltr code" autocomplete="off" maxlength="200">`, t("Go on"), async () => { const text = $("lc").value; await sure(() => api("link", { text, ...how })); });
  if (what === "yes") await act("link.yes");
  if (what === "stop") await act("link.stop");
  if (what === "close") { await act("link.stop"); location.hash = S.linking ? "link" : S.link?.new ? "radar" : "account"; }
  if (what === "leave") { if (await act("wipe")) { S = await api("state"); firstAt = ""; linkShown = ""; return first(); } }
  linkShown = "";
  refresh();
}

// ---- the devices of the account ----
const deviceName = (d) => d.name || t("Device {0}", d.id.slice(0, 6));
function devicesPart() {
  const d = S.devices, n = d.sending;
  return h`<section class="stack"><h2>${t("My devices")}</h2>${d.untold ? h`<p class="note w" role="status">${t("The server has not taken your new list of devices yet. Until it does, a device that you removed may still get your messages. This computer keeps trying.")}</p>` : ""}${d.list.length > 1 ? d.list.map((x) => h`<div class="way"><div class="grow"><b>${deviceName(x)}</b><small>${[x.this ? t("This computer") : "", x.main ? t("The main device") : "", x.since ? t("Linked {0}", when(x.since)) : ""].filter(Boolean).join(" · ")}</small>${n && n.id === x.id ? h`<small role="status">${n.err ? t("Old messages: stopped. {0}", explain(n.err)) : n.done ? t("Old messages were sent. A phone shows them only when its app can take them.") : t("Old messages: part {0} of {1}", n.part + 1, n.all)}</small>` : ""}</div>${x.hist ? h`<button data-hist="${x.id}">${t("Send old messages")}</button>` : ""}${d.primary && !x.this ? h`<button class="del" data-unlink="${x.id}">${t("Remove")}</button>` : ""}</div>`) : h`<p>${t("Only this computer. You can link another one, and messages arrive on both. A phone can be linked when its app offers it.")}</p>`}
${d.primary ? h`<div class="row"><button data-do="link">${t("Link a device")}</button>${d.merges.length ? "" : h`<button data-do="merge">${t("Join two accounts")}</button>`}</div>` : h`<small>${t("Devices are linked and removed on the main device.")}</small>`}</section>`;
}
function devicesNotice() {
  return S.devices?.new.filter((x) => x.id !== S.devices.list.find((y) => y.this)?.id).map((x) => h`<div class="halt"><span class="grow">${t("A device was added to your account: {0}, {1}. If it was not you, remove it on the main device.", iso(deviceName(x)), when(x.at))}</span>${x.can ? h`<button data-seen="${x.id}">${t("It was me")}</button>` : ""}</div>`) || [];
}
function mergeNotice() {
  return S.devices?.merges.map((m) => h`<div class="halt"><span class="grow">${m.two ? t("Two different requests to join this account to another one are open. Neither counts. If one was not from you, stop them.") : m.goes ? t("Your account will become part of the account of {0}, not before {1}.", iso(m.toName || "?"), when(m.at)) : t("The account “{0}” will become part of yours, not before {1}.", m.fromName || "?", when(m.at))}</span>${m.can ? h`<button data-unmerge="${m.from}">${t("Stop it")}</button>` : ""}</div>`) || [];
}
async function unmerge(id) {
  if (await ask(t("Keep the two accounts apart?"), h`<p>${t("The request to join them ends. You can start again at any time.")}</p>`, t("Stop it"), () => api("merge.stop", { id }))) refresh();
}
async function sendOld(id) {
  let days = "30";
  if (!await ask(t("Send old messages to this device?"), h`<p>${t("Texts, voice messages, and files that the server still has. They go encrypted, newest first.")}</p><label class="opt"><input type="radio" name="od" value="30" checked><span>${t("The last 30 days")}</span></label><label class="opt"><input type="radio" name="od" value="0"><span>${t("Everything")}</span></label>`, t("Send"), async () => { days = document.querySelector("[name=od]:checked").value; })) return;
  try { await sure(() => api("hist", { id, days: +days })); } catch (e) { fail(e); }
  refresh();
}
async function unlink(id) {
  const x = S.devices.list.find((y) => y.id === id);
  if (!await ask(t("Remove {0}?", iso(deviceName(x))), h`<p>${t("Nothing new reaches it any more. If it is connected now, its messages are erased there. Otherwise what is on it stays, and someone who has it could keep that.")}</p>`, t("Remove"), () => {})) return;
  try { await sure(() => api("unlink", { id })); } catch (e) { fail(e); }
  refresh();
}
function removedPage() {
  step(t("This computer was removed from the account"), h`<div class="stack narrow"><p>${t("The main device removed it, or the server says so. Nothing arrives here any more.")}</p><div class="row"><button class="main" id="wp">${t("Erase the account from this computer")}</button>${S.devices.removed ? "" : h`<button id="tr">${t("Try again")}</button>`}</div></div>`);
  $("wp").onclick = async () => { if (await ask(t("Erase the account from this computer?"), h`<p>${t("Its messages here are deleted for good. Other devices keep theirs.")}</p>`, t("Erase"), () => api("wipe"))) { S = await api("state"); firstAt = ""; first(); } };
  if ($("tr")) $("tr").onclick = async () => { await act("use", { id: S.server.id }); refresh(); };
}
