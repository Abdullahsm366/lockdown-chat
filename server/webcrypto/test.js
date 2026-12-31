import assert from "node:assert";
import { readFileSync } from "node:fs";
import vm from "node:vm";
import * as L from "./crypto.js";
const v = JSON.parse(readFileSync(new URL("../docs/test-vectors.json", import.meta.url)));
const s = (k) => L.unhex(v[k]);
assert.equal(L.hex(L.signPub(s("aliceSignSeed"))), v.aliceSignPub);
assert.equal(L.hex(L.boxPub(s("aliceBoxSeed"))), v.aliceBoxPub);
assert.deepEqual(L.makeCard(s("aliceSignSeed"), s("aliceBoxSeed"), v.card.name, v.card.ts), v.card);
assert(L.checkCard(v.card) && !L.checkCard({ ...v.card, name: "x" }));
assert.equal(L.joinProof(v.auth.nonce, v.auth.joinCode, v.card.signKey), v.auth.joinProof);
assert.equal(L.sign(s("aliceSignSeed"), `LDC1-auth\n${v.auth.serverId}\n${v.auth.nonce}`), v.auth.sig);
assert.equal(L.safetyNumber(s("aliceSignPub"), s("bobSignPub")), v.safetyNumber);
assert.equal(L.hex(L.sealFile(L.unhex(v.file.key), L.unhex(v.file.plaintext))), v.file.blob);
for (const k of ["private", "receipt"]) // sealed by Go, opened here
  assert.deepEqual(L.open(L.parse(L.unhex(v[k].envelope)), [L.newSeed(), s("bobBoxSeed")]), JSON.parse(v[k].plaintext));
const room = L.seal({ type: L.ROOM, id: new Uint8Array(16).fill(0x33), to: null, created: v.createdMs, ttl: v.ttlSeconds, signSeed: s("aliceSignSeed") }, JSON.parse(v.room.plaintext));
assert.equal(L.hex(room), v.room.envelope);
const mine = L.seal({ type: 1, id: L.randomBytes(16), to: { signKey: s("bobSignPub"), boxKey: s("bobBoxPub") }, created: 1, ttl: 60, signSeed: s("aliceSignSeed") }, { k: "text", text: "from the browser, ñ 漢" });
assert.equal(L.open(L.parse(mine), [s("bobBoxSeed")]).text, "from the browser, ñ 漢");
assert.equal(L.open(L.parse(mine), [s("aliceBoxSeed")]), null);
mine[200] ^= 1;
assert.equal(L.parse(mine), null);
mine[200] ^= 1;
const NEED = vm.runInNewContext(readFileSync(new URL("../web/need.js", import.meta.url)) + ";NEED", { t: (x) => x, DICT: null, TextEncoder, TextDecoder });
let now = null;
for (const x of v.requests.states) {
  const e = L.parse(L.unhex(x.envelope)), q = NEED.read(e);
  assert(q, x.name);
  if (now ? e.from === now.from && q.r === now.r && NEED.beats({ ...q, id: e.id, created: e.created }, now) : true) now = { ...q, from: e.from, id: e.id, created: e.created, name: x.name };
  assert.equal(now.name, x.current, x.name);
}
assert.equal(NEED.read({ type: 3, body: new TextEncoder().encode(v.requests.unknownCategory.plaintext) }).c, "general");
for (const x of v.requests.accepted) {
  const q = NEED.read({ type: 3, body: new TextEncoder().encode(x.plaintext) });
  assert.deepEqual([q?.v, q?.c, q?.s, q?.place], [x.v, x.c, x.s, x.place], x.why);
}
for (const x of v.requests.plainText) assert.equal(NEED.read({ type: 3, body: new TextEncoder().encode(x.plaintext) }), null, x.why);
process.stdout.write(L.hex(mine)); // for the Go side to open
