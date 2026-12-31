"use strict";
// Calls. The program signs, encrypts and measures. This page has the microphone, the camera and the loudspeaker.
Object.assign(LINK_ERR, { call_server: t("A call needs a server of the neighbourhood, and you are not connected to one."), call_old: t("The app of this person is older and does not know this device yet. Call from your first device."), in_call: t("You are in a call already."), call_over: t("The call is over."), no_cam: t("No camera could be opened. The call goes on with sound.") });

// Ear plays Opus packets as they come.
class Ear {
  async start() {
    this.ctx = new AudioContext({ sampleRate: 48000 });
    await this.ctx.audioWorklet.addModule("/play-worklet.js");
    this.node = new AudioWorkletNode(this.ctx, "play", { numberOfInputs: 0, outputChannelCount: [1] });
    this.node.connect(this.ctx.destination);
    this.last = -1; this.open(); await this.ctx.resume();
  }
  open() {
    this.dec = new AudioDecoder({ output: (a) => { const b = new Float32Array(a.numberOfFrames); a.copyTo(b, { planeIndex: 0, format: "f32-planar" }); a.close(); this.heard = (this.heard || 0) + 1; this.node.port.postMessage(b, [b.buffer]); }, error: () => { this.dec = null; } });
    this.dec.configure({ codec: "opus", sampleRate: 48000, numberOfChannels: 1 });
  }
  play(seq, data) {
    if (!this.node || seq <= this.last) return;
    this.last = seq;
    if (!this.dec) this.open();
    this.dec.decode(new EncodedAudioChunk({ type: "key", timestamp: seq * 40000, data }));
  }
  stop() { if (this.dec?.state === "configured") this.dec.close(); this.dec = null; this.node = null; if (this.ctx && this.ctx.state !== "closed") this.ctx.close(); }
}

// Eye turns the camera into H.264 pictures.
class Eye {
  static async can() {
    if (!window.VideoEncoder || !window.VideoDecoder) return false;
    try { return (await VideoEncoder.isConfigSupported(Eye.config(640, 480, 300))).supported && (await navigator.mediaDevices.enumerateDevices()).some((d) => d.kind === "videoinput"); } catch { return false; }
  }
  static config = (width, height, kbps) => ({ codec: "avc1.42E01F", width, height, bitrate: kbps * 1000, framerate: 15, latencyMode: "realtime", avc: { format: "annexb" } });
  async start(node, picture) {
    const stream = await navigator.mediaDevices.getUserMedia({ video: { width: { ideal: 640 }, height: { ideal: 480 }, frameRate: { ideal: 15 } } });
    if (this.over || this.off) { stream.getTracks().forEach((x) => x.stop()); return; }
    this.stream = stream; this.node = node; this.picture = picture; this.kbps ||= 300; this.whole = true; this.t0 = performance.now();
    node.muted = true; node.playsInline = true; node.srcObject = this.stream;
    await node.play().catch(() => {});
    clearInterval(this.timer); this.timer = setInterval(() => this.shot(), 66);
  }
  // rest closes the camera while no picture goes out, so that its light says the truth.
  rest(off) {
    if (this.off === off) return;
    this.off = off;
    if (off) this.close(); else this.start(this.node, this.picture).catch(() => toast(explain("no_cam")));
  }
  shot() {
    const v = this.node, w = v.videoWidth & ~15, high = v.videoHeight & ~15;
    if (!this.live || !w || !high || v.readyState < 2 || this.enc?.encodeQueueSize > 2) return;
    if (this.enc?.state !== "configured") { this.enc = new VideoEncoder({ output: (c) => { const b = new Uint8Array(c.byteLength + 2); b[0] = 2; b[1] = c.type === "key" ? 1 : 0; c.copyTo(b.subarray(2)); this.picture(b); }, error: () => { this.enc = null; } }); this.is = ""; }
    const is = [w, high, this.kbps].join();
    if (is !== this.is) { this.is = is; this.enc.configure(Eye.config(w, high, this.kbps)); this.whole = true; }
    const at = performance.now() - this.t0, key = this.whole || at - this.keyAt > 10000;
    const f = new VideoFrame(v, { timestamp: Math.round(at * 1000), visibleRect: { x: 0, y: 0, width: w, height: high } });
    if (key) { this.keyAt = at; this.whole = false; }
    try { this.enc.encode(f, { keyFrame: key }); } catch { this.enc = null; } finally { f.close(); }
  }
  stop() { this.over = true; this.close(); }
  close() { clearInterval(this.timer); this.stream?.getTracks().forEach((x) => x.stop()); this.stream = null; if (this.enc?.state === "configured") this.enc.close(); this.enc = null; if (this.node) this.node.srcObject = null; }
}

// Screen draws the pictures of the other side. bad is called when it needs a whole one.
class Screen {
  constructor(canvas, bad) { this.canvas = canvas; this.bad = bad; this.shown = 0; }
  picture(whole, data) {
    if (this.dec?.state !== "configured") {
      const codec = whole && Screen.codec(data);
      if (!codec) return this.ask();
      this.dec = new VideoDecoder({ output: (f) => { const c = this.canvas; if (c.width !== f.displayWidth || c.height !== f.displayHeight) { c.width = f.displayWidth; c.height = f.displayHeight; } c.getContext("2d").drawImage(f, 0, 0); f.close(); this.shown++; }, error: () => { this.dec = null; this.ask(); } });
      this.dec.configure({ codec, optimizeForLatency: true });
    }
    if (this.dec.decodeQueueSize > 20) { this.dec.close(); return this.ask(); }
    try { this.dec.decode(new EncodedVideoChunk({ type: whole ? "key" : "delta", timestamp: Math.round(performance.now() * 1000), data })); } catch { this.dec = null; this.ask(); }
  }
  ask() { if (Date.now() - (this.asked || 0) > 1000) { this.asked = Date.now(); this.bad(); } }
  // codec reads the profile that the pictures say themselves.
  static codec(b) { for (let i = 0; i + 6 < b.length && i < 200; i++) if (!b[i] && !b[i + 1] && b[i + 2] === 1 && (b[i + 3] & 31) === 7) return "avc1." + hex(b.slice(i + 4, i + 7)); return ""; }
  stop() { if (this.dec?.state === "configured") this.dec.close(); this.dec = null; }
}

const CALL_END = { none: t("No answer."), away: t("This person is not connected now. They will see that you called."), busy: t("This person is in another call."), no: t("The call was declined."), lost: t("The connection was lost."), taken: t("Answered on another device.") };
const callLine = (m) => m.kind === "missed" ? m.mine ? t("You called. No answer") : t("Missed call") : m.ms ? t("Call, {0}", clock(m.ms)) : m.why === "busy" ? t("You called. The line was busy") : m.mine ? t("You called. It was declined") : t("Call declined");

const Call = {
  now: null, // what this page takes part in: {v, ws, mic, ear, eye, screen}
  seen: null, // what the program says, also about a call in another tab
  async best(video) { return video && await Eye.can() ? "video" : "voice"; },
  async begin(first, video) {
    if (Call.now) return;
    if (rec) recStop();
    const c = Call.now = { v: null, mic: new Mic(), ear: new Ear() };
    Call.ring(false); Call.draw();
    try {
      await c.mic.start(24000, (p) => { if (c.v?.level >= 1) { const b = new Uint8Array(p.length + 1); b[0] = 1; b.set(p, 1); Call.send(b); } }, null, 40);
      await c.ear.start();
      if (video) {
        video = false;
        if (await Eye.can()) { try { const eye = new Eye(); await eye.start($("cme"), (b) => { if (c.v?.level === 2) Call.send(b); }); c.eye = eye; video = true; } catch { /* told below */ } }
        if (!video) toast(explain("no_cam"));
      }
      if (Call.now !== c) return;
      await new Promise((ok, no) => {
        const ws = c.ws = new WebSocket(`ws://${location.host}/u/call`);
        ws.binaryType = "arraybuffer";
        ws.onopen = () => ws.send(JSON.stringify({ session, key: lockKey, best: video ? "video" : "voice", ...first }));
        ws.onmessage = ({ data }) => { if (typeof data === "string") { const m = JSON.parse(data); if (m.err) return no(new Refused(m.err)); Call.told(c, m); ok(); } else Call.media(c, new Uint8Array(data)); };
        ws.onclose = () => { no(new Refused("call_over")); if (Call.now === c && c.v) Call.over(c, "lost"); };
      });
    } catch (e) { if (Call.now === c) { Call.stop(c); refresh(); } if (!(e instanceof Refused)) e = new Refused("no_record"); fail(e); }
  },
  dial(id, video) { return Call.begin({ do: "dial", id }, video); },
  take(video) { return Call.begin({ do: "take", id: Call.seen.id }, video); },
  send(b) { const w = Call.now?.ws; if (w?.readyState === 1 && w.bufferedAmount < 200000) w.send(b); },
  say(o) { Call.send(JSON.stringify(o)); },
  media(c, b) {
    if (b[0] === 1) c.ear.play(Number(new DataView(b.buffer).getBigUint64(1)), b.subarray(9));
    else { c.screen ||= new Screen($("cv"), () => Call.say({ do: "fresh" })); c.screen.picture(b[1] === 1, b.subarray(2)); }
  },
  told(c, m) {
    if (m.whole && c.eye) c.eye.whole = true;
    if (m.end) return Call.over(c, m.end, m.began);
    if (!m.v) return;
    const was = c.v; c.v = m.v;
    if (c.eye) { c.eye.live = m.v.level === 2; c.eye.rest(m.v.phase === "on" && m.v.level !== 2); if (m.v.kbps) c.eye.kbps = m.v.kbps; }
    if (m.v.phase === "on" && was?.phase !== "on") beep(1);
    Call.draw();
  },
  over(c, why, began) { const v = c.v; Call.stop(c); if (why !== "over" && (v?.out || began || why === "lost" || why === "taken")) toast(CALL_END[why] || t("The call is over.")); refresh(); },
  stop(c) {
    Call.now = null;
    c.mic.stop(); c.ear.stop(); c.eye?.stop(); c.screen?.stop();
    if (c.ws) { c.ws.onclose = null; c.ws.close(); }
    Call.draw();
  },
  hang() { const c = Call.now; if (!c) return act("call.no"); if (c.v) { Call.say({ do: "end" }); setTimeout(() => { if (Call.now === c) Call.stop(c); }, 1500); } else Call.stop(c); },
  see(v) {
    const was = Call.seen; Call.seen = v;
    const rings = v?.phase === "in" && !Call.now;
    if (rings && was?.id !== v.id) notify(v.video ? t("{0} is calling with video", iso(nameOf(v.who, v.name))) : t("{0} is calling", iso(nameOf(v.who, v.name))), "");
    if (!v && was && !Call.now && was.phase === "in") Call.ring(false);
    Call.draw();
  },
  // The bell of a call that comes, and the tone that the caller hears.
  ring(kind) {
    if (Call.bell === kind) return;
    Call.bell = kind; clearInterval(Call.bellTimer);
    if (!kind) return;
    const go = () => { if (audio?.state !== "running") return; const at = audio.currentTime + 0.05; if (kind === "in") for (let i = 0; i < 6; i++) tone(i % 2 ? 784 : 988, at + i * 0.22, 0.2, 0.22); else tone(425, at, 1, 0.08); };
    go(); Call.bellTimer = setInterval(go, kind === "in" ? 3000 : 4000);
  },
  draw() {
    const c = Call.now, v = c ? c.v : Call.seen, box = $("call");
    Call.ring(v?.phase === "in" ? !c && "in" : c && v?.phase === "ring" && "out");
    box.hidden = !c && !v;
    if (box.hidden) { box.dataset.at = ""; box.classList.remove("wide"); return; }
    const name = v ? iso(nameOf(v.who, v.name)) : "", on = v?.phase === "on", at = !c ? v.phase === "in" ? "in" : "else" : "mine";
    if (box.dataset.at !== at + v?.id && !(at === "mine" && box.dataset.at.startsWith("mine"))) {
      put($("cb"), at === "in" ? h`<button class="main" data-k="yes">${icon("phone")} ${t("Answer")}</button>${v.video ? h`<button class="main" data-k="cam">${icon("cam")} ${t("With camera")}</button>` : ""}<button class="red" data-k="no">${t("Decline")}</button>`
        : at === "else" ? h`<button class="red" data-k="no">${t("End call")}</button>`
        : h`<button data-k="mute" aria-pressed="false">${icon("mic")} ${t("Mute")}</button><button data-k="vid" aria-pressed="true" hidden>${icon("cam")} ${t("Video")}</button><button class="red" data-k="no">${t("End call")}</button>`);
      box.dataset.at = at + v?.id;
      if (at === "in") box.querySelector("[data-k=yes]").focus();
    }
    $("cn").textContent = name || t("Calling…");
    $("cs").textContent = !v ? t("Opening the microphone…") : at === "else" ? t("This call is open in another tab.") : { dial: t("Calling…"), ring: t("It rings there"), in: v.video ? t("Video call for you") : t("Call for you"), on: "" }[v.phase];
    if (on && at === "mine") Call.time();
    box.classList.toggle("wide", !!c && on && v.level === 2);
    $("cview").hidden = !c || !(on ? v.level === 2 : c.eye);
    if (c && on) { const b = box.querySelector("[data-k=vid]"); b.hidden = !c.eye || v.possible < 2 && v.cap === 2; b.setAttribute("aria-pressed", v.cap === 2); }
  },
  time() {
    const v = Call.now?.v;
    if (v?.phase !== "on") return;
    $("cs").textContent = clock(Date.now() - v.started) + (v.level === 0 ? " · " + t("The connection is too weak for sound. Write to each other; sound comes back by itself.") : v.level === 1 && v.cap === 2 && Call.now.eye ? " · " + t("Sound only, until the connection is stronger") : "") + (Call.now.mic.mute ? " · " + t("You are muted") : "");
  },
};
function tone(freq, at, long, loud) {
  const o = audio.createOscillator(), g = audio.createGain();
  o.frequency.value = freq; g.gain.setValueAtTime(0.0001, at); g.gain.linearRampToValueAtTime(loud, at + 0.02); g.gain.setValueAtTime(loud, at + long - 0.03); g.gain.linearRampToValueAtTime(0.0001, at + long);
  o.connect(g).connect(audio.destination); o.start(at); o.stop(at + long);
}
setInterval(() => Call.time(), 1000);
addEventListener("beforeunload", (e) => { if (Call.now?.v) e.preventDefault(); });
document.getElementById("call").onclick = (e) => {
  const b = e.target.closest("[data-k]"), c = Call.now;
  if (!b) return;
  if (b.dataset.k === "yes") Call.take(false);
  if (b.dataset.k === "cam") Call.take(true);
  if (b.dataset.k === "no") Call.hang();
  if (b.dataset.k === "mute" && c) { c.mic.mute = !c.mic.mute; b.setAttribute("aria-pressed", c.mic.mute); Call.time(); }
  if (b.dataset.k === "vid" && c?.v) Call.say({ do: "cap", level: c.v.cap === 2 ? 1 : 2 });
};
