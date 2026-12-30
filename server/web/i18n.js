"use strict";
// English is the base text and also the key. Another language is a file such as ar.js that defines
// a dictionary; when it is not in the build, the pages stay in English and show no language button.
const DICT = typeof AR === "object" ? AR : null;
let LANG = "";
try { LANG = localStorage.getItem("ldc.lang"); } catch { /* storage is off */ }
if (LANG !== "ar" && LANG !== "en") LANG = (navigator.language || "").toLowerCase().startsWith("ar") ? "ar" : "en";
if (!DICT) LANG = "en";
const missing = new Set();
function t(s, ...a) {
  if (LANG !== "en") { if (DICT[s] === undefined) missing.add(s); s = DICT[s] ?? s; }
  return s.replace(/\{(\d)\}/g, (_, i) => a[i]);
}
// Keeps numbers and paths left to right inside right-to-left text.
const ltr = (s) => "\u2066" + s + "\u2069";
document.documentElement.lang = LANG;
document.documentElement.dir = LANG === "ar" ? "rtl" : "ltr";
if (LANG !== "en") {
  const letters = /[A-Za-z]/;
  const walk = document.createTreeWalker(document.documentElement, NodeFilter.SHOW_TEXT);
  while (walk.nextNode()) { const n = walk.currentNode, s = n.data.trim(); if (letters.test(s) && !n.parentElement.closest("script,style,.lang")) n.data = n.data.replace(s, t(s)); }
  for (const a of ["placeholder", "aria-label", "alt"]) document.querySelectorAll(`[${a}]`).forEach((e) => { if (DICT[e.getAttribute(a)]) e.setAttribute(a, t(e.getAttribute(a))); });
}
document.querySelectorAll(".lang").forEach((b) => {
  b.hidden = !DICT;
  if (!DICT) return;
  b.textContent = LANG === "en" ? DICT["this language"] : "English";
  b.lang = LANG === "en" ? "ar" : "en";
  b.onclick = () => { localStorage.setItem("ldc.lang", LANG === "ar" ? "en" : "ar"); location.reload(); };
});
