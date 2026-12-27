const HEX_COLOR_RE = /^#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?$/;

export function sanitizeField(str, maxLen = 64) {
  return String(str ?? "")
    .replace(/[\r\n\t]+/g, " ")
    .trim()
    .slice(0, maxLen);
}

export function normalizeBadge(input, fallbackId = "supporter") {
  const id = sanitizeField(input?.id || fallbackId, 32).toLowerCase().replace(/[^a-z0-9_-]/g, "") || fallbackId;
  const label = sanitizeField(input?.label || "Supporter", 32) || "Supporter";
  const rawColor = sanitizeField(input?.color || "#1ED760", 16);
  const color = HEX_COLOR_RE.test(rawColor) ? rawColor.toUpperCase() : "#1ED760";
  return { id, label, color };
}

export function canonicalPayload({ userId, perks, issuedAt, expiresAt, badges }) {
  const list = Array.isArray(badges) ? badges : [];
  return [
    "v1",
    String(userId),
    perks ? "1" : "0",
    String(issuedAt),
    String(expiresAt),
    ...list.map((b) => `${b.id}\t${b.label}\t${b.color}`),
  ].join("\n");
}

export function canonicalKeyLeasePayload({ keyId, deviceId, telegramUserId, issuedAt, activatedAt, expiresAt }) {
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

export function prepareAssertion({ userId, perks, badges, ttlSeconds, now = Date.now() }) {
  const cleanBadges = (Array.isArray(badges) ? badges : []).map((b) => normalizeBadge(b, b?.id || "badge"));
  const cleanPerks = Boolean(perks);
  const issuedAt = Math.trunc(now);
  const expiresAt = issuedAt + Math.trunc(ttlSeconds) * 1000;
  const payload = canonicalPayload({
    userId,
    perks: cleanPerks,
    issuedAt,
    expiresAt,
    badges: cleanBadges,
  });
  return {
    userId: String(userId),
    perks: cleanPerks,
    badges: cleanBadges,
    issuedAt,
    expiresAt,
    payload,
  };
}

export function prepareKeyLease({
  keyId,
  deviceId,
  telegramUserId,
  issuedAt,
  activatedAt,
  expiresAt,
  now = Date.now(),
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
  return {
    version: 1,
    keyId: String(keyId),
    deviceId: String(deviceId),
    telegramUserId: cleanTelegramUserId,
    issuedAt: cleanIssuedAt,
    activatedAt: cleanActivatedAt,
    expiresAt: cleanExpiresAt,
    serverTime: cleanServerTime,
    payload,
  };
}
