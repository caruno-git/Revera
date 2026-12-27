import {
  MAX_BODY_BYTES,
  MAX_RATE_LIMIT_BUCKETS,
  createRateLimiter,
  createRateLimiters,
  extractForwardedClientIp,
  httpError,
  jsonHeaders,
  parseJsonObjectText,
  readBearerToken,
} from "../badge-core/http.mjs";

export {
  MAX_BODY_BYTES,
  MAX_RATE_LIMIT_BUCKETS,
  createRateLimiter,
  createRateLimiters,
  readBearerToken,
};

export function getClientIp(req, trustedProxyHops = 0) {
  const remote = req.socket?.remoteAddress || "unknown";
  const isLoopback = remote === "127.0.0.1" || remote === "::1" || remote === "::ffff:127.0.0.1";
  if (isLoopback && trustedProxyHops > 0) {
    const forwarded = extractForwardedClientIp(req.headers["x-forwarded-for"], trustedProxyHops);
    if (forwarded) return forwarded;
  }
  return remote;
}

export function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    let settled = false;
    req.on("data", (chunk) => {
      if (settled) return;
      total += chunk.length;
      if (total > MAX_BODY_BYTES) {
        settled = true;
        req.pause();
        reject(httpError(413, "payload_too_large"));
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (settled) return;
      settled = true;
      if (chunks.length === 0) {
        resolve({});
        return;
      }
      try {
        resolve(parseJsonObjectText(Buffer.concat(chunks).toString("utf8"), MAX_BODY_BYTES));
      } catch (err) {
        reject(err);
      }
    });
    req.on("error", (err) => {
      if (settled) return;
      settled = true;
      reject(err);
    });
  });
}

export function sendJson(res, status, body, extraHeaders = {}) {
  const raw = JSON.stringify(body);
  res.writeHead(status, {
    ...jsonHeaders(extraHeaders),
    "Content-Length": Buffer.byteLength(raw, "utf8"),
  });
  res.end(raw);
}
