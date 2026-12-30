// Browser side of the LDC protocol. Pure JavaScript, because browsers switch WebCrypto off on plain http pages.
import { ed25519 } from "@noble/curves/ed25519.js";
import { ml_kem768_x25519 as xwing } from "@noble/post-quantum/hybrid.js";
import { gcm } from "@noble/ciphers/aes.js";
import { chacha20poly1305 } from "@noble/ciphers/chacha.js";
import { extract, expand } from "@noble/hashes/hkdf.js";
import { hmac } from "@noble/hashes/hmac.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex as hex, hexToBytes as unhex, concatBytes as cat, randomBytes, utf8ToBytes as utf8 } from "@noble/hashes/utils.js";

export { hex, unhex, randomBytes };
const HEAD = 101, ENC = 1120, EMPTY = new Uint8Array(0);

export function b64(bytes) {
  let s = "";
  for (let i = 0; i < bytes.length; i += 8192) s += String.fromCharCode(...bytes.subarray(i, i + 8192));
  return btoa(s);
}
export const unb64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

export const newSeed = () => randomBytes(32);
export const signPub = (seed) => ed25519.getPublicKey(seed);
export const boxPub = (seed) => xwing.getPublicKey(seed);
export const sign = (seed, text) => b64(ed25519.sign(utf8(text), seed));
const verify = (sig, msg, pub) => { try { return ed25519.verify(sig, msg, pub, { zip215: false }); } catch { return false; } };

export function makeCard(signSeed, boxSeed, name, ts) {
  const boxKey = b64(boxPub(boxSeed));
  return { signKey: b64(signPub(signSeed)), boxKey, name, ts, sig: sign(signSeed, `LDC1-card\n${boxKey}\n${ts}\n${name}`) };
}
export const checkCard = (c) => verify(unb64(c.sig), utf8(`LDC1-card\n${c.boxKey}\n${c.ts}\n${c.name}`), unb64(c.signKey));
export const joinProof = (nonce, code, signKey) => hex(hmac(sha256, utf8(code), utf8(`LDC1-join\n${nonce}\n${signKey}`)));

export function safetyNumber(a, b) {
  const [x, y] = hex(a) < hex(b) ? [a, b] : [b, a];
  const v = new DataView(sha256(cat(utf8("LDC1-safety"), x, y)).buffer);
  return [0, 4, 8, 12, 16, 20].map((i) => String(v.getUint32(i) % 100000).padStart(5, "0")).join(" ");
}

// HPKE (RFC 9180), base mode, single message: X-Wing, HKDF-SHA256, AES-256-GCM.
const SUITE = cat(utf8("HPKE"), Uint8Array.of(0x64, 0x7a, 0, 1, 0, 2));
const labExtract = (salt, label, ikm) => extract(sha256, cat(utf8("HPKE-v1"), SUITE, utf8(label), ikm), salt);
const labExpand = (prk, label, info, n) => expand(sha256, prk, cat(Uint8Array.of(n >> 8, n & 255), utf8("HPKE-v1"), SUITE, utf8(label), info), n);
function aead(shared, aad) {
  const ctx = cat(Uint8Array.of(0), labExtract(EMPTY, "psk_id_hash", EMPTY), labExtract(EMPTY, "info_hash", utf8("LDC2-msg")));
  const secret = labExtract(shared, "secret", EMPTY);
  return gcm(labExpand(secret, "key", ctx, 32), labExpand(secret, "base_nonce", ctx, 12), aad);
}

export const PRIVATE = 1, RECEIPT = 2, ROOM = 3;

// seal builds a signed envelope. to is {signKey, boxKey} as bytes, or null for the public room.
export function seal({ type, id, to, created, ttl, signSeed }, payload) {
  const plain = utf8(JSON.stringify(payload));
  const n = type === ROOM ? plain.length : ENC + plain.length + 16;
  const head = new Uint8Array(HEAD), v = new DataView(head.buffer);
  head.set(utf8("LDC2"));
  head[4] = type;
  head.set(id, 5);
  head.set(signPub(signSeed), 21);
  if (to) head.set(to.signKey, 53);
  v.setBigUint64(85, BigInt(created));
  v.setUint32(93, ttl);
  v.setUint32(97, n);
  let body = plain;
  if (type !== ROOM) {
    const { cipherText, sharedSecret } = xwing.encapsulate(to.boxKey);
    body = cat(cipherText, aead(sharedSecret, head).encrypt(plain));
  }
  const all = cat(head, body);
  return cat(all, ed25519.sign(all, signSeed));
}

// parse checks the structure and signature. It returns null for anything invalid.
export function parse(b) {
  if (b.length < HEAD + 65 || new TextDecoder().decode(b.subarray(0, 4)) !== "LDC2") return null;
  const v = new DataView(b.buffer, b.byteOffset), end = b.length - 64;
  if (v.getUint32(97) !== end - HEAD || !verify(b.subarray(end), b.subarray(0, end), b.subarray(21, 53))) return null;
  return { type: b[4], id: hex(b.subarray(5, 21)), from: hex(b.subarray(21, 53)), to: hex(b.subarray(53, 85)), created: Number(v.getBigUint64(85)), raw: b, body: b.subarray(HEAD, end) };
}

// open returns the payload, trying the current key and then the older ones.
export function open(env, boxSeeds) {
  const text = new TextDecoder();
  try {
    if (env.type === ROOM) return JSON.parse(text.decode(env.body));
  } catch { return null; }
  for (const seed of boxSeeds) {
    try {
      const shared = xwing.decapsulate(env.body.subarray(0, ENC), seed);
      return JSON.parse(text.decode(aead(shared, env.raw.subarray(0, HEAD)).decrypt(env.body.subarray(ENC))));
    } catch { /* not this key */ }
  }
  return null;
}

const ZERO = new Uint8Array(12);
export const sealFile = (key, bytes) => chacha20poly1305(key, ZERO).encrypt(bytes);
export const openFile = (key, bytes) => chacha20poly1305(key, ZERO).decrypt(bytes);
