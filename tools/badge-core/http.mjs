const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder();

export const MAX_BODY_BYTES = 16_384;
export const MAX_RATE_LIMIT_BUCKETS = 10_000;
export const DEFAULT_RATE_LIMIT_WINDOW_MS = 60_000;

export const SECURITY_HEADERS = Object.freeze({
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
});

export function httpError(status, code) {
  return Object.assign(new Error(code), { status });
}

export function getHeader(reqOrHeaders, name) {
  if (!reqOrHeaders || !name) return "";
  const headers = reqOrHeaders.headers !== undefined ? reqOrHeaders.headers : reqOrHeaders;
  if (!headers) return "";
  if (typeof headers.get === "function") {
    return headers.get(name) || "";
  }
  const lower = String(name).toLowerCase();
  const raw = headers[lower] ?? headers[name];
  if (Array.isArray(raw)) {
    return typeof raw[0] === "string" ? raw[0] : "";
  }
  return typeof raw === "string" ? raw : "";
}

export function readBearerToken(reqOrHeaders) {
  const auth = getHeader(reqOrHeaders, "authorization");
  if (!auth.startsWith("Bearer ")) return "";
  return auth.slice(7).trim();
}

export function extractForwardedClientIp(xffHeader, trustedProxyHops = 1) {
  if (typeof xffHeader !== "string" || !xffHeader.trim()) return "";
  const hops = Number.isInteger(trustedProxyHops) && trustedProxyHops > 0 ? trustedProxyHops : 1;
  const parts = xffHeader.split(",").map((s) => s.trim()).filter(Boolean);
  if (parts.length === 0) return "";
  return parts[Math.max(0, parts.length - hops)];
}

export function parseJsonObjectText(text, maxBytes = MAX_BODY_BYTES) {
  if (typeof text !== "string") {
    throw httpError(400, "invalid_json");
  }
  if (textEncoder.encode(text).byteLength > maxBytes) {
    throw httpError(413, "payload_too_large");
  }
  if (!text.trim()) return {};
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch {
    throw httpError(400, "invalid_json");
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw httpError(400, "invalid_json");
  }
  return parsed;
}

export async function readJsonRequestBody(request, maxBytes = MAX_BODY_BYTES) {
  const contentLength = Number.parseInt(getHeader(request, "content-length") || "0", 10);
  if (Number.isFinite(contentLength) && contentLength > maxBytes) {
    throw httpError(413, "payload_too_large");
  }
  if (request.body && typeof request.body.getReader === "function") {
    const reader = request.body.getReader();
    const chunks = [];
    let total = 0;
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value) {
          total += value.byteLength;
          if (total > maxBytes) {
            await reader.cancel().catch(() => {});
            throw httpError(413, "payload_too_large");
          }
          chunks.push(value);
        }
      }
    } finally {
      reader.releaseLock();
    }
    if (total === 0) return {};
    const merged = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      merged.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return parseJsonObjectText(textDecoder.decode(merged), maxBytes);
  }
  const text = await request.text();
  return parseJsonObjectText(text, maxBytes);
}

export function buildCorsHeaders(origin, allowedOrigins = []) {
  if (typeof origin !== "string" || !origin.trim()) return {};
  const cleanOrigin = origin.trim();
  const list = Array.isArray(allowedOrigins) ? allowedOrigins : [];
  if (list.includes("*")) {
    return { "Access-Control-Allow-Origin": "*", Vary: "Origin" };
  }
  if (list.includes(cleanOrigin)) {
    return { "Access-Control-Allow-Origin": cleanOrigin, Vary: "Origin" };
  }
  return {};
}

export function jsonHeaders(extraHeaders = {}) {
  return {
    "Content-Type": "application/json; charset=utf-8",
    ...SECURITY_HEADERS,
    ...extraHeaders,
  };
}

export function errorBody(code) {
  return { error: String(code || "internal_error") };
}

export function jsonResponse(body, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: jsonHeaders(extraHeaders),
  });
}

export function errorResponse(status, code, extraHeaders = {}) {
  return jsonResponse(errorBody(code), status, extraHeaders);
}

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

export function createRateLimiters(rl = {}) {
  const windowMs = rl.windowMs ?? DEFAULT_RATE_LIMIT_WINDOW_MS;
  return {
    checkPublicLimit: createRateLimiter(windowMs, rl.publicMax ?? 120),
    checkRedeemLimit: createRateLimiter(windowMs, rl.redeemMax ?? 15),
    checkAdminLimit: createRateLimiter(windowMs, rl.adminMax ?? 60),
    checkAdminFailLimit: createRateLimiter(windowMs, rl.adminFailMax ?? 10),
    checkYotoLimit: createRateLimiter(windowMs, rl.yotoMax ?? 120),
    checkYotoFailLimit: createRateLimiter(windowMs, rl.yotoFailMax ?? 15),
    checkKeyActivateLimit: createRateLimiter(windowMs, rl.keyActivateMax ?? 20),
  };
}
