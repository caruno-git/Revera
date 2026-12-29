// Firebase CLI uploads `functions/` standalone without bundling parent directories.
// Keep rate-limit and HTTP helpers in parity with `tools/badge-core/http.mjs` (checked by `tools/badge-core/test.mjs`).
export const MAX_RATE_LIMIT_BUCKETS = 10_000;

export function createRateLimiter(windowMs, maxRequests, maxBuckets = MAX_RATE_LIMIT_BUCKETS) {
  const buckets = new Map();
  let lastPrune = Date.now();
  return (key, now = Date.now()) => {
    if (now - lastPrune > windowMs) {
      for (const [k, entry] of buckets) {
        if (now >= entry.resetAt) buckets.delete(k);
      }
      lastPrune = now;
    }
    let entry = buckets.get(key);
    if (!entry || now >= entry.resetAt) {
      if (!entry && buckets.size >= maxBuckets) {
        for (const [k, v] of buckets) {
          if (now >= v.resetAt) buckets.delete(k);
        }
        while (buckets.size >= maxBuckets) {
          const oldest = buckets.keys().next().value;
          if (oldest === undefined) break;
          buckets.delete(oldest);
        }
      }
      entry = { count: 0, resetAt: now + windowMs };
      buckets.set(key, entry);
    }
    entry.count += 1;
    if (entry.count > maxRequests) {
      return { allowed: false, retryAfterSec: Math.max(1, Math.ceil((entry.resetAt - now) / 1000)) };
    }
    return { allowed: true, retryAfterSec: 0 };
  };
}

export function createLimiters() {
  return {
    checkPublicLimit: createRateLimiter(60_000, 120),
    checkRedeemLimit: createRateLimiter(60_000, 15),
    checkAdminLimit: createRateLimiter(60_000, 60),
    checkAdminFailLimit: createRateLimiter(60_000, 10),
    checkYotoLimit: createRateLimiter(60_000, 120),
    checkYotoFailLimit: createRateLimiter(60_000, 15),
    checkKeyActivateLimit: createRateLimiter(60_000, 20),
  };
}

export function getClientIp(req) {
  const xff = req.headers?.["x-forwarded-for"];
  if (typeof xff === "string" && xff.trim()) {
    const parts = xff.split(",").map((s) => s.trim()).filter(Boolean);
    if (parts.length > 0) return parts[parts.length - 1];
  }
  return req.ip || req.socket?.remoteAddress || "unknown";
}

export function readBearerToken(req) {
  const auth = req.headers?.authorization || "";
  if (typeof auth !== "string" || !auth.startsWith("Bearer ")) return "";
  return auth.slice(7).trim();
}

export function sendJson(res, status, body, extraHeaders = {}) {
  res.set("Cache-Control", "no-store");
  res.set("X-Content-Type-Options", "nosniff");
  for (const [k, v] of Object.entries(extraHeaders)) {
    res.set(k, v);
  }
  res.status(status).json(body);
}

export function parseBody(req) {
  if (!req.body) return {};
  if (typeof req.body === "object" && !Array.isArray(req.body)) return req.body;
  if (typeof req.body === "string") {
    try {
      const parsed = JSON.parse(req.body);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) return parsed;
    } catch {
      throw Object.assign(new Error("invalid_json"), { status: 400 });
    }
  }
  throw Object.assign(new Error("invalid_json"), { status: 400 });
}
