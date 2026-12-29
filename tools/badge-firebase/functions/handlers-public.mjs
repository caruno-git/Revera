import { normalizeBadge, sanitizeField } from "./crypto.mjs";
import { parseBody, sendJson } from "./http-utils.mjs";
import {
  CODES_COL,
  DEFAULT_MAX_DEVICES,
  DESKTOP_KEYS_COL,
  USERS_COL,
  YOTO_REQUESTS_COL,
  generateDesktopKey,
  isValidDesktopKey,
  isValidDeviceId,
  isValidDocId,
  mergeBadge,
  parseYotoIssueInput,
} from "./validation.mjs";

export async function handleYotoIssue(ctx, req, res, clientIp) {
  const limit = ctx.limiters.checkYotoLimit(clientIp);
  if (!limit.allowed) {
    sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(limit.retryAfterSec) });
    return;
  }
  if (!ctx.isYotoAuthorized()) {
    const failLimit = ctx.limiters.checkYotoFailLimit(clientIp);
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
  const outcome = await ctx.db.runTransaction(async (tx) => {
    const reqRef = ctx.db.collection(YOTO_REQUESTS_COL).doc(requestId);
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
      if (ctx.yotoSecret && (candidate.includes(ctx.yotoSecret) || ctx.yotoSecret.includes(candidate))) {
        continue;
      }
      const keySnap = await tx.get(ctx.db.collection(DESKTOP_KEYS_COL).doc(candidate));
      if (!keySnap.exists) {
        key = candidate;
        break;
      }
    }
    if (!key) {
      return { status: 503, body: { error: "key_generation_failed" } };
    }
    const keyRef = ctx.db.collection(DESKTOP_KEYS_COL).doc(key);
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
}

export async function handleKeyActivateOrVerify(ctx, req, res, clientIp, isActivate) {
  const limit = isActivate
    ? ctx.limiters.checkKeyActivateLimit(clientIp)
    : ctx.limiters.checkPublicLimit(clientIp);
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
  const outcome = await ctx.db.runTransaction(async (tx) => {
    const keyRef = ctx.db.collection(DESKTOP_KEYS_COL).doc(key);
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
    return { status: 200, body: ctx.signLeaseFor(resolvedEntry, deviceId, now) };
  });
  sendJson(res, outcome.status, outcome.body);
}

export async function handleGetBadges(ctx, res, clientIp, pathname) {
  const limit = ctx.limiters.checkPublicLimit(clientIp);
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
  const snap = await ctx.db.collection(USERS_COL).doc(userId).get();
  sendJson(res, 200, ctx.signFor(userId, snap.exists ? snap.data() : null));
}

export async function handleRedeemBadge(ctx, req, res, clientIp) {
  const limit = ctx.limiters.checkRedeemLimit(clientIp);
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

  const outcome = await ctx.db.runTransaction(async (tx) => {
    const codeRef = ctx.db.collection(CODES_COL).doc(code);
    const userRef = ctx.db.collection(USERS_COL).doc(userId);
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
    return { status: 200, body: ctx.signFor(userId, nextUser) };
  });

  sendJson(res, outcome.status, outcome.body);
}
