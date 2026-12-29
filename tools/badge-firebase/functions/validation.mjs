// Firebase CLI uploads `functions/` standalone without bundling parent directories.
// Keep validation rules in parity with `tools/badge-core/validation.mjs` (checked by `tools/badge-core/test.mjs`).
import crypto from "node:crypto";
import { normalizeBadge } from "./crypto.mjs";

export const TTL_SECONDS = 604800;
export const USERS_COL = "badges_users";
export const CODES_COL = "badges_codes";
export const DESKTOP_KEYS_COL = "desktop_keys";
export const YOTO_REQUESTS_COL = "yoto_requests";
export const DEFAULT_MAX_DEVICES = 1;

export const FORBIDDEN_KEYS = new Set(["__proto__", "constructor", "prototype"]);
export const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
export const DESKTOP_KEY_RE = /^[A-Z0-9._-]{4,128}$/;
export const DEVICE_ID_RE = /^[A-Za-z0-9._:-]{8,128}$/;
export const MIN_YOTO_DURATION_SECONDS = 3600;
export const MAX_YOTO_DURATION_SECONDS = 31_536_000;

export function isValidDocId(id) {
  return Boolean(id) && !id.includes("/") && id !== "." && id !== ".." && !FORBIDDEN_KEYS.has(id);
}

export function isValidDesktopKey(key) {
  return Boolean(key) && DESKTOP_KEY_RE.test(key) && isValidDocId(key) && !FORBIDDEN_KEYS.has(key.toLowerCase());
}

export function isValidDeviceId(deviceId) {
  return Boolean(deviceId) && DEVICE_ID_RE.test(deviceId) && !FORBIDDEN_KEYS.has(deviceId.toLowerCase());
}

export function generateDesktopKey() {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = crypto.randomBytes(12);
  let out = "RVRA-";
  for (let i = 0; i < 12; i += 1) {
    if (i > 0 && i % 4 === 0) out += "-";
    out += alphabet[bytes[i] & 31];
  }
  return out;
}

export function generateCode() {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = crypto.randomBytes(8);
  let out = "ORPH-";
  for (let i = 0; i < 8; i += 1) {
    if (i === 4) out += "-";
    out += alphabet[bytes[i] % alphabet.length];
  }
  return out;
}

export function parseYotoIssueInput(req, body) {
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

export function mergeBadge(badges, badge) {
  const next = Array.isArray(badges) ? badges.filter((b) => b.id !== badge.id) : [];
  next.push(badge);
  return next;
}

export function parseCodeOptions(body) {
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
