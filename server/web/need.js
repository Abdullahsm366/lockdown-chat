"use strict";
// What the control page and the chat page both know about help requests (PROTOCOL.md, section 9).
const NEED = {
  order: ["rescue", "medical", "water", "food", "help", "general"],
  life: { rescue: 24, medical: 24, water: 48, food: 48, help: 48, general: 72 }, // hours that a state counts
  name: { rescue: t("Rescue"), medical: t("Medical"), water: t("Water"), food: t("Food"), help: t("Help"), general: t("General") },
  path: {
    rescue: "M12 3a9 9 0 100 18a9 9 0 100-18M12 8.500a3.500 3.500 0 100 7a3.500 3.500 0 100-7M5.700 5.700l3.800 3.800M14.500 14.500l3.800 3.800M18.300 5.700l-3.800 3.800M9.500 14.500l-3.800 3.800",
    medical: "M12 20.500C6 16 3 12.800 3 9a4.700 4.700 0 019-2a4.700 4.700 0 019 2c0 3.800-3 7-9 11.500M3.700 12.500H8l2-3.500l3 6l1.800-2.500h5.500",
    water: "M12 3.500s6.500 6.800 6.500 11a6.500 6.500 0 01-13 0c0-4.200 6.500-11 6.500-11M9 15a3 3 0 003 3",
    food: "M3.500 11.500h17a8.500 8.500 0 01-5 7.700v1.300h-7v-1.300a8.500 8.500 0 01-5-7.700M9.500 8c-1-1.500 1-2.500 0-4.500M14.500 8c-1-1.500 1-2.500 0-4.500",
    help: "M7.500 12V6.500a1.500 1.500 0 013 0V11V4.500a1.500 1.500 0 013 0V11V6a1.500 1.500 0 013 0v8a6.500 6.500 0 01-6.500 6.500c-2.500 0-3.900-1.200-5-3.300L3.300 14a1.500 1.500 0 012.600-1.500L7.500 14.500V12",
    general: "M4 10v4h3.500L17 18.500v-13L7.500 10H4M7.500 14l1.500 5.500h2.500l-1.200-4.200M20 9.500a4 4 0 010 5",
  },
  urgent: (c) => c === "rescue" || c === "medical",
  people: (n) => n === 1 ? t("1 person") : n === 2 ? t("2 people") : n > 10 && DICT?.["{0} people (11+)"]?.replace("{0}", n) || t("{0} people", n), // some languages have more kinds of plural
  title: (c, n) => NEED.name[c] + (n ? t(", ") + NEED.people(n) : ""),
  icon(c) {
    const box = document.createElement("span"), svg = document.createElementNS("http://www.w3.org/2000/svg", "svg"), p = document.createElementNS("http://www.w3.org/2000/svg", "path");
    box.className = "need " + c; box.setAttribute("aria-hidden", "true");
    svg.setAttribute("viewBox", "0 0 24 24"); p.setAttribute("d", NEED.path[c]);
    svg.append(p); box.append(svg);
    return box;
  },
  // One line of a stranger's words, without what could make it look like something else.
  plain: (s) => s.replace(/[\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u2028-\u202e\u2066-\u2069]/g, "").trim(),
  ended: (s) => s === "done" || s === "cancelled",
  // read gives the request in a public envelope, or null for what breaks a rule: that is an ordinary message.
  read(e) {
    if (e.type !== 3 || e.body.length > 500) return null;
    let b;
    try { b = JSON.parse(new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(e.body)); } catch { return null; }
    const q = b?.req, size = (s) => new TextEncoder().encode(s).length, whole = (x, low, high) => x == null || Number.isInteger(x) && x >= low && x <= high;
    if (b?.k !== "text" || typeof b.text !== "string" || !q || typeof q !== "object") return null;
    if (typeof q.r !== "string" || !/^[0-9a-f]{16}$/.test(q.r) || q.v == null || !whole(q.v, 1, 1000) || typeof q.c !== "string" || !q.c || size(q.c) > 20) return null;
    if (!["open", "helped", "done", "cancelled"].includes(q.s) || !whole(q.e, 1, 240) || !whole(q.n, 1, 999) || q.e != null && q.s !== "helped") return null;
    if (q.g != null && q.g !== "") {
      const g = typeof q.g === "string" ? q.g.split(",") : [];
      if (g.length !== 3 || !g.every((x) => /^-?\d+(\.\d+)?$/.test(x)) || Math.abs(g[0]) > 90 || Math.abs(g[1]) > 180 || g[2] < 0 || g[2] > 1e6) return null;
    }
    const lines = b.text.split("\n"), done = NEED.ended(q.s);
    if (lines.length > 3 || done && (lines.length > 1 || q.g) || size(lines[1] || "") > 80 || size(lines[2] || "") > 240) return null;
    return { r: q.r, v: q.v, c: NEED.order.includes(q.c) ? q.c : "general", s: q.s, ...(q.e && { e: q.e }), ...(q.n && { n: q.n }), ...(q.g && { g: q.g }), place: NEED.plain(lines[1] || ""), details: NEED.plain(lines[2] || "") };
  },
  // beats tells whether a state replaces another one of the same request. One dated after the limit, a copy
  // for a server whose clock is ahead, does not replace one that is not.
  beats: (a, b, limit = Infinity) => NEED.ended(a.s) !== NEED.ended(b.s) ? NEED.ended(a.s) : a.created > limit !== b.created > limit ? b.created > limit : a.v !== b.v ? a.v > b.v : a.created !== b.created ? a.created > b.created : a.id < b.id,
};
