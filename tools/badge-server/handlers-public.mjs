import { normalizeBadge, sanitizeField } from "./crypto.mjs";
import { readJsonBody, sendJson } from "./http-utils.mjs";
import {
  isValidDesktopKey,
  isValidDeviceId,
  isValidUserId,
  mergeBadge,
  parseYotoIssueInput,
} from "./validation.mjs";

export async function handleYotoIssue(ctx, req, res, clientIp) {
  const now = ctx.nowFn();
  const yotoLimit = ctx.limiters.checkYotoLimit(clientIp, now);
  if (!yotoLimit.allowed) {
    sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(yotoLimit.retryAfterSec) });
    return;
  }
  if (!ctx.isYotoAuthorized(req)) {
    const failLimit = ctx.limiters.checkYotoFailLimit(clientIp, now);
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
  if (Object.hasOwn(ctx.store.yotoRequests, requestId)) {
    const existing = ctx.store.yotoRequests[requestId];
    if (existing.userId !== userId || existing.durationSeconds !== durationSeconds) {
      sendJson(res, 409, { error: "idempotency_conflict" });
      return;
    }
    sendJson(res, 200, { key: existing.key });
    return;
  }
  const key = ctx.allocateUniqueDesktopKey();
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
    maxDevices: ctx.yotoMaxDevices,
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
  ctx.store.desktopKeys[key] = keyEntry;
  ctx.store.yotoRequests[requestId] = reqEntry;
  try {
    await ctx.saveStore();
  } catch (err) {
    delete ctx.store.desktopKeys[key];
    delete ctx.store.yotoRequests[requestId];
    ctx.writeLog(`yoto-issue-error requestId=${requestId} msg=${err?.message || err}`);
    sendJson(res, 503, { error: "storage_unavailable" });
    return;
  }
  ctx.writeLog(`yoto-issue requestId=${requestId} userId=${userId} duration=${durationSeconds} keyPrefix=${key.slice(0, 9)}`);
  sendJson(res, 200, { key });
}

export async function handleKeyActivateOrVerify(ctx, req, res, clientIp, isActivate) {
  const now = ctx.nowFn();
  const limit = isActivate
    ? ctx.limiters.checkKeyActivateLimit(clientIp, now)
    : ctx.limiters.checkPublicLimit(clientIp, now);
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
  const entry = Object.hasOwn(ctx.store.desktopKeys, key) ? ctx.store.desktopKeys[key] : null;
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
  const maxDevices = Number.isFinite(Number(entry.maxDevices)) && Number(entry.maxDevices) >= 1
    ? Number(entry.maxDevices)
    : 1;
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
    await ctx.saveStore();
    ctx.writeLog(`key-activate keyPrefix=${key.slice(0, 9)} device=${deviceId.slice(0, 12)} bound=${boundDevices.length}/${maxDevices}`);
  }
  sendJson(res, 200, ctx.signLeaseFor(entry, deviceId, now));
}

export function handleGetBadges(ctx, res, clientIp, pathname) {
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
  if (!isValidUserId(userId)) {
    sendJson(res, 400, { error: "invalid_user_id" });
    return;
  }
  sendJson(res, 200, ctx.signFor(userId));
}

export async function handleRedeemBadge(ctx, req, res, clientIp) {
  const limit = ctx.limiters.checkRedeemLimit(clientIp);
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
  const entry = Object.hasOwn(ctx.store.codes, code) ? ctx.store.codes[code] : null;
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
  const user = Object.hasOwn(ctx.store.users, userId)
    ? ctx.store.users[userId]
    : (ctx.store.users[userId] = { perks: false, badges: [] });
  user.perks = Boolean(user.perks || entry.perks);
  if (entry.badge) {
    mergeBadge(user, normalizeBadge(entry.badge, entry.badge.id || "supporter"));
  }
  await ctx.saveStore();
  ctx.writeLog(`redeem user=${userId} code=${code} usesLeft=${entry.usesLeft}`);
  sendJson(res, 200, ctx.signFor(userId));
}
