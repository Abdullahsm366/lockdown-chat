"use strict";
// Microphone and Opus for voice messages and calls. It is loaded before user.js and uses its helpers.

const micError = (e) => new Refused({ NotAllowedError: "no_mic_allowed", NotFoundError: "no_mic", NotReadableError: "mic_busy" }[e?.name] || "no_mic");

// Mic gives Opus packets of 20 ms, mono, 48 kHz, until it is stopped.
class Mic {
  static can = () => !!(window.AudioEncoder && window.AudioWorkletNode && navigator.mediaDevices?.getUserMedia);
  async start(rate, packet, level, ms = 20) {
    if (!Mic.can()) throw new Refused("no_record");
    const config = { codec: "opus", sampleRate: 48000, numberOfChannels: 1, bitrate: rate, bitrateMode: "constant", opus: { frameDuration: ms * 1000, application: "voip" } };
    if (!(await AudioEncoder.isConfigSupported(config).catch(() => ({}))).supported) throw new Refused("no_record");
    try { this.stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 } }); } catch (e) { throw micError(e); }
    if (this.over) { this.stop(); throw new Refused("cancelled"); }
    try {
      this.ctx = new AudioContext({ sampleRate: 48000 });
      await this.ctx.audioWorklet.addModule("/mic-worklet.js");
      this.enc = new AudioEncoder({ output: (c) => { const b = new Uint8Array(c.byteLength); c.copyTo(b); if (!this.over) packet(b); }, error: () => this.stop() });
      this.enc.configure(config);
      const from = this.ctx.createMediaStreamSource(this.stream), node = new AudioWorkletNode(this.ctx, "mic", { numberOfOutputs: 1 });
      let at = 0;
      node.port.onmessage = ({ data }) => {
        if (this.over || this.enc.state !== "configured") return;
        if (this.mute) data.fill(0);
        if (level) level(Math.sqrt(data.reduce((s, v) => s + v * v, 0) / 960));
        const a = new AudioData({ format: "f32-planar", sampleRate: 48000, numberOfFrames: 960, numberOfChannels: 1, timestamp: at, data });
        at += 20000; this.enc.encode(a); a.close();
      };
      const silent = this.ctx.createGain(); silent.gain.value = 0;
      from.connect(node).connect(silent).connect(this.ctx.destination); // without an end, some browsers do not run it
      await this.ctx.resume();
    } catch { this.stop(); throw new Refused("no_record"); }
  }
  async end() { try { await this.enc?.flush(); } catch { /* it ended before */ } this.stop(); }
  stop() {
    if (this.over && !this.stream) return;
    this.over = true;
    this.stream?.getTracks().forEach((x) => x.stop()); this.stream = null;
    if (this.enc && this.enc.state !== "closed") this.enc.close();
    if (this.ctx && this.ctx.state !== "closed") this.ctx.close();
  }
}

// ---- voice messages ----
const clock = (ms) => { const s = Math.max(0, Math.round(ms / 1000)); return Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0"); };
const VOICE_MOST = 30000;
let rec = null; // {chat, mic, list, bytes}
function recView() {
  const w = $("wr"), r = $("rec");
  if (!w || !r) return;
  const on = rec && rec.chat === C?.id;
  r.hidden = !on; w.hidden = !!on;
  if (on) { $("rt").textContent = clock(rec.list.length * 20); $("rl").value = rec.level; }
}
async function recStart() {
  if (rec) return;
  if (Call.now || Call.seen) return toast(t("Not during a call."));
  const r = rec = { chat: C.id, mic: new Mic(), list: [], bytes: 0, level: 0 };
  recView();
  try {
    await r.mic.start(16000, (p) => {
      if (r.list.length * 20 >= VOICE_MOST || r.bytes + p.length + 2 > 65536) { if (!r.full) { r.full = true; recSend(); } return; }
      r.list.push(p); r.bytes += p.length + 2;
      if (r.list.length % 5 === 0) recView();
    }, (v) => { r.level = Math.min(1, v * 6); });
  } catch (e) { if (rec === r) rec = null; recView(); fail(e); }
}
function recStop() { rec?.mic.stop(); rec = null; recView(); }
async function recSend() {
  const r = rec;
  if (!r) return;
  await r.mic.enc?.flush().catch(() => {});
  recStop();
  if (r.list.length < 25) return toast(t("Too short. Speak for a moment, then send."));
  const b = new Uint8Array(r.bytes);
  let o = 0;
  for (const p of r.list) { b[o] = p.length >> 8; b[o + 1] = p.length & 255; b.set(p, o + 2); o += p.length + 2; }
  try { await call("/u/voice?" + new URLSearchParams({ chat: r.chat }), b); refresh(); } catch (e) { fail(e); }
}
addEventListener("hashchange", () => { if (rec) recStop(); });
