import { normalizeBadge, sanitizeField } from "./canonical.mjs";
import { getHeader } from "./http.mjs";

export const FORBIDDEN_KEYS = new Set(["__proto__", "constructor", "prototype"]);
export const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
export const DESKTOP_KEY_RE = /^[A-Z0-9._-]{4,128}$/;
export const DEVICE_ID_RE = /^[A-Za-z0-9._:-]{8,128}$/;
export const KEY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
export const MIN_YOTO_DURATION_SECONDS = 3600;
export const MAX_YOTO_DURATION_SECONDS = 31_536_000;

export function isForbiddenKey(key, caseInsensitive = false) {
  if (typeof key !== "string") return false;
  return FORBIDDEN_KEYS.has(caseInsensitive ? key.toLowerCase() : key);
}

export function isValidUserId(userId) {
  return (
    typeof userId === "string" &&
    Boolean(userId) &&
    !userId.includes("/") &&
    userId !== "." &&
    userId !== ".." &&
    !isForbiddenKey(userId)
  );
}

export const isValidDocId = isValidUserId;

export function isValidDesktopKey(key) {
  return typeof key === "string" && Boolean(key) && DESKTOP_KEY_RE.test(key) && !isForbiddenKey(key, true);
}

export function isValidDeviceId(deviceId) {
  return (
    typeof deviceId === "string" &&
    Boolean(deviceId) &&
    DEVICE_ID_RE.test(deviceId) &&
    !isForbiddenKey(deviceId, true)
  );
}

export function normalizeDesktopKey(raw) {
  return sanitizeField(raw, 128).toUpperCase();
}

export function normalizeCustomDesktopKey(raw) {
  return sanitizeField(raw || "", 128).toUpperCase().replace(/[^A-Z0-9._-]/g, "");
}

export function normalizeCode(raw) {
  return sanitizeField(raw || "", 64).toUpperCase();
}

export function normalizeCustomCode(raw) {
  return sanitizeField(raw || "", 64).toUpperCase().replace(/[^A-Z0-9_-]/g, "");
}

export function normalizeDeviceId(raw) {
  return sanitizeField(raw, 128);
}

export function keyOverlapsSecret(key, secret) {
  if (!key || !secret) return false;
  return key.includes(secret) || secret.includes(key);
}

export function generateDesktopKey() {
  const bytes = new Uint8Array(12);
  globalThis.crypto.getRandomValues(bytes);
  let out = "RVRA-";
  for (let i = 0; i < 12; i += 1) {
    if (i > 0 && i % 4 === 0) out += "-";
    out += KEY_ALPHABET[bytes[i] & 31];
  }
  return out;
}

export function generateCode() {
  const bytes = new Uint8Array(8);
  globalThis.crypto.getRandomValues(bytes);
  let out = "ORPH-";
  for (let i = 0; i < 8; i += 1) {
    if (i === 4) out += "-";
    out += KEY_ALPHABET[bytes[i] % KEY_ALPHABET.length];
  }
  return out;
}

export function parseYotoIssueInput(reqOrIdempotencyKey, body) {
  const safeBody = body && typeof body === "object" ? body : {};
  const rawHeader =
    typeof reqOrIdempotencyKey === "string"
      ? reqOrIdempotencyKey
      : getHeader(reqOrIdempotencyKey, "idempotency-key");
  const idempotencyKey = typeof rawHeader === "string" ? rawHeader.trim() : "";
  if (!UUID_RE.test(idempotencyKey)) {
    return { error: "invalid_idempotency_key" };
  }
  const requestIdRaw = typeof safeBody.request_id === "string" ? safeBody.request_id.trim() : "";
  if (!UUID_RE.test(requestIdRaw) || requestIdRaw.toLowerCase() !== idempotencyKey.toLowerCase()) {
    return { error: "request_id_mismatch" };
  }
  const userId = safeBody.user_id;
  if (typeof userId !== "number" || !Number.isSafeInteger(userId) || userId < 1) {
    return { error: "invalid_user_id" };
  }
  const durationSeconds = safeBody.duration_seconds;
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

export function mergeBadges(badges, badge) {
  const next = Array.isArray(badges) ? badges.filter((b) => b.id !== badge.id) : [];
  next.push(badge);
  return next;
}

export function parseCodeOptions(body, now = Date.now()) {
  const safeBody = body && typeof body === "object" ? body : {};
  const badge = normalizeBadge(safeBody.badge || {}, safeBody.badge?.id || "supporter");
  const perks = safeBody.perks !== false;
  const maxUsesNum = Number.parseInt(String(safeBody.maxUses ?? 1), 10);
  const maxUses = Number.isFinite(maxUsesNum) && maxUsesNum > 0 ? maxUsesNum : 1;
  const hoursNum = safeBody.expiresInHours == null ? null : Number(safeBody.expiresInHours);
  const expiresAt =
    hoursNum != null && Number.isFinite(hoursNum) && hoursNum > 0
      ? Math.trunc(now) + Math.round(hoursNum * 3600_000)
      : null;
  return { badge, perks, usesLeft: maxUses, maxUses, expiresAt, redeemedBy: [] };
}

export function parseBoundDevices(raw) {
  try {
    const arr = JSON.parse(raw || "[]");
    return Array.isArray(arr) ? arr.map((x) => String(x)) : [];
  } catch {
    return [];
  }
}

export function toNullProtoMap(raw) {
  const out = Object.create(null);
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return out;
  for (const key of Object.keys(raw)) {
    if (!isForbiddenKey(key)) {
      out[key] = raw[key];
    }
  }
  return out;
}
