import crypto from "node:crypto";

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DESKTOP_KEY_RE = /^[A-Z0-9._-]{4,128}$/;
const DEVICE_ID_RE = /^[A-Za-z0-9._:-]{8,128}$/;
const FORBIDDEN_KEYS = new Set(["__proto__", "constructor", "prototype"]);
const MIN_YOTO_DURATION_SECONDS = 3600;
const MAX_YOTO_DURATION_SECONDS = 31_536_000;
const MAX_BODY_BYTES = 16_384;

function jsonResponse(body, status = 200, extraHeaders = {}) {
  const payload = JSON.stringify(body);
  return new Response(payload, {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...extraHeaders,
    },
  });
}

function sanitizeField(str, maxLen = 64) {
  return String(str ?? "")
    .replace(/[\r\n\t]+/g, " ")
    .trim()
    .slice(0, maxLen);
}

function isValidDesktopKey(key) {
  return Boolean(key) && DESKTOP_KEY_RE.test(key) && !FORBIDDEN_KEYS.has(key.toLowerCase());
}

function isValidDeviceId(deviceId) {
  return Boolean(deviceId) && DEVICE_ID_RE.test(deviceId) && !FORBIDDEN_KEYS.has(deviceId.toLowerCase());
}

function readBearerToken(request) {
  const auth = request.headers.get("authorization") || "";
  if (!auth.startsWith("Bearer ")) return "";
  return auth.slice(7).trim();
}

function timingSafeTokenEqual(provided, expected) {
  if (typeof provided !== "string" || typeof expected !== "string" || !provided || !expected) {
    return false;
  }
  const a = crypto.createHash("sha256").update(provided, "utf8").digest();
  const b = crypto.createHash("sha256").update(expected, "utf8").digest();
  return crypto.timingSafeEqual(a, b);
}

function generateDesktopKey() {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = new Uint8Array(12);
  crypto.getRandomValues(bytes);
  let out = "RVRA-";
  for (let i = 0; i < 12; i += 1) {
    if (i > 0 && i % 4 === 0) out += "-";
    out += alphabet[bytes[i] & 31];
  }
  return out;
}

function canonicalKeyLeasePayload({ keyId, deviceId, telegramUserId, issuedAt, activatedAt, expiresAt }) {
  return [
    "yoto-key-v1",
    String(keyId),
    String(deviceId),
    String(telegramUserId ?? ""),
    String(issuedAt),
    String(activatedAt),
    String(expiresAt),
  ].join("\n");
}

function signKeyLease({
  keyId,
  deviceId,
  telegramUserId,
  issuedAt,
  activatedAt,
  expiresAt,
  privateKeyB64,
  publicKeyB64,
  now,
}) {
  const cleanIssuedAt = Math.trunc(issuedAt);
  const cleanActivatedAt = Math.trunc(activatedAt);
  const cleanExpiresAt = Math.trunc(expiresAt);
  const cleanServerTime = Math.trunc(now);
  const cleanTelegramUserId = String(telegramUserId ?? "");
  const payload = canonicalKeyLeasePayload({
    keyId,
    deviceId,
    telegramUserId: cleanTelegramUserId,
    issuedAt: cleanIssuedAt,
    activatedAt: cleanActivatedAt,
    expiresAt: cleanExpiresAt,
  });
  const keyObj = crypto.createPrivateKey({
    key: Buffer.from(privateKeyB64.trim(), "base64"),
    format: "der",
    type: "pkcs8",
  });
  const signature = crypto.sign("sha256", Buffer.from(payload, "utf8"), keyObj).toString("base64");
  return {
    version: 1,
    keyId: String(keyId),
    deviceId: String(deviceId),
    telegramUserId: cleanTelegramUserId,
    issuedAt: cleanIssuedAt,
    activatedAt: cleanActivatedAt,
    expiresAt: cleanExpiresAt,
    serverTime: cleanServerTime,
    publicKey: publicKeyB64.trim(),
    signature,
  };
}

async function readJsonBody(request) {
  const contentLength = Number.parseInt(request.headers.get("content-length") || "0", 10);
  if (Number.isFinite(contentLength) && contentLength > MAX_BODY_BYTES) {
    throw Object.assign(new Error("payload_too_large"), { status: 413 });
  }
  const text = await request.text();
  if (Buffer.byteLength(text, "utf8") > MAX_BODY_BYTES) {
    throw Object.assign(new Error("payload_too_large"), { status: 413 });
  }
  if (!text.trim()) return {};
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch {
    throw Object.assign(new Error("invalid_json"), { status: 400 });
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw Object.assign(new Error("invalid_json"), { status: 400 });
  }
  return parsed;
}

function parseYotoIssueInput(request, body) {
  const idempotencyKey = (request.headers.get("idempotency-key") || "").trim();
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

function parseBoundDevices(raw) {
  try {
    const arr = JSON.parse(raw || "[]");
    return Array.isArray(arr) ? arr.map((x) => String(x)) : [];
  } catch {
    return [];
  }
}

function readYotoSecret(env) {
  const val = String(env.YOTO_KEY_DELIVERY_SECRET || "").trim();
  if (!val || val.startsWith("UNCONFIGURED_")) return "";
  return val;
}

async function handleYotoIssue(request, env) {
  const yotoSecret = readYotoSecret(env);
  const token = readBearerToken(request);
  if (!yotoSecret || !timingSafeTokenEqual(token, yotoSecret)) {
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
    if (key.includes(yotoSecret) || yotoSecret.includes(key)) {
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

async function handleKeyActivateOrVerify(request, env, isActivate) {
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

    return jsonResponse(
      signKeyLease({
        keyId: row.key_id,
        deviceId,
        telegramUserId: row.telegram_user_id || "",
        issuedAt: Number(row.issued_at),
        activatedAt,
        expiresAt: Number(row.expires_at),
        privateKeyB64,
        publicKeyB64,
        now,
      }),
      200,
    );
  }
  return jsonResponse({ error: "conflict_retry" }, 409);
}

async function handleAdmin(request, env, pathname) {
  const adminToken = String(env.KEY_ADMIN_TOKEN || "").trim();
  const token = readBearerToken(request);
  if (!adminToken || !timingSafeTokenEqual(token, adminToken)) {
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

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      const pathname = url.pathname;
      const method = request.method;

      if (method === "GET" && pathname === "/health") {
        return jsonResponse(
          {
            ok: true,
            publicKey: String(env.KEY_PUBLIC_KEY_B64 || "").trim(),
            yotoEnabled: Boolean(readYotoSecret(env)),
          },
          200,
        );
      }

      if (method === "POST" && (pathname === "/api/v1/yoto/issue" || pathname === "/issue")) {
        return await handleYotoIssue(request, env);
      }

      if (method === "POST" && pathname === "/api/v1/keys/activate") {
        return await handleKeyActivateOrVerify(request, env, true);
      }

      if (method === "POST" && pathname === "/api/v1/keys/verify") {
        return await handleKeyActivateOrVerify(request, env, false);
      }

      if (pathname.startsWith("/api/v1/admin/")) {
        return await handleAdmin(request, env, pathname);
      }

      return jsonResponse({ error: "not_found" }, 404);
    } catch (err) {
      const status = typeof err?.status === "number" ? err.status : 500;
      const code = status === 500 ? "internal_error" : err.message;
      if (status >= 500) {
        console.error(JSON.stringify({ event: "unhandled_error", error: err instanceof Error ? err.message : String(err) }));
      }
      return jsonResponse({ error: code }, status);
    }
  },
};
