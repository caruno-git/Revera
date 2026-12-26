import crypto from "node:crypto";
import fs from "node:fs";
import fsp from "node:fs/promises";
import http from "node:http";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import {
  ensureEnv,
  importPrivateKey,
  normalizeBadge,
  sanitizeField,
  signAssertion,
  signKeyLease,
  timingSafeTokenEqual,
} from "./crypto.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const MAX_BODY_BYTES = 16384;
const MAX_LOG_BYTES = 5 * 1024 * 1024;
const MAX_RATE_LIMIT_BUCKETS = 10_000;
const FORBIDDEN_KEYS = new Set(["__proto__", "constructor", "prototype"]);
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DESKTOP_KEY_RE = /^[A-Z0-9._-]{4,128}$/;
const DEVICE_ID_RE = /^[A-Za-z0-9._:-]{8,128}$/;
const MIN_YOTO_DURATION_SECONDS = 3600;
const MAX_YOTO_DURATION_SECONDS = 31_536_000;

function isValidUserId(userId) {
  return Boolean(userId) && !userId.includes("/") && userId !== "." && userId !== ".." && !FORBIDDEN_KEYS.has(userId);
}

function isValidDesktopKey(key) {
  return Boolean(key) && DESKTOP_KEY_RE.test(key) && !FORBIDDEN_KEYS.has(key.toLowerCase());
}

function isValidDeviceId(deviceId) {
  return Boolean(deviceId) && DEVICE_ID_RE.test(deviceId) && !FORBIDDEN_KEYS.has(deviceId.toLowerCase());
}

function generateDesktopKey() {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = crypto.randomBytes(12);
  let out = "RVRA-";
  for (let i = 0; i < 12; i += 1) {
    if (i > 0 && i % 4 === 0) out += "-";
    out += alphabet[bytes[i] & 31];
  }
  return out;
}

function readBearerToken(req) {
  const auth = req.headers.authorization || "";
  if (!auth.startsWith("Bearer ")) return "";
  return auth.slice(7).trim();
}

function parseYotoIssueInput(req, body) {
  const rawHeader = Array.isArray(req.headers["idempotency-key"])
    ? req.headers["idempotency-key"][0]
    : req.headers["idempotency-key"];
  const idempotencyKey = typeof rawHeader === "string" ? rawHeader.trim() : "";
  if (!UUID_RE.test(idempotencyKey)) {
    return { error: "invalid_idempotency_key" };
  }
  const requestIdRaw = typeof body.request_id === "string" ? body.request_id.trim() : "";
  if (!UUID_RE.test(requestIdRaw) || requestIdRaw.toLowerCase() !== idempotencyKey.toLowerCase()) {
    return { error: "request_id_mismatch" };
  }
  const userId = body.user_id;
  if (typeof userId !== "number" || !Number.isSafeInteger(userId) || userId < 1) {
    return { error: "invalid_user_id" };
  }
  const durationSeconds = body.duration_seconds;
  if (
    typeof durationSeconds !== "number" ||
    !Number.isInteger(durationSeconds) ||
    durationSeconds < MIN_YOTO_DURATION_SECONDS ||
    durationSeconds > MAX_YOTO_DURATION_SECONDS ||
    durationSeconds % 3600 !== 0
  ) {
    return { error: "invalid_duration_seconds" };
  }
  return {
    requestId: requestIdRaw.toLowerCase(),
    userId: String(userId),
    durationSeconds,
  };
}

function toNullProtoMap(raw) {
  const out = Object.create(null);
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return out;
  for (const key of Object.keys(raw)) {
    if (!FORBIDDEN_KEYS.has(key)) {
      out[key] = raw[key];
    }
  }
  return out;
}

function createRateLimiter(windowMs, maxRequests, maxBuckets = MAX_RATE_LIMIT_BUCKETS) {
  const buckets = new Map();
  let lastPrune = Date.now();
  return (key, now = Date.now()) => {
    if (now - lastPrune > windowMs) {
      for (const [k, entry] of buckets) {
        if (now >= entry.resetAt) buckets.delete(k);
      }
      lastPrune = now;
    }
    let entry = buckets.get(key);
    if (!entry || now >= entry.resetAt) {
      if (!entry && buckets.size >= maxBuckets) {
        for (const [k, v] of buckets) {
          if (now >= v.resetAt) buckets.delete(k);
        }
        while (buckets.size >= maxBuckets) {
          const oldest = buckets.keys().next().value;
          if (oldest === undefined) break;
          buckets.delete(oldest);
        }
      }
      entry = { count: 0, resetAt: now + windowMs };
      buckets.set(key, entry);
    }
    entry.count += 1;
    if (entry.count > maxRequests) {
      return { allowed: false, retryAfterSec: Math.max(1, Math.ceil((entry.resetAt - now) / 1000)) };
    }
    return { allowed: true, retryAfterSec: 0 };
  };
}

function getClientIp(req, trustedProxyHops = 0) {
  const remote = req.socket?.remoteAddress || "unknown";
  const isLoopback = remote === "127.0.0.1" || remote === "::1" || remote === "::ffff:127.0.0.1";
  if (isLoopback && trustedProxyHops > 0) {
    const xff = req.headers["x-forwarded-for"];
    if (typeof xff === "string" && xff.trim()) {
      const parts = xff.split(",").map((s) => s.trim()).filter(Boolean);
      if (parts.length > 0) {
        return parts[Math.max(0, parts.length - trustedProxyHops)];
      }
    }
  }
  return remote;
}

function generateCode() {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = crypto.randomBytes(8);
  let out = "ORPH-";
  for (let i = 0; i < 8; i += 1) {
    if (i === 4) out += "-";
    out += alphabet[bytes[i] % alphabet.length];
  }
  return out;
}

function loadStore(storePath) {
  if (!fs.existsSync(storePath)) {
    return {
      users: Object.create(null),
      codes: Object.create(null),
      desktopKeys: Object.create(null),
      yotoRequests: Object.create(null),
    };
  }
  try {
    const parsed = JSON.parse(fs.readFileSync(storePath, "utf8"));
    return {
      users: toNullProtoMap(parsed?.users),
      codes: toNullProtoMap(parsed?.codes),
      desktopKeys: toNullProtoMap(parsed?.desktopKeys),
      yotoRequests: toNullProtoMap(parsed?.yotoRequests),
    };
  } catch {
    return {
      users: Object.create(null),
      codes: Object.create(null),
      desktopKeys: Object.create(null),
      yotoRequests: Object.create(null),
    };
  }
}

async function writeStoreAtomic(storePath, serialized) {
  await fsp.mkdir(path.dirname(storePath), { recursive: true });
  const tmp = `${storePath}.tmp.${process.pid}.${Date.now()}.${crypto.randomBytes(4).toString("hex")}`;
  await fsp.writeFile(tmp, serialized, "utf8");
  await fsp.rename(tmp, storePath);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    let settled = false;
    req.on("data", (chunk) => {
      if (settled) return;
      total += chunk.length;
      if (total > MAX_BODY_BYTES) {
        settled = true;
        req.pause();
        reject(Object.assign(new Error("payload_too_large"), { status: 413 }));
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (settled) return;
      settled = true;
      if (chunks.length === 0) {
        resolve({});
        return;
      }
      try {
        const parsed = JSON.parse(Buffer.concat(chunks).toString("utf8"));
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
          reject(Object.assign(new Error("invalid_json"), { status: 400 }));
          return;
        }
        resolve(parsed);
      } catch {
        reject(Object.assign(new Error("invalid_json"), { status: 400 }));
      }
    });
    req.on("error", (err) => {
      if (settled) return;
      settled = true;
      reject(err);
    });
  });
}

function sendJson(res, status, body, extraHeaders = {}) {
  const raw = JSON.stringify(body);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(raw, "utf8"),
    "Cache-Control": "no-store",
    ...extraHeaders,
  });
  res.end(raw);
}

function mergeBadge(user, badge) {
  const next = Array.isArray(user.badges) ? user.badges.filter((b) => b.id !== badge.id) : [];
  next.push(badge);
  user.badges = next;
}

function parseCodeOptions(body) {
  const badge = normalizeBadge(body.badge || {}, body.badge?.id || "supporter");
  const perks = body.perks !== false;
  const maxUsesNum = Number.parseInt(String(body.maxUses ?? 1), 10);
  const maxUses = Number.isFinite(maxUsesNum) && maxUsesNum > 0 ? maxUsesNum : 1;
  const hoursNum = body.expiresInHours == null ? null : Number(body.expiresInHours);
  const expiresAt = hoursNum != null && Number.isFinite(hoursNum) && hoursNum > 0
    ? Date.now() + Math.round(hoursNum * 3600_000)
    : null;
  return { badge, perks, usesLeft: maxUses, maxUses, expiresAt, redeemedBy: [] };
}

export async function startServer(opts = {}) {
  const envPath = opts.envPath || path.join(HERE, ".env");
  const dataDir = opts.dataDir || path.join(HERE, "data");
  const logFile = opts.logFile || path.join(HERE, "logs", "badge-server.log");
  const storePath = path.join(dataDir, "store.json");

  const cfg = ensureEnv(envPath);
  const privateKeyObj = importPrivateKey(cfg.privateKeyB64);
  const host = opts.host ?? cfg.host;
  const port = opts.port ?? cfg.port;
  const nowFn = typeof opts.now === "function" ? opts.now : () => Date.now();
  const yotoSecret = String(opts.yotoSecret ?? cfg.yotoSecret ?? "").trim();
  const parsedMaxDevices = Number.parseInt(String(opts.yotoMaxDevices ?? cfg.yotoMaxDevices ?? 1), 10);
  const yotoMaxDevices = Number.isFinite(parsedMaxDevices) && parsedMaxDevices >= 1 ? parsedMaxDevices : 1;
  const store = loadStore(storePath);
  const rl = opts.rateLimit || {};
  const parsedHops = Number.parseInt(String(opts.trustedProxyHops ?? process.env.BADGE_TRUSTED_PROXY_HOPS ?? "0"), 10);
  const trustedProxyHops = Number.isFinite(parsedHops) && parsedHops > 0 ? parsedHops : 0;
  const checkPublicLimit = createRateLimiter(rl.windowMs ?? 60_000, rl.publicMax ?? 120);
  const checkRedeemLimit = createRateLimiter(rl.windowMs ?? 60_000, rl.redeemMax ?? 15);
  const checkAdminLimit = createRateLimiter(rl.windowMs ?? 60_000, rl.adminMax ?? 60);
  const checkAdminFailLimit = createRateLimiter(rl.windowMs ?? 60_000, rl.adminFailMax ?? 10);
  const checkYotoLimit = createRateLimiter(rl.windowMs ?? 60_000, rl.yotoMax ?? 120);
  const checkYotoFailLimit = createRateLimiter(rl.windowMs ?? 60_000, rl.yotoFailMax ?? 15);
  const checkKeyActivateLimit = createRateLimiter(rl.windowMs ?? 60_000, rl.keyActivateMax ?? 20);

  let storeWriteQueue = Promise.resolve();
  const saveStore = () => {
    const serialized = JSON.stringify(store, null, 2);
    const job = storeWriteQueue.then(() => writeStoreAtomic(storePath, serialized));
    storeWriteQueue = job.catch(() => {});
    return job;
  };

  await fsp.mkdir(path.dirname(logFile), { recursive: true });
  let logWriteQueue = Promise.resolve();
  const writeLog = (msg) => {
    const line = `${new Date().toISOString()} ${msg}\n`;
    logWriteQueue = logWriteQueue
      .then(async () => {
        try {
          const st = await fsp.stat(logFile);
          if (st.size >= MAX_LOG_BYTES) {
            await fsp.rename(logFile, `${logFile}.1`);
          }
        } catch {
        }
        await fsp.appendFile(logFile, line, "utf8");
      })
      .catch(() => {});
  };

  const signFor = (userId) => {
    const entry = Object.hasOwn(store.users, userId) ? store.users[userId] : null;
    return signAssertion({
      userId,
      perks: Boolean(entry?.perks),
      badges: entry?.badges || [],
      ttlSeconds: cfg.ttlSeconds,
      privateKeyObj,
      publicKeyB64: cfg.publicKeyB64,
      now: nowFn(),
    });
  };

  const signLeaseFor = (entry, deviceId, now) =>
    signKeyLease({
      keyId: entry.key,
      deviceId,
      telegramUserId: entry.telegramUserId || "",
      issuedAt: entry.issuedAt,
      activatedAt: entry.activatedAt || now,
      expiresAt: entry.expiresAt,
      privateKeyObj,
      publicKeyB64: cfg.publicKeyB64,
      now,
    });

  const isAuthorized = (req) => {
    const token = readBearerToken(req);
    if (!token) return false;
    return timingSafeTokenEqual(token, cfg.adminToken);
  };

  const isYotoAuthorized = (req) => {
    if (!yotoSecret) return false;
    const token = readBearerToken(req);
    if (!token) return false;
    return timingSafeTokenEqual(token, yotoSecret);
  };

  const allocateUniqueDesktopKey = (customKey = "") => {
    if (customKey) {
      if (!isValidDesktopKey(customKey)) return null;
      if (Object.hasOwn(store.desktopKeys, customKey)) return null;
      if (yotoSecret && (customKey.includes(yotoSecret) || yotoSecret.includes(customKey))) return null;
      return customKey;
    }
    for (let i = 0; i < 16; i += 1) {
      const candidate = generateDesktopKey();
      if (Object.hasOwn(store.desktopKeys, candidate)) continue;
      if (yotoSecret && (candidate.includes(yotoSecret) || yotoSecret.includes(candidate))) continue;
      return candidate;
    }
    return null;
  };

  const server = http.createServer(async (req, res) => {
    try {
      const parsedUrl = new URL(req.url || "/", "http://127.0.0.1");
      const pathname = parsedUrl.pathname;
      const method = req.method || "GET";
      const clientIp = getClientIp(req, trustedProxyHops);

      if (method === "GET" && pathname === "/health") {
        sendJson(res, 200, { ok: true, publicKey: cfg.publicKeyB64, yotoEnabled: Boolean(yotoSecret) });
        return;
      }

      if (method === "POST" && (pathname === "/api/v1/yoto/issue" || pathname === "/issue")) {
        const now = nowFn();
        const yotoLimit = checkYotoLimit(clientIp, now);
        if (!yotoLimit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(yotoLimit.retryAfterSec) });
          return;
        }
        if (!isYotoAuthorized(req)) {
          const failLimit = checkYotoFailLimit(clientIp, now);
          if (!failLimit.allowed) {
            sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(failLimit.retryAfterSec) });
            return;
          }
          sendJson(res, 401, { error: "unauthorized" });
          return;
        }
        const body = await readJsonBody(req);
        const parsed = parseYotoIssueInput(req, body);
        if (parsed.error) {
          sendJson(res, 400, { error: parsed.error });
          return;
        }
        const { requestId, userId, durationSeconds } = parsed;
        if (Object.hasOwn(store.yotoRequests, requestId)) {
          const existing = store.yotoRequests[requestId];
          if (existing.userId !== userId || existing.durationSeconds !== durationSeconds) {
            sendJson(res, 409, { error: "idempotency_conflict" });
            return;
          }
          sendJson(res, 200, { key: existing.key });
          return;
        }
        const key = allocateUniqueDesktopKey();
        if (!key) {
          sendJson(res, 503, { error: "key_generation_failed" });
          return;
        }
        const keyEntry = {
          key,
          source: "yoto",
          requestId,
          telegramUserId: userId,
          durationSeconds,
          issuedAt: now,
          expiresAt: now + durationSeconds * 1000,
          activatedAt: null,
          maxDevices: yotoMaxDevices,
          boundDevices: [],
          revoked: false,
          revokedAt: null,
        };
        const reqEntry = {
          requestId,
          userId,
          durationSeconds,
          key,
          issuedAt: now,
        };
        store.desktopKeys[key] = keyEntry;
        store.yotoRequests[requestId] = reqEntry;
        try {
          await saveStore();
        } catch (err) {
          delete store.desktopKeys[key];
          delete store.yotoRequests[requestId];
          writeLog(`yoto-issue-error requestId=${requestId} msg=${err?.message || err}`);
          sendJson(res, 503, { error: "storage_unavailable" });
          return;
        }
        writeLog(`yoto-issue requestId=${requestId} userId=${userId} duration=${durationSeconds} keyPrefix=${key.slice(0, 9)}`);
        sendJson(res, 200, { key });
        return;
      }

      if (method === "POST" && (pathname === "/api/v1/keys/activate" || pathname === "/api/v1/keys/verify")) {
        const now = nowFn();
        const isActivate = pathname === "/api/v1/keys/activate";
        const limit = isActivate ? checkKeyActivateLimit(clientIp, now) : checkPublicLimit(clientIp, now);
        if (!limit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(limit.retryAfterSec) });
          return;
        }
        const body = await readJsonBody(req);
        const key = sanitizeField(body.key, 128).toUpperCase();
        const deviceId = sanitizeField(body.deviceId, 128);
        if (!isValidDesktopKey(key) || !isValidDeviceId(deviceId)) {
          sendJson(res, 400, { error: "invalid_fields" });
          return;
        }
        const entry = Object.hasOwn(store.desktopKeys, key) ? store.desktopKeys[key] : null;
        if (!entry) {
          sendJson(res, 404, { error: "invalid_key" });
          return;
        }
        if (entry.revoked) {
          sendJson(res, 403, { error: "key_revoked" });
          return;
        }
        if (now >= entry.expiresAt) {
          sendJson(res, 410, { error: "key_expired" });
          return;
        }
        const boundDevices = Array.isArray(entry.boundDevices) ? entry.boundDevices : (entry.boundDevices = []);
        const maxDevices = Number.isFinite(Number(entry.maxDevices)) && Number(entry.maxDevices) >= 1 ? Number(entry.maxDevices) : 1;
        let mutated = false;
        if (!boundDevices.includes(deviceId)) {
          if (!isActivate || boundDevices.length >= maxDevices) {
            sendJson(res, 409, { error: "key_bound_other_device" });
            return;
          }
          boundDevices.push(deviceId);
          if (!entry.activatedAt) {
            entry.activatedAt = now;
          }
          mutated = true;
        } else if (!entry.activatedAt) {
          entry.activatedAt = now;
          mutated = true;
        }
        if (mutated) {
          await saveStore();
          writeLog(`key-activate keyPrefix=${key.slice(0, 9)} device=${deviceId.slice(0, 12)} bound=${boundDevices.length}/${maxDevices}`);
        }
        sendJson(res, 200, signLeaseFor(entry, deviceId, now));
        return;
      }

      if (method === "GET" && pathname.startsWith("/api/v1/badges/")) {
        const limit = checkPublicLimit(clientIp);
        if (!limit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(limit.retryAfterSec) });
          return;
        }
        const rawUserId = pathname.slice("/api/v1/badges/".length);
        let userId = "";
        try {
          userId = sanitizeField(decodeURIComponent(rawUserId), 128);
        } catch {
          sendJson(res, 400, { error: "invalid_user_id" });
          return;
        }
        if (!isValidUserId(userId)) {
          sendJson(res, 400, { error: "invalid_user_id" });
          return;
        }
        sendJson(res, 200, signFor(userId));
        return;
      }

      if (method === "POST" && pathname === "/api/v1/badges/redeem") {
        const limit = checkRedeemLimit(clientIp);
        if (!limit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(limit.retryAfterSec) });
          return;
        }
        const body = await readJsonBody(req);
        const userId = sanitizeField(body.userId, 128);
        const code = sanitizeField(body.code, 64).toUpperCase();
        if (!userId || !code) {
          sendJson(res, 400, { error: "missing_fields" });
          return;
        }
        if (!isValidUserId(userId)) {
          sendJson(res, 400, { error: "invalid_user_id" });
          return;
        }
        const entry = Object.hasOwn(store.codes, code) ? store.codes[code] : null;
        if (!entry) {
          sendJson(res, 404, { error: "invalid_code" });
          return;
        }
        if (entry.expiresAt && Date.now() > entry.expiresAt) {
          sendJson(res, 410, { error: "code_expired" });
          return;
        }
        const redeemedBy = Array.isArray(entry.redeemedBy) ? entry.redeemedBy : (entry.redeemedBy = []);
        if (!redeemedBy.includes(userId)) {
          if (entry.usesLeft <= 0) {
            sendJson(res, 409, { error: "code_exhausted" });
            return;
          }
          entry.usesLeft -= 1;
          redeemedBy.push(userId);
        }
        const user = Object.hasOwn(store.users, userId)
          ? store.users[userId]
          : (store.users[userId] = { perks: false, badges: [] });
        user.perks = Boolean(user.perks || entry.perks);
        if (entry.badge) {
          mergeBadge(user, normalizeBadge(entry.badge, entry.badge.id || "supporter"));
        }
        await saveStore();
        writeLog(`redeem user=${userId} code=${code} usesLeft=${entry.usesLeft}`);
        sendJson(res, 200, signFor(userId));
        return;
      }

      if (pathname.startsWith("/api/v1/admin/")) {
        const adminLimit = checkAdminLimit(clientIp);
        if (!adminLimit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(adminLimit.retryAfterSec) });
          return;
        }
        if (!isAuthorized(req)) {
          const failLimit = checkAdminFailLimit(clientIp);
          if (!failLimit.allowed) {
            sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(failLimit.retryAfterSec) });
            return;
          }
          sendJson(res, 401, { error: "unauthorized" });
          return;
        }

        if (method === "GET" && pathname === "/api/v1/admin/users") {
          sendJson(res, 200, { users: store.users, codes: store.codes });
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/grant") {
          const body = await readJsonBody(req);
          const userId = sanitizeField(body.userId, 128);
          if (!isValidUserId(userId)) {
            sendJson(res, 400, { error: "invalid_user_id" });
            return;
          }
          const user = Object.hasOwn(store.users, userId)
            ? store.users[userId]
            : (store.users[userId] = { perks: false, badges: [] });
          if (typeof body.perks === "boolean") {
            user.perks = body.perks;
          } else if (body.perks === undefined && !user.perks) {
            user.perks = true;
          }
          if (body.badge) {
            mergeBadge(user, normalizeBadge(body.badge, body.badge.id || "supporter"));
          }
          await saveStore();
          writeLog(`grant user=${userId} perks=${user.perks} badges=${user.badges.length}`);
          sendJson(res, 200, signFor(userId));
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/revoke") {
          const body = await readJsonBody(req);
          const userId = sanitizeField(body.userId, 128);
          const badgeId = sanitizeField(body.badgeId || "", 32).toLowerCase();
          if (!isValidUserId(userId)) {
            sendJson(res, 400, { error: "invalid_user_id" });
            return;
          }
          if (!badgeId || badgeId === "*") {
            delete store.users[userId];
          } else if (Object.hasOwn(store.users, userId)) {
            store.users[userId].badges = (store.users[userId].badges || []).filter((b) => b.id !== badgeId);
            if (store.users[userId].badges.length === 0 && !store.users[userId].perks) {
              delete store.users[userId];
            }
          }
          await saveStore();
          writeLog(`revoke user=${userId} badgeId=${badgeId || "*"}`);
          sendJson(res, 200, signFor(userId));
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/codes") {
          const body = await readJsonBody(req);
          let code = sanitizeField(body.code || "", 64).toUpperCase().replace(/[^A-Z0-9_-]/g, "");
          if (code && FORBIDDEN_KEYS.has(code.toLowerCase())) {
            sendJson(res, 400, { error: "invalid_code" });
            return;
          }
          if (!code) {
            do {
              code = generateCode();
            } while (Object.hasOwn(store.codes, code));
          }
          const entry = parseCodeOptions(body);
          store.codes[code] = entry;
          await saveStore();
          writeLog(`code-create code=${code} maxUses=${entry.maxUses} perks=${entry.perks}`);
          sendJson(res, 201, { code, ...entry });
          return;
        }

        if (method === "GET" && pathname === "/api/v1/admin/keys") {
          sendJson(res, 200, { keys: store.desktopKeys, yotoRequests: store.yotoRequests });
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/keys/create") {
          const now = nowFn();
          const body = await readJsonBody(req);
          const requestedKey = sanitizeField(body.key || "", 128).toUpperCase().replace(/[^A-Z0-9._-]/g, "");
          if (requestedKey && !isValidDesktopKey(requestedKey)) {
            sendJson(res, 400, { error: "invalid_key" });
            return;
          }
          const durationHoursNum = Number(body.durationHours ?? 24);
          if (!Number.isFinite(durationHoursNum) || durationHoursNum <= 0 || durationHoursNum > 87600) {
            sendJson(res, 400, { error: "invalid_duration_hours" });
            return;
          }
          const maxDevicesNum = Number.parseInt(String(body.maxDevices ?? yotoMaxDevices), 10);
          const maxDevices = Number.isFinite(maxDevicesNum) && maxDevicesNum >= 1 ? maxDevicesNum : yotoMaxDevices;
          const key = allocateUniqueDesktopKey(requestedKey);
          if (!key) {
            sendJson(res, requestedKey ? 409 : 503, { error: requestedKey ? "key_already_exists" : "key_generation_failed" });
            return;
          }
          const durationSeconds = Math.round(durationHoursNum * 3600);
          const entry = {
            key,
            source: "admin",
            requestId: null,
            telegramUserId: sanitizeField(body.telegramUserId || "", 64),
            note: sanitizeField(body.note || "", 128),
            durationSeconds,
            issuedAt: now,
            expiresAt: now + durationSeconds * 1000,
            activatedAt: null,
            maxDevices,
            boundDevices: [],
            revoked: false,
            revokedAt: null,
          };
          store.desktopKeys[key] = entry;
          await saveStore();
          writeLog(`admin-key-create keyPrefix=${key.slice(0, 9)} hours=${durationHoursNum} maxDevices=${maxDevices}`);
          sendJson(res, 201, entry);
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/keys/revoke") {
          const now = nowFn();
          const body = await readJsonBody(req);
          const targetKey = sanitizeField(body.key || "", 128).toUpperCase();
          const targetTg = sanitizeField(body.telegramUserId || "", 64);
          if (!targetKey && !targetTg) {
            sendJson(res, 400, { error: "missing_target" });
            return;
          }
          const revokedKeys = [];
          if (targetKey) {
            if (!isValidDesktopKey(targetKey)) {
              sendJson(res, 400, { error: "invalid_key" });
              return;
            }
            if (Object.hasOwn(store.desktopKeys, targetKey)) {
              store.desktopKeys[targetKey].revoked = true;
              store.desktopKeys[targetKey].revokedAt = now;
              revokedKeys.push(targetKey);
            }
          } else {
            for (const [k, entry] of Object.entries(store.desktopKeys)) {
              if (String(entry.telegramUserId || "") === targetTg && !entry.revoked) {
                entry.revoked = true;
                entry.revokedAt = now;
                revokedKeys.push(k);
              }
            }
          }
          if (revokedKeys.length > 0) {
            await saveStore();
          }
          writeLog(`admin-key-revoke count=${revokedKeys.length}`);
          sendJson(res, 200, { revokedCount: revokedKeys.length, keys: revokedKeys });
          return;
        }
      }

      sendJson(res, 404, { error: "not_found" });
    } catch (err) {
      const status = err?.status || 500;
      const code = status === 500 ? "internal_error" : err.message;
      if (status >= 500) {
        writeLog(`error status=${status} msg=${err?.message || err}`);
      }
      if (!res.headersSent) {
        sendJson(res, status, { error: code });
      }
    }
  });

  server.requestTimeout = 10_000;
  server.headersTimeout = 10_000;

  await new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(port, host, () => {
      server.off("error", reject);
      resolve();
    });
  });

  const addr = server.address();
  const actualPort = typeof addr === "object" && addr ? addr.port : port;
  const boundUrl = `http://${host === "0.0.0.0" ? "127.0.0.1" : host}:${actualPort}`;
  writeLog(`listening url=${boundUrl}`);

  return {
    server,
    config: cfg,
    port: actualPort,
    url: boundUrl,
    close: async () => {
      await new Promise((resolve) => server.close(() => resolve()));
      await Promise.allSettled([storeWriteQueue, logWriteQueue]);
    },
  };
}

if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) {
  startServer()
    .then((handle) => {
      process.stdout.write(`Revera badge server listening on ${handle.url}\n`);
      process.stdout.write(`Public key: ${handle.config.publicKeyB64}\n`);
    })
    .catch((err) => {
      process.stderr.write(`Failed to start badge server: ${err?.message || err}\n`);
      process.exitCode = 1;
    });
}
