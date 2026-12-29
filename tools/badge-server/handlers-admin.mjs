import { normalizeBadge, sanitizeField } from "./crypto.mjs";
import { readJsonBody, sendJson } from "./http-utils.mjs";
import {
  FORBIDDEN_KEYS,
  generateCode,
  isValidDesktopKey,
  isValidUserId,
  mergeBadge,
  parseCodeOptions,
} from "./validation.mjs";

export async function handleAdminRoutes(ctx, req, res, clientIp, method, pathname) {
  const adminLimit = ctx.limiters.checkAdminLimit(clientIp);
  if (!adminLimit.allowed) {
    sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(adminLimit.retryAfterSec) });
    return true;
  }
  if (!ctx.isAuthorized(req)) {
    const failLimit = ctx.limiters.checkAdminFailLimit(clientIp);
    if (!failLimit.allowed) {
      sendJson(res, 429, { error: "rate_limited" }, { "Retry-After": String(failLimit.retryAfterSec) });
      return true;
    }
    sendJson(res, 401, { error: "unauthorized" });
    return true;
  }

  if (method === "GET" && pathname === "/api/v1/admin/users") {
    sendJson(res, 200, { users: ctx.store.users, codes: ctx.store.codes });
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/grant") {
    const body = await readJsonBody(req);
    const userId = sanitizeField(body.userId, 128);
    if (!isValidUserId(userId)) {
      sendJson(res, 400, { error: "invalid_user_id" });
      return true;
    }
    const user = Object.hasOwn(ctx.store.users, userId)
      ? ctx.store.users[userId]
      : (ctx.store.users[userId] = { perks: false, badges: [] });
    if (typeof body.perks === "boolean") {
      user.perks = body.perks;
    } else if (body.perks === undefined && !user.perks) {
      user.perks = true;
    }
    if (body.badge) {
      mergeBadge(user, normalizeBadge(body.badge, body.badge.id || "supporter"));
    }
    await ctx.saveStore();
    ctx.writeLog(`grant user=${userId} perks=${user.perks} badges=${user.badges.length}`);
    sendJson(res, 200, ctx.signFor(userId));
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/revoke") {
    const body = await readJsonBody(req);
    const userId = sanitizeField(body.userId, 128);
    const badgeId = sanitizeField(body.badgeId || "", 32).toLowerCase();
    if (!isValidUserId(userId)) {
      sendJson(res, 400, { error: "invalid_user_id" });
      return true;
    }
    if (!badgeId || badgeId === "*") {
      delete ctx.store.users[userId];
    } else if (Object.hasOwn(ctx.store.users, userId)) {
      ctx.store.users[userId].badges = (ctx.store.users[userId].badges || []).filter((b) => b.id !== badgeId);
      if (ctx.store.users[userId].badges.length === 0 && !ctx.store.users[userId].perks) {
        delete ctx.store.users[userId];
      }
    }
    await ctx.saveStore();
    ctx.writeLog(`revoke user=${userId} badgeId=${badgeId || "*"}`);
    sendJson(res, 200, ctx.signFor(userId));
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/codes") {
    const body = await readJsonBody(req);
    let code = sanitizeField(body.code || "", 64).toUpperCase().replace(/[^A-Z0-9_-]/g, "");
    if (code && FORBIDDEN_KEYS.has(code.toLowerCase())) {
      sendJson(res, 400, { error: "invalid_code" });
      return true;
    }
    if (!code) {
      do {
        code = generateCode();
      } while (Object.hasOwn(ctx.store.codes, code));
    }
    const entry = parseCodeOptions(body);
    ctx.store.codes[code] = entry;
    await ctx.saveStore();
    ctx.writeLog(`code-create code=${code} maxUses=${entry.maxUses} perks=${entry.perks}`);
    sendJson(res, 201, { code, ...entry });
    return true;
  }

  if (method === "GET" && pathname === "/api/v1/admin/keys") {
    sendJson(res, 200, { keys: ctx.store.desktopKeys, yotoRequests: ctx.store.yotoRequests });
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/keys/create") {
    const now = ctx.nowFn();
    const body = await readJsonBody(req);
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
    const maxDevicesNum = Number.parseInt(String(body.maxDevices ?? ctx.yotoMaxDevices), 10);
    const maxDevices = Number.isFinite(maxDevicesNum) && maxDevicesNum >= 1 ? maxDevicesNum : ctx.yotoMaxDevices;
    const key = ctx.allocateUniqueDesktopKey(requestedKey);
    if (!key) {
      sendJson(res, requestedKey ? 409 : 503, { error: requestedKey ? "key_already_exists" : "key_generation_failed" });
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
    ctx.store.desktopKeys[key] = entry;
    await ctx.saveStore();
    ctx.writeLog(`admin-key-create keyPrefix=${key.slice(0, 9)} hours=${durationHoursNum} maxDevices=${maxDevices}`);
    sendJson(res, 201, entry);
    return true;
  }

  if (method === "POST" && pathname === "/api/v1/admin/keys/revoke") {
    const now = ctx.nowFn();
    const body = await readJsonBody(req);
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
      if (Object.hasOwn(ctx.store.desktopKeys, targetKey)) {
        ctx.store.desktopKeys[targetKey].revoked = true;
        ctx.store.desktopKeys[targetKey].revokedAt = now;
        revokedKeys.push(targetKey);
      }
    } else {
      for (const [k, entry] of Object.entries(ctx.store.desktopKeys)) {
        if (String(entry.telegramUserId || "") === targetTg && !entry.revoked) {
          entry.revoked = true;
          entry.revokedAt = now;
          revokedKeys.push(k);
        }
      }
    }
    if (revokedKeys.length > 0) {
      await ctx.saveStore();
    }
    ctx.writeLog(`admin-key-revoke count=${revokedKeys.length}`);
    sendJson(res, 200, { revokedCount: revokedKeys.length, keys: revokedKeys });
    return true;
  }

  return false;
}
