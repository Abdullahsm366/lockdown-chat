"use strict";
// English is the base text and also the key. The server sends LANGUAGE in /lang.js: the text of the
// language in use, and the names of all languages in this build (web/lang/<code>.json).
const LANG = LANGUAGE.code, DICT = LANGUAGE.text;
const missing = new Set();
function t(s, ...a) {
  if (DICT) { if (DICT[s] === undefined) missing.add(s); s = DICT[s] ?? s; }
  return s.replace(/\{(\d)\}/g, (m, i) => a[i] ?? m);
}
// Keeps numbers and paths left to right inside right-to-left text.
const ltr = (s) => "\u2066" + s + "\u2069";
document.documentElement.lang = LANG;
document.documentElement.dir = LANGUAGE.dir;
if (DICT) {
  const letters = /[A-Za-z]/;
  const walk = document.createTreeWalker(document.documentElement, NodeFilter.SHOW_TEXT);
  while (walk.nextNode()) { const n = walk.currentNode, s = n.data.trim(); if (letters.test(s) && !n.parentElement.closest("script,style,.lang")) n.data = n.data.replace(s, t(s)); }
  for (const a of ["placeholder", "aria-label", "alt"]) document.querySelectorAll(`[${a}]`).forEach((e) => { if (DICT[e.getAttribute(a)]) e.setAttribute(a, t(e.getAttribute(a))); });
}
document.querySelectorAll("a.legal").forEach((a) => { a.href = a.getAttribute("href").replace("/legal/", LANGUAGE.legal); });
document.querySelectorAll(".lang").forEach((sel) => {
  sel.hidden = LANGUAGE.all.length < 2;
  sel.replaceChildren(...LANGUAGE.all.map((l) => { const o = new Option(l.name, l.code); o.lang = l.code; return o; }));
  sel.value = LANG;
  sel.onchange = () => { document.cookie = `ldc_lang=${sel.value}; path=/; max-age=31536000; SameSite=Lax`; location.reload(); };
});
