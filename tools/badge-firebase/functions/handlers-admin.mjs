import { FieldPath } from "firebase-admin/firestore";
import { normalizeBadge, sanitizeField } from "./crypto.mjs";
import { parseBody, sendJson } from "./http-utils.mjs";
import {
  CODES_COL,
  DEFAULT_MAX_DEVICES,
  DESKTOP_KEYS_COL,
  FORBIDDEN_KEYS,
  USERS_COL,
  generateCode,
  generateDesktopKey,
  isValidDesktopKey,
  isValidDocId,
  mergeBadge,
  parseCodeOptions,
} from "./validation.mjs";

export async function handleAdminRoutes(ctx, req, res, clientIp, method, pathname) {
  const adminLimit = ctx.limiters.checkAdminLimit(clientIp);
  if (!adminLimit.allowed) {
    sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(adminLimit.retryAfterSec) });
    return true;
  }
  if (!ctx.isAuthorized()) {
    const failLimit = ctx.limiters.checkAdminFailLimit(clientIp);
    if (!failLimit.allowed) {
      sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(failLimit.retryAfterSec) });
      return true;
    }
    sendJson(res, 401, { error: "unauthorized" });
    return true;
  }

  if (method === "GET" && pathname === "/api/v1/admin/users") {
    const rawLimit = Number.parseInt(String(req.query?.limit ?? "100"), 10);
    const pageSize = Number.isFinite(rawLimit) ? Math.min(Math.max(rawLimit, 1), 500) : 100;
    const usersAfter = sanitizeField(req.query?.usersAfter || "", 128);
    const codesAfter = sanitizeField(req.query?.codesAfter || "", 64);

    let usersQuery = ctx.db.collection(USERS_COL).orderBy(FieldPath.documentId()).limit(pageSize);
    if (isValidDocId(usersAfter)) usersQuery = usersQuery.startAfter(usersAfter);

    let codesQuery = ctx.db.collection(CODES_COL).orderBy(FieldPath.documentId()).limit(pageSize);
    if (isValidDocId(codesAfter)) codesQuery = codesQuery.startAfter(codesAfter);

    const [usersSnap, codesSnap] = await Promise.all([usersQuery.get(), codesQuery.get()]);
    const users = {};
    for (const doc of usersSnap.docs) users[doc.id] = doc.data();
    const codes = {};
    for (const doc of codesSnap.docs) codes[doc.id] = doc.data();
    const nextUsersCursor = usersSnap.docs.length === pageSize ? usersSnap.docs[usersSnap.docs.length - 1].id : null;
    const nextCodesCursor = codesSnap.docs.length === pageSize ? codesSnap.docs[codesSnap.docs.length - 1].id : null;
    sendJson(res, 200, { users, codes, nextUsersCursor, nextCodesCursor });
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/grant") {
    const body = parseBody(req);
    const userId = sanitizeField(body.userId, 128);
    if (!isValidDocId(userId)) {
      sendJson(res, 400, { error: "invalid_user_id" });
      return true;
    }
    const userRef = ctx.db.collection(USERS_COL).doc(userId);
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
    sendJson(res, 200, ctx.signFor(userId, next));
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/revoke") {
    const body = parseBody(req);
    const userId = sanitizeField(body.userId, 128);
    const badgeId = sanitizeField(body.badgeId || "", 32).toLowerCase();
    if (!isValidDocId(userId)) {
      sendJson(res, 400, { error: "invalid_user_id" });
      return true;
    }
    const userRef = ctx.db.collection(USERS_COL).doc(userId);
    if (!badgeId || badgeId === "*") {
      await userRef.delete();
      sendJson(res, 200, ctx.signFor(userId, null));
      return true;
    }
    const snap = await userRef.get();
    if (!snap.exists) {
      sendJson(res, 200, ctx.signFor(userId, null));
      return true;
    }
    const prev = snap.data();
    const badges = (Array.isArray(prev.badges) ? prev.badges : []).filter((b) => b.id !== badgeId);
    if (badges.length === 0 && !prev.perks) {
      await userRef.delete();
      sendJson(res, 200, ctx.signFor(userId, null));
      return true;
    }
    const next = { perks: Boolean(prev.perks), badges };
    await userRef.set(next);
    sendJson(res, 200, ctx.signFor(userId, next));
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/codes") {
    const body = parseBody(req);
    let code = sanitizeField(body.code || "", 64).toUpperCase().replace(/[^A-Z0-9_-]/g, "");
    if (code && FORBIDDEN_KEYS.has(code.toLowerCase())) {
      sendJson(res, 400, { error: "invalid_code" });
      return true;
    }
    if (!code) {
      for (let i = 0; i < 8; i += 1) {
        const candidate = generateCode();
        const exists = await ctx.db.collection(CODES_COL).doc(candidate).get();
        if (!exists.exists) {
          code = candidate;
          break;
        }
      }
    }
    if (!isValidDocId(code)) {
      sendJson(res, 503, { error: "code_generation_failed" });
      return true;
    }
    const entry = parseCodeOptions(body);
    await ctx.db.collection(CODES_COL).doc(code).set(entry);
    sendJson(res, 201, { code, ...entry });
    return true;
  }

  if (method === "GET" && pathname === "/api/v1/admin/keys") {
    const rawLimit = Number.parseInt(String(req.query?.limit ?? "100"), 10);
    const pageSize = Number.isFinite(rawLimit) ? Math.min(Math.max(rawLimit, 1), 500) : 100;
    const keysAfter = sanitizeField(req.query?.keysAfter || "", 128);
    let keysQuery = ctx.db.collection(DESKTOP_KEYS_COL).orderBy(FieldPath.documentId()).limit(pageSize);
    if (isValidDocId(keysAfter)) keysQuery = keysQuery.startAfter(keysAfter);
    const keysSnap = await keysQuery.get();
    const keys = {};
    for (const doc of keysSnap.docs) keys[doc.id] = doc.data();
    const nextKeysCursor = keysSnap.docs.length === pageSize ? keysSnap.docs[keysSnap.docs.length - 1].id : null;
    sendJson(res, 200, { keys, nextKeysCursor });
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/keys/create") {
    const now = Date.now();
    const body = parseBody(req);
    const requestedKey = sanitizeField(body.key || "", 128).toUpperCase().replace(/[^A-Z0-9._-]/g, "");
    if (requestedKey && !isValidDesktopKey(requestedKey)) {
      sendJson(res, 400, { error: "invalid_key" });
      return true;
    }
    const durationHoursNum = Number(body.durationHours ?? 24);
    if (!Number.isFinite(durationHoursNum) || durationHoursNum <= 0 || durationHoursNum > 87600) {
      sendJson(res, 400, { error: "invalid_duration_hours" });
      return true;
    }
    const maxDevicesNum = Number.parseInt(String(body.maxDevices ?? DEFAULT_MAX_DEVICES), 10);
    const maxDevices = Number.isFinite(maxDevicesNum) && maxDevicesNum >= 1 ? maxDevicesNum : DEFAULT_MAX_DEVICES;
    let key = requestedKey;
    if (key) {
      const exists = await ctx.db.collection(DESKTOP_KEYS_COL).doc(key).get();
      if (exists.exists) {
        sendJson(res, 409, { error: "key_already_exists" });
        return true;
      }
    } else {
      for (let i = 0; i < 8; i += 1) {
        const candidate = generateDesktopKey();
        const exists = await ctx.db.collection(DESKTOP_KEYS_COL).doc(candidate).get();
        if (!exists.exists) {
          key = candidate;
          break;
        }
      }
    }
    if (!isValidDesktopKey(key)) {
      sendJson(res, 503, { error: "key_generation_failed" });
      return true;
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
    await ctx.db.collection(DESKTOP_KEYS_COL).doc(key).set(entry);
    sendJson(res, 201, entry);
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/keys/revoke") {
    const now = Date.now();
    const body = parseBody(req);
    const targetKey = sanitizeField(body.key || "", 128).toUpperCase();
    const targetTg = sanitizeField(body.telegramUserId || "", 64);
    if (!targetKey && !targetTg) {
      sendJson(res, 400, { error: "missing_target" });
      return true;
    }
    const revokedKeys = [];
    if (targetKey) {
      if (!isValidDesktopKey(targetKey)) {
        sendJson(res, 400, { error: "invalid_key" });
        return true;
      }
      const ref = ctx.db.collection(DESKTOP_KEYS_COL).doc(targetKey);
      const snap = await ref.get();
      if (snap.exists) {
        await ref.update({ revoked: true, revokedAt: now });
        revokedKeys.push(targetKey);
      }
    } else {
      const snap = await ctx.db.collection(DESKTOP_KEYS_COL).where("telegramUserId", "==", targetTg).get();
      const batch = ctx.db.batch();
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
    return true;
  }

  return false;
}
