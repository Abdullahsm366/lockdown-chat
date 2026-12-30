"use strict";
// Voice messages carry bare Opus packets, each after its length in two bytes.
// Browsers play Opus only inside a container, so this puts the packets into an Ogg file.
const Ogg = (() => {
  const TABLE = Uint32Array.from({ length: 256 }, (_, i) => { let r = i << 24; for (let k = 0; k < 8; k++) r = r & 0x80000000 ? (r << 1) ^ 0x04c11db7 : r << 1; return r; });
  const crc = (b) => { let c = 0; for (const x of b) c = (c << 8) ^ TABLE[(c >>> 24) ^ x]; return c >>> 0; };
  const text = (s) => Uint8Array.from(s, (c) => c.charCodeAt(0));

  // Samples at 48 kHz in one packet, from its first bytes (RFC 6716, section 3.1). 0 means the packet is wrong.
  function samples(p) {
    const config = p[0] >> 3, code = p[0] & 3;
    const one = config < 12 ? [480, 960, 1920, 2880][config & 3] : config < 16 ? [480, 960][config & 1] : [120, 240, 480, 960][config & 3];
    const n = one * (code === 0 ? 1 : code < 3 ? 2 : p.length > 1 ? p[1] & 63 : 0);
    return n <= 5760 ? n : 0;
  }

  function packets(data) {
    const list = [];
    for (let i = 0; i < data.length;) {
      const n = data[i] << 8 | data[i + 1], p = data.subarray(i + 2, i + 2 + n);
      if (!n || p.length !== n || !samples(p)) return null;
      list.push(p); i += 2 + n;
    }
    return list.length ? list : null;
  }

  function page(body, laces, flags, granule, seq) {
    const b = new Uint8Array(27 + laces.length + body.length), v = new DataView(b.buffer);
    b.set(text("OggS")); b[5] = flags;
    v.setUint32(6, granule, true); // the high half stays zero: a clip is far shorter than a day
    v.setUint32(14, 1, true); v.setUint32(18, seq, true);
    b[26] = laces.length; b.set(laces, 27); b.set(body, 27 + laces.length);
    v.setUint32(22, crc(b), true);
    return b;
  }

  // file returns {bytes, ms}, or null if the data is damaged.
  function file(data) {
    const list = packets(data);
    if (!list) return null;
    const head = new Uint8Array(19); head.set(text("OpusHead")); head[8] = 1; head[9] = 1; head[13] = 0x80; head[12] = 0xbb; // 48000 Hz, mono
    const tags = new Uint8Array(16); tags.set(text("OpusTags"));
    const out = [page(head, [19], 2, 0, 0), page(tags, [16], 0, 0, 1)];
    let at = 0;
    list.forEach((p, i) => {
      at += samples(p);
      out.push(page(p, [...Array(Math.floor(p.length / 255)).fill(255), p.length % 255], i === list.length - 1 ? 4 : 0, at, i + 2));
    });
    const bytes = new Uint8Array(out.reduce((n, p) => n + p.length, 0));
    let o = 0;
    for (const p of out) { bytes.set(p, o); o += p.length; }
    return { bytes, ms: at / 48 };
  }
  return { file };
})();
