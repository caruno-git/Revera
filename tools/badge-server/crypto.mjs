import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import {
  canonicalKeyLeasePayload,
  canonicalPayload,
  normalizeBadge,
  prepareAssertion,
  prepareKeyLease,
  sanitizeField,
} from "../badge-core/canonical.mjs";

export { canonicalKeyLeasePayload, canonicalPayload, normalizeBadge, sanitizeField };

function parseEnvFile(text) {
  const result = {};
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const eq = line.indexOf("=");
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    let val = line.slice(eq + 1).trim();
    if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
      val = val.slice(1, -1);
    }
    result[key] = val;
  }
  return result;
}

function serializeEnv(cfg) {
  return [
    `BADGE_HOST=${cfg.host}`,
    `BADGE_PORT=${cfg.port}`,
    `BADGE_SERVER_URL=${cfg.serverUrl}`,
    `BADGE_TTL_SECONDS=${cfg.ttlSeconds}`,
    `BADGE_ADMIN_TOKEN=${cfg.adminToken}`,
    `BADGE_PRIVATE_KEY_B64=${cfg.privateKeyB64}`,
    `BADGE_PUBLIC_KEY_B64=${cfg.publicKeyB64}`,
    `YOTO_KEY_DELIVERY_SECRET=${cfg.yotoSecret}`,
    `YOTO_KEY_MAX_DEVICES=${cfg.yotoMaxDevices}`,
    "",
  ].join("\n");
}

export function ensureEnv(envPath) {
  fs.mkdirSync(path.dirname(envPath), { recursive: true });
  const existing = fs.existsSync(envPath) ? parseEnvFile(fs.readFileSync(envPath, "utf8")) : {};
  let dirty = !fs.existsSync(envPath);

  const host = (existing.BADGE_HOST || "0.0.0.0").trim();
  const portNum = Number.parseInt(existing.BADGE_PORT || "8787", 10);
  const port = Number.isFinite(portNum) && portNum >= 0 && portNum <= 65535 ? portNum : 8787;
  const serverUrl = (existing.BADGE_SERVER_URL || `http://127.0.0.1:${port}`).trim().replace(/\/+$/, "");
  const ttlNum = Number.parseInt(existing.BADGE_TTL_SECONDS || "604800", 10);
  const ttlSeconds = Number.isFinite(ttlNum) && ttlNum > 0 ? ttlNum : 604800;

  let adminToken = (existing.BADGE_ADMIN_TOKEN || "").trim();
  if (!adminToken) {
    adminToken = crypto.randomBytes(32).toString("hex");
    dirty = true;
  }

  let privateKeyB64 = (existing.BADGE_PRIVATE_KEY_B64 || "").trim();
  let publicKeyB64 = (existing.BADGE_PUBLIC_KEY_B64 || "").trim();
  if (!privateKeyB64 || !publicKeyB64) {
    const pair = crypto.generateKeyPairSync("ec", {
      namedCurve: "prime256v1",
      publicKeyEncoding: { type: "spki", format: "der" },
      privateKeyEncoding: { type: "pkcs8", format: "der" },
    });
    privateKeyB64 = Buffer.from(pair.privateKey).toString("base64");
    publicKeyB64 = Buffer.from(pair.publicKey).toString("base64");
    dirty = true;
  }

  const yotoSecret = (existing.YOTO_KEY_DELIVERY_SECRET ?? process.env.YOTO_KEY_DELIVERY_SECRET ?? "").trim();
  const maxDevicesNum = Number.parseInt(existing.YOTO_KEY_MAX_DEVICES || process.env.YOTO_KEY_MAX_DEVICES || "1", 10);
  const yotoMaxDevices = Number.isFinite(maxDevicesNum) && maxDevicesNum >= 1 ? maxDevicesNum : 1;

  const cfg = { host, port, serverUrl, ttlSeconds, adminToken, privateKeyB64, publicKeyB64, yotoSecret, yotoMaxDevices };
  if (dirty) {
    const tmp = `${envPath}.tmp.${process.pid}.${Date.now()}`;
    fs.writeFileSync(tmp, serializeEnv(cfg), { encoding: "utf8", mode: 0o600 });
    fs.renameSync(tmp, envPath);
  }
  return cfg;
}

export function importPrivateKey(privateKeyB64) {
  return crypto.createPrivateKey({
    key: Buffer.from(privateKeyB64, "base64"),
    format: "der",
    type: "pkcs8",
  });
}

export function signAssertion({ userId, perks, badges, ttlSeconds, privateKeyB64, privateKeyObj, publicKeyB64, now = Date.now() }) {
  const { payload, ...fields } = prepareAssertion({ userId, perks, badges, ttlSeconds, now });
  const keyObj = privateKeyObj || importPrivateKey(privateKeyB64);
  const signature = crypto.sign("sha256", Buffer.from(payload, "utf8"), keyObj).toString("base64");
  return {
    ...fields,
    publicKey: publicKeyB64,
    signature,
  };
}

export function verifyAssertion(assertion, expectedPublicKeyB64 = assertion?.publicKey) {
  if (!assertion || typeof assertion !== "object") return false;
  if (!expectedPublicKeyB64 || !assertion.signature || !assertion.userId) return false;
  try {
    const payload = canonicalPayload(assertion);
    const keyObj = crypto.createPublicKey({
      key: Buffer.from(expectedPublicKeyB64, "base64"),
      format: "der",
      type: "spki",
    });
    return crypto.verify(
      "sha256",
      Buffer.from(payload, "utf8"),
      keyObj,
      Buffer.from(assertion.signature, "base64"),
    );
  } catch {
    return false;
  }
}

export function signKeyLease({
  keyId,
  deviceId,
  telegramUserId,
  issuedAt,
  activatedAt,
  expiresAt,
  privateKeyB64,
  privateKeyObj,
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
  const keyObj = privateKeyObj || importPrivateKey(privateKeyB64);
  const signature = crypto.sign("sha256", Buffer.from(payload, "utf8"), keyObj).toString("base64");
  return {
    ...fields,
    publicKey: publicKeyB64,
    signature,
  };
}

export function verifyKeyLease(lease, expectedPublicKeyB64 = lease?.publicKey) {
  if (!lease || typeof lease !== "object") return false;
  if (lease.version !== 1 || !expectedPublicKeyB64 || !lease.signature || !lease.keyId || !lease.deviceId) {
    return false;
  }
  try {
    const payload = canonicalKeyLeasePayload(lease);
    const keyObj = crypto.createPublicKey({
      key: Buffer.from(expectedPublicKeyB64, "base64"),
      format: "der",
      type: "spki",
    });
    return crypto.verify(
      "sha256",
      Buffer.from(payload, "utf8"),
      keyObj,
      Buffer.from(lease.signature, "base64"),
    );
  } catch {
    return false;
  }
}

export function timingSafeTokenEqual(provided, expected) {
  if (typeof provided !== "string" || typeof expected !== "string" || !provided || !expected) return false;
  const a = crypto.createHash("sha256").update(provided, "utf8").digest();
  const b = crypto.createHash("sha256").update(expected, "utf8").digest();
  return crypto.timingSafeEqual(a, b);
}
