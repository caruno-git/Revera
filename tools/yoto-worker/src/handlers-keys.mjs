import { generateDesktopKey, signKeyLease, timingSafeTokenEqual } from "./crypto.mjs";
import {
  isValidDesktopKey,
  isValidDeviceId,
  jsonResponse,
  keyOverlapsSecret,
  parseBoundDevices,
  parseYotoIssueInput,
  readBearerToken,
  readJsonBody,
  readYotoSecret,
  sanitizeField,
} from "./http-validation.mjs";

export async function handleYotoIssue(request, env) {
  const yotoSecret = readYotoSecret(env);
  const token = readBearerToken(request);
  if (!yotoSecret || !(await timingSafeTokenEqual(token, yotoSecret))) {
    return jsonResponse({ error: "unauthorized" }, 401);
  }
  const body = await readJsonBody(request);
  const parsed = parseYotoIssueInput(request, body);
  if (parsed.error) {
    return jsonResponse({ error: parsed.error }, 400);
  }
  const { requestId, userId, durationSeconds } = parsed;

  const existing = await env.DB
    .prepare("SELECT request_id, user_id, duration_seconds, key_id FROM yoto_requests WHERE request_id = ?")
    .bind(requestId)
    .first();

  if (existing) {
    if (String(existing.user_id) !== userId || Number(existing.duration_seconds) !== durationSeconds) {
      return jsonResponse({ error: "idempotency_conflict" }, 409);
    }
    return jsonResponse({ key: existing.key_id }, 200);
  }

  const maxDevicesNum = Number.parseInt(String(env.YOTO_KEY_MAX_DEVICES || "1"), 10);
  const maxDevices = Number.isFinite(maxDevicesNum) && maxDevicesNum >= 1 ? maxDevicesNum : 1;
  const now = Date.now();
  const expiresAt = now + durationSeconds * 1000;

  for (let attempt = 0; attempt < 8; attempt += 1) {
    const key = generateDesktopKey();
    if (keyOverlapsSecret(key, yotoSecret)) {
      continue;
    }
    try {
      await env.DB.batch([
        env.DB
          .prepare(
            "INSERT INTO desktop_keys (key_id, source, request_id, telegram_user_id, note, duration_seconds, issued_at, expires_at, activated_at, max_devices, bound_devices, revoked, revoked_at) VALUES (?, 'yoto', ?, ?, '', ?, ?, ?, NULL, ?, '[]', 0, NULL)",
          )
          .bind(key, requestId, userId, durationSeconds, now, expiresAt, maxDevices),
        env.DB
          .prepare(
            "INSERT INTO yoto_requests (request_id, user_id, duration_seconds, key_id, issued_at) VALUES (?, ?, ?, ?, ?)",
          )
          .bind(requestId, userId, durationSeconds, key, now),
      ]);
      console.log(JSON.stringify({ event: "yoto_issue", requestId, userId, durationSeconds, keyPrefix: key.slice(0, 9) }));
      return jsonResponse({ key }, 200);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      const raced = await env.DB
        .prepare("SELECT request_id, user_id, duration_seconds, key_id FROM yoto_requests WHERE request_id = ?")
        .bind(requestId)
        .first();
      if (raced) {
        if (String(raced.user_id) !== userId || Number(raced.duration_seconds) !== durationSeconds) {
          return jsonResponse({ error: "idempotency_conflict" }, 409);
        }
        return jsonResponse({ key: raced.key_id }, 200);
      }
      if (!msg.includes("UNIQUE")) {
        console.error(JSON.stringify({ event: "yoto_issue_error", requestId, error: msg }));
        return jsonResponse({ error: "storage_unavailable" }, 503);
      }
    }
  }
  return jsonResponse({ error: "key_generation_failed" }, 503);
}

export async function handleKeyActivateOrVerify(request, env, isActivate) {
  const body = await readJsonBody(request);
  const key = sanitizeField(body.key, 128).toUpperCase();
  const deviceId = sanitizeField(body.deviceId, 128);
  if (!isValidDesktopKey(key) || !isValidDeviceId(deviceId)) {
    return jsonResponse({ error: "invalid_fields" }, 400);
  }
  const privateKeyB64 = String(env.KEY_PRIVATE_KEY_B64 || "").trim();
  const publicKeyB64 = String(env.KEY_PUBLIC_KEY_B64 || "").trim();
  if (!privateKeyB64 || !publicKeyB64) {
    return jsonResponse({ error: "server_unconfigured" }, 503);
  }

  for (let attempt = 0; attempt < 4; attempt += 1) {
    const now = Date.now();
    const row = await env.DB
      .prepare(
        "SELECT key_id, telegram_user_id, issued_at, expires_at, activated_at, max_devices, bound_devices, revoked FROM desktop_keys WHERE key_id = ?",
      )
      .bind(key)
      .first();

    if (!row) {
      return jsonResponse({ error: "invalid_key" }, 404);
    }
    if (Number(row.revoked) === 1) {
      return jsonResponse({ error: "key_revoked" }, 403);
    }
    if (now >= Number(row.expires_at)) {
      return jsonResponse({ error: "key_expired" }, 410);
    }

    const rawBound = String(row.bound_devices || "[]");
    const boundDevices = parseBoundDevices(rawBound);
    const maxDevices = Number.isFinite(Number(row.max_devices)) && Number(row.max_devices) >= 1
      ? Number(row.max_devices)
      : 1;
    let activatedAt = row.activated_at != null ? Number(row.activated_at) : null;

    if (!boundDevices.includes(deviceId)) {
      if (!isActivate || boundDevices.length >= maxDevices) {
        return jsonResponse({ error: "key_bound_other_device" }, 409);
      }
      const nextBound = JSON.stringify([...boundDevices, deviceId]);
      const nextActivatedAt = activatedAt || now;
      const updateResult = await env.DB
        .prepare(
          "UPDATE desktop_keys SET bound_devices = ?, activated_at = ? WHERE key_id = ? AND bound_devices = ? AND revoked = 0",
        )
        .bind(nextBound, nextActivatedAt, key, rawBound)
        .run();
      if ((updateResult.meta?.changes || 0) === 0) {
        continue;
      }
      activatedAt = nextActivatedAt;
      console.log(JSON.stringify({ event: "key_activate", keyPrefix: key.slice(0, 9), devicePrefix: deviceId.slice(0, 12) }));
    } else if (!activatedAt) {
      activatedAt = now;
      await env.DB
        .prepare("UPDATE desktop_keys SET activated_at = ? WHERE key_id = ? AND activated_at IS NULL")
        .bind(activatedAt, key)
        .run();
    }

    const lease = await signKeyLease({
      keyId: row.key_id,
      deviceId,
      telegramUserId: row.telegram_user_id || "",
      issuedAt: Number(row.issued_at),
      activatedAt,
      expiresAt: Number(row.expires_at),
      privateKeyB64,
      publicKeyB64,
      now,
    });
    return jsonResponse(lease, 200);
  }
  return jsonResponse({ error: "conflict_retry" }, 409);
}
