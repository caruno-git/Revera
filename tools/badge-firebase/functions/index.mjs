import crypto from "node:crypto";
import { initializeApp } from "firebase-admin/app";
import { FieldPath, getFirestore } from "firebase-admin/firestore";
import { defineSecret } from "firebase-functions/params";
import { onRequest } from "firebase-functions/v2/https";
import {
  normalizeBadge,
  sanitizeField,
  signAssertion,
  signKeyLease,
  timingSafeTokenEqual,
} from "./crypto.mjs";

initializeApp();
const db = getFirestore();

const ADMIN_TOKEN = defineSecret("BADGE_ADMIN_TOKEN");
const PRIVATE_KEY_B64 = defineSecret("BADGE_PRIVATE_KEY_B64");
const PUBLIC_KEY_B64 = defineSecret("BADGE_PUBLIC_KEY_B64");
const YOTO_SECRET = defineSecret("YOTO_KEY_DELIVERY_SECRET");
const TTL_SECONDS = 604800;

const USERS_COL = "badges_users";
const CODES_COL = "badges_codes";
const DESKTOP_KEYS_COL = "desktop_keys";
const YOTO_REQUESTS_COL = "yoto_requests";
const FORBIDDEN_KEYS = new Set(["__proto__", "constructor", "prototype"]);
const MAX_RATE_LIMIT_BUCKETS = 10_000;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DESKTOP_KEY_RE = /^[A-Z0-9._-]{4,128}$/;
const DEVICE_ID_RE = /^[A-Za-z0-9._:-]{8,128}$/;
const MIN_YOTO_DURATION_SECONDS = 3600;
const MAX_YOTO_DURATION_SECONDS = 31_536_000;
const DEFAULT_MAX_DEVICES = 1;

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

const checkPublicLimit = createRateLimiter(60_000, 120);
const checkRedeemLimit = createRateLimiter(60_000, 15);
const checkAdminLimit = createRateLimiter(60_000, 60);
const checkAdminFailLimit = createRateLimiter(60_000, 10);
const checkYotoLimit = createRateLimiter(60_000, 120);
const checkYotoFailLimit = createRateLimiter(60_000, 15);
const checkKeyActivateLimit = createRateLimiter(60_000, 20);

function getClientIp(req) {
  const xff = req.headers?.["x-forwarded-for"];
  if (typeof xff === "string" && xff.trim()) {
    const parts = xff.split(",").map((s) => s.trim()).filter(Boolean);
    if (parts.length > 0) return parts[parts.length - 1];
  }
  return req.ip || req.socket?.remoteAddress || "unknown";
}

function isValidDocId(id) {
  return Boolean(id) && !id.includes("/") && id !== "." && id !== ".." && !FORBIDDEN_KEYS.has(id);
}

function isValidDesktopKey(key) {
  return Boolean(key) && DESKTOP_KEY_RE.test(key) && isValidDocId(key) && !FORBIDDEN_KEYS.has(key.toLowerCase());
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
  const auth = req.headers?.authorization || "";
  if (typeof auth !== "string" || !auth.startsWith("Bearer ")) return "";
  return auth.slice(7).trim();
}

function parseYotoIssueInput(req, body) {
  const rawHeader = Array.isArray(req.headers?.["idempotency-key"])
    ? req.headers["idempotency-key"][0]
    : req.headers?.["idempotency-key"];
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

function mergeBadge(badges, badge) {
  const next = Array.isArray(badges) ? badges.filter((b) => b.id !== badge.id) : [];
  next.push(badge);
  return next;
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

function sendJson(res, status, body, extraHeaders = {}) {
  res.set("Cache-Control", "no-store");
  for (const [k, v] of Object.entries(extraHeaders)) {
    res.set(k, v);
  }
  res.status(status).json(body);
}

function parseBody(req) {
  if (!req.body) return {};
  if (typeof req.body === "object" && !Array.isArray(req.body)) return req.body;
  if (typeof req.body === "string") {
    try {
      const parsed = JSON.parse(req.body);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) return parsed;
    } catch {
      throw Object.assign(new Error("invalid_json"), { status: 400 });
    }
  }
  throw Object.assign(new Error("invalid_json"), { status: 400 });
}

export const api = onRequest(
  {
    region: "europe-west1",
    maxInstances: 10,
    concurrency: 80,
    secrets: [ADMIN_TOKEN, PRIVATE_KEY_B64, PUBLIC_KEY_B64, YOTO_SECRET],
  },
  async (req, res) => {
    try {
      const pathname = req.path || "/";
      const method = req.method || "GET";
      const clientIp = getClientIp(req);
      const publicKeyB64 = PUBLIC_KEY_B64.value().trim();
      const privateKeyB64 = PRIVATE_KEY_B64.value().trim();
      const adminToken = ADMIN_TOKEN.value().trim();
      const yotoSecret = YOTO_SECRET.value().trim();

      const signFor = (userId, entry) =>
        signAssertion({
          userId,
          perks: Boolean(entry?.perks),
          badges: entry?.badges || [],
          ttlSeconds: TTL_SECONDS,
          privateKeyB64,
          publicKeyB64,
        });

      const signLeaseFor = (entry, deviceId, now) =>
        signKeyLease({
          keyId: entry.key,
          deviceId,
          telegramUserId: entry.telegramUserId || "",
          issuedAt: entry.issuedAt,
          activatedAt: entry.activatedAt || now,
          expiresAt: entry.expiresAt,
          privateKeyB64,
          publicKeyB64,
          now,
        });

      const isAuthorized = () => {
        const token = readBearerToken(req);
        if (!token) return false;
        return timingSafeTokenEqual(token, adminToken);
      };

      const isYotoAuthorized = () => {
        if (!yotoSecret) return false;
        const token = readBearerToken(req);
        if (!token) return false;
        return timingSafeTokenEqual(token, yotoSecret);
      };

      if (method === "GET" && pathname === "/health") {
        sendJson(res, 200, { ok: true, publicKey: publicKeyB64, yotoEnabled: Boolean(yotoSecret) });
        return;
      }

      if (method === "POST" && (pathname === "/api/v1/yoto/issue" || pathname === "/issue")) {
        const limit = checkYotoLimit(clientIp);
        if (!limit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(limit.retryAfterSec) });
          return;
        }
        if (!isYotoAuthorized()) {
          const failLimit = checkYotoFailLimit(clientIp);
          if (!failLimit.allowed) {
            sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(failLimit.retryAfterSec) });
            return;
          }
          sendJson(res, 401, { error: "unauthorized" });
          return;
        }
        const body = parseBody(req);
        const parsed = parseYotoIssueInput(req, body);
        if (parsed.error) {
          sendJson(res, 400, { error: parsed.error });
          return;
        }
        const { requestId, userId, durationSeconds } = parsed;
        const now = Date.now();
        const outcome = await db.runTransaction(async (tx) => {
          const reqRef = db.collection(YOTO_REQUESTS_COL).doc(requestId);
          const reqSnap = await tx.get(reqRef);
          if (reqSnap.exists) {
            const existing = reqSnap.data();
            if (String(existing.userId) !== userId || Number(existing.durationSeconds) !== durationSeconds) {
              return { status: 409, body: { error: "idempotency_conflict" } };
            }
            return { status: 200, body: { key: existing.key } };
          }
          let key = "";
          for (let i = 0; i < 8; i += 1) {
            const candidate = generateDesktopKey();
            if (yotoSecret && (candidate.includes(yotoSecret) || yotoSecret.includes(candidate))) {
              continue;
            }
            const keySnap = await tx.get(db.collection(DESKTOP_KEYS_COL).doc(candidate));
            if (!keySnap.exists) {
              key = candidate;
              break;
            }
          }
          if (!key) {
            return { status: 503, body: { error: "key_generation_failed" } };
          }
          const keyRef = db.collection(DESKTOP_KEYS_COL).doc(key);
          tx.set(keyRef, {
            key,
            source: "yoto",
            requestId,
            telegramUserId: userId,
            durationSeconds,
            issuedAt: now,
            expiresAt: now + durationSeconds * 1000,
            activatedAt: null,
            maxDevices: DEFAULT_MAX_DEVICES,
            boundDevices: [],
            revoked: false,
            revokedAt: null,
          });
          tx.set(reqRef, {
            requestId,
            userId,
            durationSeconds,
            key,
            issuedAt: now,
          });
          return { status: 200, body: { key } };
        });
        sendJson(res, outcome.status, outcome.body);
        return;
      }

      if (method === "POST" && (pathname === "/api/v1/keys/activate" || pathname === "/api/v1/keys/verify")) {
        const isActivate = pathname === "/api/v1/keys/activate";
        const limit = isActivate ? checkKeyActivateLimit(clientIp) : checkPublicLimit(clientIp);
        if (!limit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(limit.retryAfterSec) });
          return;
        }
        const body = parseBody(req);
        const key = sanitizeField(body.key, 128).toUpperCase();
        const deviceId = sanitizeField(body.deviceId, 128);
        if (!isValidDesktopKey(key) || !isValidDeviceId(deviceId)) {
          sendJson(res, 400, { error: "invalid_fields" });
          return;
        }
        const now = Date.now();
        const outcome = await db.runTransaction(async (tx) => {
          const keyRef = db.collection(DESKTOP_KEYS_COL).doc(key);
          const keySnap = await tx.get(keyRef);
          if (!keySnap.exists) {
            return { status: 404, body: { error: "invalid_key" } };
          }
          const entry = keySnap.data();
          if (entry.revoked) {
            return { status: 403, body: { error: "key_revoked" } };
          }
          if (now >= Number(entry.expiresAt)) {
            return { status: 410, body: { error: "key_expired" } };
          }
          const boundDevices = Array.isArray(entry.boundDevices) ? [...entry.boundDevices] : [];
          const maxDevices = Number.isFinite(Number(entry.maxDevices)) && Number(entry.maxDevices) >= 1
            ? Number(entry.maxDevices)
            : DEFAULT_MAX_DEVICES;
          let activatedAt = entry.activatedAt || null;
          let mutated = false;
          if (!boundDevices.includes(deviceId)) {
            if (!isActivate || boundDevices.length >= maxDevices) {
              return { status: 409, body: { error: "key_bound_other_device" } };
            }
            boundDevices.push(deviceId);
            if (!activatedAt) activatedAt = now;
            mutated = true;
          } else if (!activatedAt) {
            activatedAt = now;
            mutated = true;
          }
          if (mutated) {
            tx.update(keyRef, { boundDevices, activatedAt });
          }
          const resolvedEntry = { ...entry, key, boundDevices, activatedAt };
          return { status: 200, body: signLeaseFor(resolvedEntry, deviceId, now) };
        });
        sendJson(res, outcome.status, outcome.body);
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
        if (!isValidDocId(userId)) {
          sendJson(res, 400, { error: "invalid_user_id" });
          return;
        }
        const snap = await db.collection(USERS_COL).doc(userId).get();
        sendJson(res, 200, signFor(userId, snap.exists ? snap.data() : null));
        return;
      }

      if (method === "POST" && pathname === "/api/v1/badges/redeem") {
        const limit = checkRedeemLimit(clientIp);
        if (!limit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(limit.retryAfterSec) });
          return;
        }
        const body = parseBody(req);
        const userId = sanitizeField(body.userId, 128);
        const code = sanitizeField(body.code, 64).toUpperCase();
        if (!userId || !code) {
          sendJson(res, 400, { error: "missing_fields" });
          return;
        }
        if (!isValidDocId(userId)) {
          sendJson(res, 400, { error: "invalid_user_id" });
          return;
        }
        if (!isValidDocId(code)) {
          sendJson(res, 400, { error: "invalid_code" });
          return;
        }

        const outcome = await db.runTransaction(async (tx) => {
          const codeRef = db.collection(CODES_COL).doc(code);
          const userRef = db.collection(USERS_COL).doc(userId);
          // Firestore requires all reads in a transaction to execute before any writes.
          const [codeSnap, userSnap] = await Promise.all([tx.get(codeRef), tx.get(userRef)]);
          if (!codeSnap.exists) return { status: 404, body: { error: "invalid_code" } };

          const entry = codeSnap.data();
          if (entry.expiresAt && Date.now() > entry.expiresAt) {
            return { status: 410, body: { error: "code_expired" } };
          }

          const redeemedBy = Array.isArray(entry.redeemedBy) ? [...entry.redeemedBy] : [];
          let usesLeft = Number(entry.usesLeft ?? 0);
          if (!redeemedBy.includes(userId)) {
            if (usesLeft <= 0) {
              return { status: 409, body: { error: "code_exhausted" } };
            }
            usesLeft -= 1;
            redeemedBy.push(userId);
            tx.update(codeRef, { usesLeft, redeemedBy });
          }

          const prev = userSnap.exists ? userSnap.data() : { perks: false, badges: [] };
          const nextUser = {
            perks: Boolean(prev.perks || entry.perks),
            badges: entry.badge
              ? mergeBadge(prev.badges, normalizeBadge(entry.badge, entry.badge.id || "supporter"))
              : Array.isArray(prev.badges) ? prev.badges : [],
          };
          tx.set(userRef, nextUser);
          return { status: 200, body: signFor(userId, nextUser) };
        });

        sendJson(res, outcome.status, outcome.body);
        return;
      }

      if (pathname.startsWith("/api/v1/admin/")) {
        const adminLimit = checkAdminLimit(clientIp);
        if (!adminLimit.allowed) {
          sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(adminLimit.retryAfterSec) });
          return;
        }
        if (!isAuthorized()) {
          const failLimit = checkAdminFailLimit(clientIp);
          if (!failLimit.allowed) {
            sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(failLimit.retryAfterSec) });
            return;
          }
          sendJson(res, 401, { error: "unauthorized" });
          return;
        }

        if (method === "GET" && pathname === "/api/v1/admin/users") {
          const rawLimit = Number.parseInt(String(req.query?.limit ?? "100"), 10);
          const pageSize = Number.isFinite(rawLimit) ? Math.min(Math.max(rawLimit, 1), 500) : 100;
          const usersAfter = sanitizeField(req.query?.usersAfter || "", 128);
          const codesAfter = sanitizeField(req.query?.codesAfter || "", 64);

          let usersQuery = db.collection(USERS_COL).orderBy(FieldPath.documentId()).limit(pageSize);
          if (isValidDocId(usersAfter)) usersQuery = usersQuery.startAfter(usersAfter);

          let codesQuery = db.collection(CODES_COL).orderBy(FieldPath.documentId()).limit(pageSize);
          if (isValidDocId(codesAfter)) codesQuery = codesQuery.startAfter(codesAfter);

          const [usersSnap, codesSnap] = await Promise.all([usersQuery.get(), codesQuery.get()]);
          const users = {};
          for (const doc of usersSnap.docs) users[doc.id] = doc.data();
          const codes = {};
          for (const doc of codesSnap.docs) codes[doc.id] = doc.data();
          const nextUsersCursor = usersSnap.docs.length === pageSize ? usersSnap.docs[usersSnap.docs.length - 1].id : null;
          const nextCodesCursor = codesSnap.docs.length === pageSize ? codesSnap.docs[codesSnap.docs.length - 1].id : null;
          sendJson(res, 200, { users, codes, nextUsersCursor, nextCodesCursor });
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/grant") {
          const body = parseBody(req);
          const userId = sanitizeField(body.userId, 128);
          if (!isValidDocId(userId)) {
            sendJson(res, 400, { error: "invalid_user_id" });
            return;
          }
          const userRef = db.collection(USERS_COL).doc(userId);
          const snap = await userRef.get();
          const prev = snap.exists ? snap.data() : { perks: false, badges: [] };
          const perks = typeof body.perks === "boolean"
            ? body.perks
            : (body.perks === undefined && !prev.perks ? true : Boolean(prev.perks));
          const badges = body.badge
            ? mergeBadge(prev.badges, normalizeBadge(body.badge, body.badge.id || "supporter"))
            : (Array.isArray(prev.badges) ? prev.badges : []);
          const next = { perks, badges };
          await userRef.set(next);
          sendJson(res, 200, signFor(userId, next));
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/revoke") {
          const body = parseBody(req);
          const userId = sanitizeField(body.userId, 128);
          const badgeId = sanitizeField(body.badgeId || "", 32).toLowerCase();
          if (!isValidDocId(userId)) {
            sendJson(res, 400, { error: "invalid_user_id" });
            return;
          }
          const userRef = db.collection(USERS_COL).doc(userId);
          if (!badgeId || badgeId === "*") {
            await userRef.delete();
            sendJson(res, 200, signFor(userId, null));
            return;
          }
          const snap = await userRef.get();
          if (!snap.exists) {
            sendJson(res, 200, signFor(userId, null));
            return;
          }
          const prev = snap.data();
          const badges = (Array.isArray(prev.badges) ? prev.badges : []).filter((b) => b.id !== badgeId);
          if (badges.length === 0 && !prev.perks) {
            await userRef.delete();
            sendJson(res, 200, signFor(userId, null));
            return;
          }
          const next = { perks: Boolean(prev.perks), badges };
          await userRef.set(next);
          sendJson(res, 200, signFor(userId, next));
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/codes") {
          const body = parseBody(req);
          let code = sanitizeField(body.code || "", 64).toUpperCase().replace(/[^A-Z0-9_-]/g, "");
          if (!code) {
            for (let i = 0; i < 8; i += 1) {
              const candidate = generateCode();
              const exists = await db.collection(CODES_COL).doc(candidate).get();
              if (!exists.exists) {
                code = candidate;
                break;
              }
            }
          }
          if (!isValidDocId(code)) {
            sendJson(res, 503, { error: "code_generation_failed" });
            return;
          }
          const entry = parseCodeOptions(body);
          await db.collection(CODES_COL).doc(code).set(entry);
          sendJson(res, 201, { code, ...entry });
          return;
        }

        if (method === "GET" && pathname === "/api/v1/admin/keys") {
          const rawLimit = Number.parseInt(String(req.query?.limit ?? "100"), 10);
          const pageSize = Number.isFinite(rawLimit) ? Math.min(Math.max(rawLimit, 1), 500) : 100;
          const keysAfter = sanitizeField(req.query?.keysAfter || "", 128);
          let keysQuery = db.collection(DESKTOP_KEYS_COL).orderBy(FieldPath.documentId()).limit(pageSize);
          if (isValidDocId(keysAfter)) keysQuery = keysQuery.startAfter(keysAfter);
          const keysSnap = await keysQuery.get();
          const keys = {};
          for (const doc of keysSnap.docs) keys[doc.id] = doc.data();
          const nextKeysCursor = keysSnap.docs.length === pageSize ? keysSnap.docs[keysSnap.docs.length - 1].id : null;
          sendJson(res, 200, { keys, nextKeysCursor });
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/keys/create") {
          const now = Date.now();
          const body = parseBody(req);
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
          const maxDevicesNum = Number.parseInt(String(body.maxDevices ?? DEFAULT_MAX_DEVICES), 10);
          const maxDevices = Number.isFinite(maxDevicesNum) && maxDevicesNum >= 1 ? maxDevicesNum : DEFAULT_MAX_DEVICES;
          let key = requestedKey;
          if (key) {
            const exists = await db.collection(DESKTOP_KEYS_COL).doc(key).get();
            if (exists.exists) {
              sendJson(res, 409, { error: "key_already_exists" });
              return;
            }
          } else {
            for (let i = 0; i < 8; i += 1) {
              const candidate = generateDesktopKey();
              const exists = await db.collection(DESKTOP_KEYS_COL).doc(candidate).get();
              if (!exists.exists) {
                key = candidate;
                break;
              }
            }
          }
          if (!isValidDesktopKey(key)) {
            sendJson(res, 503, { error: "key_generation_failed" });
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
          await db.collection(DESKTOP_KEYS_COL).doc(key).set(entry);
          sendJson(res, 201, entry);
          return;
        }

        if (method === "POST" && pathname === "/api/v1/admin/keys/revoke") {
          const now = Date.now();
          const body = parseBody(req);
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
            const ref = db.collection(DESKTOP_KEYS_COL).doc(targetKey);
            const snap = await ref.get();
            if (snap.exists) {
              await ref.update({ revoked: true, revokedAt: now });
              revokedKeys.push(targetKey);
            }
          } else {
            const snap = await db.collection(DESKTOP_KEYS_COL).where("telegramUserId", "==", targetTg).get();
            const batch = db.batch();
            for (const doc of snap.docs) {
              if (!doc.data().revoked) {
                batch.update(doc.ref, { revoked: true, revokedAt: now });
                revokedKeys.push(doc.id);
              }
            }
            if (revokedKeys.length > 0) {
              await batch.commit();
            }
          }
          sendJson(res, 200, { revokedCount: revokedKeys.length, keys: revokedKeys });
          return;
        }
      }

      sendJson(res, 404, { error: "not_found" });
    } catch (err) {
      const status = err?.status || 500;
      const code = status === 500 ? "internal_error" : err.message;
      sendJson(res, status, { error: code });
    }
  },
);
