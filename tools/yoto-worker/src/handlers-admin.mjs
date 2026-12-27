import { generateDesktopKey, timingSafeTokenEqual } from "./crypto.mjs";
import {
  isValidDesktopKey,
  jsonResponse,
  parseBoundDevices,
  readBearerToken,
  readJsonBody,
  sanitizeField,
} from "./http-validation.mjs";

export async function handleAdmin(request, env, pathname) {
  const adminToken = String(env.KEY_ADMIN_TOKEN || "").trim();
  const token = readBearerToken(request);
  if (!adminToken || !(await timingSafeTokenEqual(token, adminToken))) {
    return jsonResponse({ error: "unauthorized" }, 401);
  }

  if (request.method === "GET" && pathname === "/api/v1/admin/keys") {
    const result = await env.DB
      .prepare(
        "SELECT key_id, source, request_id, telegram_user_id, note, duration_seconds, issued_at, expires_at, activated_at, max_devices, bound_devices, revoked, revoked_at FROM desktop_keys ORDER BY issued_at DESC LIMIT 200",
      )
      .all();
    const keys = {};
    for (const row of result.results || []) {
      keys[row.key_id] = {
        key: row.key_id,
        source: row.source,
        requestId: row.request_id,
        telegramUserId: row.telegram_user_id,
        note: row.note,
        durationSeconds: Number(row.duration_seconds),
        issuedAt: Number(row.issued_at),
        expiresAt: Number(row.expires_at),
        activatedAt: row.activated_at != null ? Number(row.activated_at) : null,
        maxDevices: Number(row.max_devices),
        boundDevices: parseBoundDevices(row.bound_devices),
        revoked: Number(row.revoked) === 1,
        revokedAt: row.revoked_at != null ? Number(row.revoked_at) : null,
      };
    }
    return jsonResponse({ keys }, 200);
  }

  if (request.method === "POST" && pathname === "/api/v1/admin/keys/create") {
    const body = await readJsonBody(request);
    const requestedKey = sanitizeField(body.key || "", 128).toUpperCase().replace(/[^A-Z0-9._-]/g, "");
    if (requestedKey && !isValidDesktopKey(requestedKey)) {
      return jsonResponse({ error: "invalid_key" }, 400);
    }
    const durationHours = Number(body.durationHours ?? 24);
    if (!Number.isFinite(durationHours) || durationHours <= 0 || durationHours > 87_600) {
      return jsonResponse({ error: "invalid_duration_hours" }, 400);
    }
    const maxDevicesNum = Number.parseInt(String(body.maxDevices ?? env.YOTO_KEY_MAX_DEVICES ?? "1"), 10);
    const maxDevices = Number.isFinite(maxDevicesNum) && maxDevicesNum >= 1 ? maxDevicesNum : 1;
    const telegramUserId = sanitizeField(body.telegramUserId || "", 64);
    const note = sanitizeField(body.note || "", 128);
    const now = Date.now();
    const durationSeconds = Math.round(durationHours * 3600);
    const expiresAt = now + durationSeconds * 1000;

    const attempts = requestedKey ? 1 : 8;
    for (let i = 0; i < attempts; i += 1) {
      const key = requestedKey || generateDesktopKey();
      try {
        await env.DB
          .prepare(
            "INSERT INTO desktop_keys (key_id, source, request_id, telegram_user_id, note, duration_seconds, issued_at, expires_at, activated_at, max_devices, bound_devices, revoked, revoked_at) VALUES (?, 'admin', NULL, ?, ?, ?, ?, ?, NULL, ?, '[]', 0, NULL)",
          )
          .bind(key, telegramUserId, note, durationSeconds, now, expiresAt, maxDevices)
          .run();
        return jsonResponse(
          {
            key,
            source: "admin",
            telegramUserId,
            note,
            durationSeconds,
            issuedAt: now,
            expiresAt,
            maxDevices,
            boundDevices: [],
            revoked: false,
          },
          201,
        );
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err);
        if (requestedKey && msg.includes("UNIQUE")) {
          return jsonResponse({ error: "key_already_exists" }, 409);
        }
        if (!msg.includes("UNIQUE")) {
          throw err;
        }
      }
    }
    return jsonResponse({ error: "key_generation_failed" }, 503);
  }

  if (request.method === "POST" && pathname === "/api/v1/admin/keys/revoke") {
    const body = await readJsonBody(request);
    const targetKey = sanitizeField(body.key || "", 128).toUpperCase();
    const targetTg = sanitizeField(body.telegramUserId || "", 64);
    if (!targetKey && !targetTg) {
      return jsonResponse({ error: "missing_target" }, 400);
    }
    const now = Date.now();
    if (targetKey) {
      if (!isValidDesktopKey(targetKey)) {
        return jsonResponse({ error: "invalid_key" }, 400);
      }
      const res = await env.DB
        .prepare("UPDATE desktop_keys SET revoked = 1, revoked_at = ? WHERE key_id = ?")
        .bind(now, targetKey)
        .run();
      const count = res.meta?.changes || 0;
      return jsonResponse({ revokedCount: count, keys: count > 0 ? [targetKey] : [] }, 200);
    }
    const rows = await env.DB
      .prepare("SELECT key_id FROM desktop_keys WHERE telegram_user_id = ? AND revoked = 0")
      .bind(targetTg)
      .all();
    const targets = (rows.results || []).map((r) => r.key_id);
    if (targets.length > 0) {
      await env.DB
        .prepare("UPDATE desktop_keys SET revoked = 1, revoked_at = ? WHERE telegram_user_id = ? AND revoked = 0")
        .bind(now, targetTg)
        .run();
    }
    return jsonResponse({ revokedCount: targets.length, keys: targets }, 200);
  }

  return jsonResponse({ error: "not_found" }, 404);
}
