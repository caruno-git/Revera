import {
  canonicalKeyLeasePayload,
  canonicalPayload,
  prepareAssertion,
  prepareKeyLease,
} from "./canonical.mjs";

const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder();
const ECDSA_P256_IMPORT = Object.freeze({ name: "ECDSA", namedCurve: "P-256" });
const ECDSA_P256_SIGN = Object.freeze({ name: "ECDSA", hash: "SHA-256" });
const STANDARD_B64_RE = /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/;
const BASE64URL_RE = /^[A-Za-z0-9_-]+={0,2}$/;

function getSubtle() {
  const subtle = globalThis.crypto?.subtle;
  if (!subtle) {
    throw new Error("webcrypto_unavailable");
  }
  return subtle;
}

export function utf8ToBytes(str) {
  return textEncoder.encode(String(str ?? ""));
}

export function bytesToUtf8(bytes) {
  return textDecoder.decode(bytes);
}

export function bytesToBase64(bytes) {
  const view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < view.length; i += chunkSize) {
    const slice = view.subarray(i, Math.min(i + chunkSize, view.length));
    binary += String.fromCharCode.apply(null, slice);
  }
  return globalThis.btoa(binary);
}

export function base64ToBytes(input) {
  if (typeof input !== "string") {
    throw new Error("invalid_base64");
  }
  const cleaned = input.replace(/\s+/g, "");
  if (cleaned.length === 0) return new Uint8Array(0);
  if (!STANDARD_B64_RE.test(cleaned)) {
    throw new Error("invalid_base64");
  }
  const binary = globalThis.atob(cleaned);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    out[i] = binary.charCodeAt(i);
  }
  return out;
}

export function bytesToBase64Url(bytes) {
  return bytesToBase64(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export function base64UrlToBytes(input) {
  if (typeof input !== "string") {
    throw new Error("invalid_base64url");
  }
  const trimmed = input.trim();
  if (trimmed.length === 0) return new Uint8Array(0);
  if (!BASE64URL_RE.test(trimmed)) {
    throw new Error("invalid_base64url");
  }
  const hasPad = trimmed.includes("=");
  if (hasPad && trimmed.length % 4 !== 0) {
    throw new Error("invalid_base64url");
  }
  const unpadded = trimmed.replace(/=+$/, "");
  if (unpadded.length % 4 === 1) {
    throw new Error("invalid_base64url");
  }
  const padLen = (4 - (unpadded.length % 4)) % 4;
  const standard = unpadded.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat(padLen);
  return base64ToBytes(standard);
}

export function constantTimeEqualBytes(a, b) {
  if (!(a instanceof Uint8Array) || !(b instanceof Uint8Array)) return false;
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i += 1) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

export async function timingSafeTokenEqualAsync(provided, expected) {
  if (typeof provided !== "string" || typeof expected !== "string" || !provided || !expected) {
    return false;
  }
  const subtle = getSubtle();
  const [digestA, digestB] = await Promise.all([
    subtle.digest("SHA-256", utf8ToBytes(provided)),
    subtle.digest("SHA-256", utf8ToBytes(expected)),
  ]);
  return constantTimeEqualBytes(new Uint8Array(digestA), new Uint8Array(digestB));
}

function encodeDerInteger(bytes) {
  let offset = 0;
  while (offset < bytes.length - 1 && bytes[offset] === 0) {
    offset += 1;
  }
  const needPad = (bytes[offset] & 0x80) !== 0;
  const len = bytes.length - offset + (needPad ? 1 : 0);
  const out = new Uint8Array(2 + len);
  out[0] = 0x02;
  out[1] = len;
  let pos = 2;
  if (needPad) {
    out[pos] = 0x00;
    pos += 1;
  }
  out.set(bytes.subarray(offset), pos);
  return out;
}

export function p1363ToDer(sig, partLen = 32) {
  if (!(sig instanceof Uint8Array) || sig.length !== partLen * 2) {
    throw new Error("invalid_p1363_signature");
  }
  const r = encodeDerInteger(sig.subarray(0, partLen));
  const s = encodeDerInteger(sig.subarray(partLen, partLen * 2));
  const seqLen = r.length + s.length;
  const out = new Uint8Array(2 + seqLen);
  out[0] = 0x30;
  out[1] = seqLen;
  out.set(r, 2);
  out.set(s, 2 + r.length);
  return out;
}

function decodeDerInteger(der, offset, partLen) {
  if (offset + 2 > der.length || der[offset] !== 0x02) return null;
  const len = der[offset + 1];
  if (len === 0 || (len & 0x80) !== 0) return null;
  const start = offset + 2;
  const end = start + len;
  if (end > der.length) return null;
  if ((der[start] & 0x80) !== 0) return null;
  if (len > 1 && der[start] === 0x00 && (der[start + 1] & 0x80) === 0) return null;
  let valStart = start;
  let valLen = len;
  if (der[valStart] === 0x00 && valLen > 1) {
    valStart += 1;
    valLen -= 1;
  }
  if (valLen > partLen) return null;
  const out = new Uint8Array(partLen);
  out.set(der.subarray(valStart, valStart + valLen), partLen - valLen);
  return { bytes: out, nextOffset: end };
}

export function derToP1363(der, partLen = 32) {
  if (!(der instanceof Uint8Array) || der.length < 8 || der[0] !== 0x30) return null;
  const seqLen = der[1];
  if ((seqLen & 0x80) !== 0 || 2 + seqLen !== der.length) return null;
  const r = decodeDerInteger(der, 2, partLen);
  if (!r) return null;
  const s = decodeDerInteger(der, r.nextOffset, partLen);
  if (!s || s.nextOffset !== der.length) return null;
  const out = new Uint8Array(partLen * 2);
  out.set(r.bytes, 0);
  out.set(s.bytes, partLen);
  return out;
}

export function createKeyCache(importer) {
  let cachedInput = null;
  let cachedPromise = null;
  return (input) => {
    const normalized = String(input ?? "").trim();
    if (!normalized) {
      return Promise.reject(new Error("missing_key"));
    }
    if (cachedPromise && cachedInput === normalized) {
      return cachedPromise;
    }
    const promise = Promise.resolve()
      .then(() => importer(normalized))
      .catch((err) => {
        if (cachedPromise === promise) {
          cachedInput = null;
          cachedPromise = null;
        }
        throw err;
      });
    cachedInput = normalized;
    cachedPromise = promise;
    return promise;
  };
}

export async function importEcdsaPrivateKey(privateKeyB64) {
  const der = base64ToBytes(String(privateKeyB64 ?? "").trim());
  return getSubtle().importKey("pkcs8", der, ECDSA_P256_IMPORT, false, ["sign"]);
}

export async function importEcdsaPublicKey(publicKeyB64) {
  const der = base64ToBytes(String(publicKeyB64 ?? "").trim());
  return getSubtle().importKey("spki", der, ECDSA_P256_IMPORT, false, ["verify"]);
}

export async function generateEcdsaP256KeyPair() {
  const subtle = getSubtle();
  const pair = await subtle.generateKey(ECDSA_P256_IMPORT, true, ["sign", "verify"]);
  const [pkcs8, spki] = await Promise.all([
    subtle.exportKey("pkcs8", pair.privateKey),
    subtle.exportKey("spki", pair.publicKey),
  ]);
  return {
    privateKey: pair.privateKey,
    publicKey: pair.publicKey,
    privateKeyB64: bytesToBase64(new Uint8Array(pkcs8)),
    publicKeyB64: bytesToBase64(new Uint8Array(spki)),
  };
}

export async function signPayloadEcdsaDer(payload, privateKeyOrB64) {
  const key = typeof privateKeyOrB64 === "string"
    ? await importEcdsaPrivateKey(privateKeyOrB64)
    : privateKeyOrB64;
  const rawSig = await getSubtle().sign(ECDSA_P256_SIGN, key, utf8ToBytes(payload));
  return bytesToBase64(p1363ToDer(new Uint8Array(rawSig), 32));
}

export async function verifyPayloadEcdsaDer(payload, signatureB64, publicKeyOrB64) {
  try {
    const derSig = base64ToBytes(String(signatureB64 ?? "").trim());
    const p1363Sig = derToP1363(derSig, 32);
    if (!p1363Sig) return false;
    const key = typeof publicKeyOrB64 === "string"
      ? await importEcdsaPublicKey(publicKeyOrB64)
      : publicKeyOrB64;
    return await getSubtle().verify(ECDSA_P256_SIGN, key, p1363Sig, utf8ToBytes(payload));
  } catch {
    return false;
  }
}

export async function signAssertionWeb({
  userId,
  perks,
  badges,
  ttlSeconds,
  privateKeyB64,
  privateKey,
  publicKeyB64,
  now = Date.now(),
}) {
  const { payload, ...fields } = prepareAssertion({ userId, perks, badges, ttlSeconds, now });
  const signature = await signPayloadEcdsaDer(payload, privateKey || privateKeyB64);
  return {
    ...fields,
    publicKey: String(publicKeyB64 ?? "").trim(),
    signature,
  };
}

export async function verifyAssertionWeb(assertion, expectedPublicKeyB64 = assertion?.publicKey) {
  if (!assertion || typeof assertion !== "object") return false;
  if (!expectedPublicKeyB64 || !assertion.signature || !assertion.userId) return false;
  const payload = canonicalPayload(assertion);
  return verifyPayloadEcdsaDer(payload, assertion.signature, expectedPublicKeyB64);
}

export async function signKeyLeaseWeb({
  keyId,
  deviceId,
  telegramUserId,
  issuedAt,
  activatedAt,
  expiresAt,
  privateKeyB64,
  privateKey,
  publicKeyB64,
  now = Date.now(),
}) {
  const { payload, ...fields } = prepareKeyLease({
    keyId,
    deviceId,
    telegramUserId,
    issuedAt,
    activatedAt,
    expiresAt,
    now,
  });
  const signature = await signPayloadEcdsaDer(payload, privateKey || privateKeyB64);
  return {
    ...fields,
    publicKey: String(publicKeyB64 ?? "").trim(),
    signature,
  };
}

export async function verifyKeyLeaseWeb(lease, expectedPublicKeyB64 = lease?.publicKey) {
  if (!lease || typeof lease !== "object") return false;
  if (lease.version !== 1 || !expectedPublicKeyB64 || !lease.signature || !lease.keyId || !lease.deviceId) {
    return false;
  }
  const payload = canonicalKeyLeasePayload(lease);
  return verifyPayloadEcdsaDer(payload, lease.signature, expectedPublicKeyB64);
}
