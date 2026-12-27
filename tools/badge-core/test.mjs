import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";

import {
  canonicalKeyLeasePayload, canonicalPayload, normalizeBadge,
  prepareAssertion, prepareKeyLease, sanitizeField,
} from "./canonical.mjs";
import {
  base64ToBytes, base64UrlToBytes, bytesToBase64, bytesToBase64Url,
  constantTimeEqualBytes, createKeyCache, derToP1363, generateEcdsaP256KeyPair,
  importEcdsaPrivateKey, p1363ToDer, signAssertionWeb, signKeyLeaseWeb,
  timingSafeTokenEqualAsync, verifyAssertionWeb, verifyKeyLeaseWeb,
} from "./crypto-web.mjs";
import {
  MAX_BODY_BYTES, buildCorsHeaders, createRateLimiter, createRateLimiters,
  errorResponse, extractForwardedClientIp, getHeader, jsonResponse,
  parseJsonObjectText, readBearerToken, readJsonRequestBody,
} from "./http.mjs";
import {
  FORBIDDEN_KEYS, MAX_YOTO_DURATION_SECONDS, MIN_YOTO_DURATION_SECONDS,
  generateCode, generateDesktopKey, isForbiddenKey, isValidDesktopKey,
  isValidDeviceId, isValidUserId, keyOverlapsSecret, mergeBadges,
  normalizeCode, normalizeCustomCode, normalizeCustomDesktopKey,
  normalizeDesktopKey, parseBoundDevices, parseCodeOptions,
  parseYotoIssueInput, toNullProtoMap,
} from "./validation.mjs";
import * as coreBarrel from "./index.mjs";

import * as badgeServerCrypto from "../badge-server/crypto.mjs";
import * as firebaseCrypto from "../badge-firebase/functions/crypto.mjs";
import * as firebaseHttp from "../badge-firebase/functions/http-utils.mjs";
import * as firebaseValidation from "../badge-firebase/functions/validation.mjs";
import yotoWorker from "../yoto-worker/src/index.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));

test("badge-core runtime modules have zero Node-only imports and expose barrel exports", () => {
  for (const file of ["canonical.mjs", "validation.mjs", "crypto-web.mjs", "http.mjs", "index.mjs"]) {
    const src = fs.readFileSync(path.join(HERE, file), "utf8");
    assert.equal(/\bnode:[a-z0-9/_-]+/i.test(src), false, `${file} must not import node:* built-ins`);
    assert.equal(/\bBuffer\b/.test(src), false, `${file} must not rely on Node Buffer global`);
  }
  assert.equal(typeof coreBarrel.canonicalPayload, "function");
  assert.equal(typeof coreBarrel.canonicalKeyLeasePayload, "function");
  assert.equal(typeof coreBarrel.signKeyLeaseWeb, "function");
  assert.equal(typeof coreBarrel.parseYotoIssueInput, "function");
  assert.equal(typeof coreBarrel.readJsonRequestBody, "function");
});

test("canonical badge and yoto-key-v1 payloads match byte-for-byte specification", () => {
  assert.equal(sanitizeField("  hello\r\n\tworld  ", 20), "hello world");
  assert.equal(sanitizeField(null, 10), "");
  assert.equal(sanitizeField("abcdefghij", 4), "abcd");

  assert.deepEqual(normalizeBadge({ id: "VIP!!", label: "  VIP\tPro ", color: "#aabbcc" }), {
    id: "vip", label: "VIP Pro", color: "#AABBCC",
  });
  assert.deepEqual(normalizeBadge({ id: "!!!", label: "", color: "red" }, "early"), {
    id: "early", label: "Supporter", color: "#1ED760",
  });
  assert.deepEqual(normalizeBadge({ id: "alpha", label: "Alpha", color: "#112233ff" }), {
    id: "alpha", label: "Alpha", color: "#112233FF",
  });

  const badgePayload = canonicalPayload({
    userId: "spotify_user_42", perks: true,
    issuedAt: 1_760_000_000_000, expiresAt: 1_760_604_800_000,
    badges: [
      { id: "vip", label: "VIP", color: "#FFD700" },
      { id: "early", label: "Early", color: "#509BF5" },
    ],
  });
  assert.equal(
    badgePayload,
    "v1\nspotify_user_42\n1\n1760000000000\n1760604800000\nvip\tVIP\t#FFD700\nearly\tEarly\t#509BF5",
  );
  assert.equal(
    canonicalPayload({ userId: "u_none", perks: false, issuedAt: 100, expiresAt: 200, badges: null }),
    "v1\nu_none\n0\n100\n200",
  );

  const keyPayload = canonicalKeyLeasePayload({
    keyId: "RVRA-ABCD-EFGH-JKLM", deviceId: "desktop-device-001", telegramUserId: "1234567890",
    issuedAt: 1_760_000_000_000, activatedAt: 1_760_000_010_000, expiresAt: 1_760_086_400_000,
  });
  assert.equal(
    keyPayload,
    "yoto-key-v1\nRVRA-ABCD-EFGH-JKLM\ndesktop-device-001\n1234567890\n1760000000000\n1760000010000\n1760086400000",
  );
  assert.equal(
    canonicalKeyLeasePayload({
      keyId: "RVRA-1111-2222-3333", deviceId: "dev-12345678", telegramUserId: null,
      issuedAt: 10, activatedAt: 20, expiresAt: 30,
    }),
    "yoto-key-v1\nRVRA-1111-2222-3333\ndev-12345678\n\n10\n20\n30",
  );

  const preparedAssertion = prepareAssertion({
    userId: "u1", perks: 1, badges: [{ id: "sup", label: "Sup", color: "#00ff00" }],
    ttlSeconds: 60.9, now: 1000.8,
  });
  assert.equal(preparedAssertion.issuedAt, 1000);
  assert.equal(preparedAssertion.expiresAt, 61_000);
  assert.equal(preparedAssertion.perks, true);

  const preparedLease = prepareKeyLease({
    keyId: "RVRA-AAAA-BBBB-CCCC", deviceId: "device-1234", telegramUserId: undefined,
    issuedAt: 10.9, activatedAt: 20.7, expiresAt: 30.5, now: 25.4,
  });
  assert.equal(preparedLease.version, 1);
  assert.equal(preparedLease.telegramUserId, "");
  assert.equal(preparedLease.issuedAt, 10);
  assert.equal(preparedLease.activatedAt, 20);
  assert.equal(preparedLease.expiresAt, 30);
  assert.equal(preparedLease.serverTime, 25);
});

test("prototype pollution keys are rejected across validators and map sanitizer", () => {
  for (const bad of ["__proto__", "constructor", "prototype"]) {
    assert.equal(FORBIDDEN_KEYS.has(bad), true);
    assert.equal(isForbiddenKey(bad), true);
    assert.equal(isForbiddenKey(bad.toUpperCase(), true), true);
    assert.equal(isValidUserId(bad), false);
    assert.equal(isValidDesktopKey(bad.toUpperCase()), false);
    assert.equal(isValidDeviceId(bad), false);
    assert.equal(isValidDeviceId(bad.toUpperCase()), false);
  }
  assert.equal(isValidUserId(""), false);
  assert.equal(isValidUserId("."), false);
  assert.equal(isValidUserId(".."), false);
  assert.equal(isValidUserId("a/b"), false);
  assert.equal(isValidUserId("valid_user_123"), true);

  const parsed = JSON.parse('{"__proto__":{"polluted":true},"constructor":"x","prototype":"y","ok":1}');
  const safeMap = toNullProtoMap(parsed);
  assert.equal(Object.getPrototypeOf(safeMap), null);
  assert.equal(Object.hasOwn(safeMap, "__proto__"), false);
  assert.equal(Object.hasOwn(safeMap, "constructor"), false);
  assert.equal(Object.hasOwn(safeMap, "prototype"), false);
  assert.equal(safeMap.ok, 1);
  assert.equal({}.polluted, undefined);
});

test("constant-time byte and token comparisons behave accurately on edge cases", async () => {
  assert.equal(constantTimeEqualBytes(new Uint8Array([]), new Uint8Array([])), true);
  assert.equal(constantTimeEqualBytes(new Uint8Array([1, 2, 3]), new Uint8Array([1, 2, 3])), true);
  assert.equal(constantTimeEqualBytes(new Uint8Array([1, 2, 3]), new Uint8Array([1, 2, 4])), false);
  assert.equal(constantTimeEqualBytes(new Uint8Array([1, 2]), new Uint8Array([1, 2, 3])), false);
  assert.equal(constantTimeEqualBytes("abc", new Uint8Array([97, 98, 99])), false);

  assert.equal(await timingSafeTokenEqualAsync("secret-token-123", "secret-token-123"), true);
  assert.equal(await timingSafeTokenEqualAsync("secret-token-123", "secret-token-124"), false);
  assert.equal(await timingSafeTokenEqualAsync("short", "much-longer-secret"), false);
  assert.equal(await timingSafeTokenEqualAsync("", ""), false);
  assert.equal(await timingSafeTokenEqualAsync("a", ""), false);
  assert.equal(await timingSafeTokenEqualAsync("", "a"), false);
  assert.equal(await timingSafeTokenEqualAsync(null, "a"), false);
  assert.equal(await timingSafeTokenEqualAsync(123, 123), false);
  assert.equal(await timingSafeTokenEqualAsync("token-\u2603", "token-\u2603"), true);
});

test("base64 and base64url helpers round-trip binary data and reject malformed input", () => {
  const samples = [
    new Uint8Array([]),
    new Uint8Array([0]),
    new Uint8Array([0xfb, 0xff]),
    new Uint8Array([0xfb, 0xff, 0xfe]),
    new Uint8Array(Array.from({ length: 256 }, (_, i) => i)),
    new Uint8Array(Array.from({ length: 40_000 }, (_, i) => (i * 37) & 0xff)),
  ];
  for (const sample of samples) {
    assert.deepEqual(base64ToBytes(bytesToBase64(sample)), sample);
    const b64url = bytesToBase64Url(sample);
    assert.equal(/[+/=]/.test(b64url), false);
    assert.deepEqual(base64UrlToBytes(b64url), sample);
  }
  assert.equal(bytesToBase64Url(new Uint8Array([0xfb, 0xff])), "-_8");
  assert.deepEqual(base64UrlToBytes("-_8="), new Uint8Array([0xfb, 0xff]));
  assert.deepEqual(base64UrlToBytes("QQ=="), new Uint8Array([65]));
  assert.deepEqual(base64UrlToBytes("QQ"), new Uint8Array([65]));

  for (const bad of ["not!valid", "abc"]) {
    assert.throws(() => base64ToBytes(bad), /invalid_base64/);
  }
  for (const bad of ["a", "ab+c", "ab/c", "QQ=", null]) {
    assert.throws(() => base64UrlToBytes(bad), /invalid_base64url/);
  }
});

test("WebCrypto ECDSA P-256 DER signatures interoperate bidirectionally with Node crypto", async () => {
  const pair = await generateEcdsaP256KeyPair();

  const edgeP1363 = new Uint8Array(64);
  edgeP1363[2] = 0x7f;
  edgeP1363[31] = 0x01;
  edgeP1363[32] = 0x80;
  edgeP1363[63] = 0xff;
  const edgeDer = p1363ToDer(edgeP1363, 32);
  assert.deepEqual(derToP1363(edgeDer, 32), edgeP1363);

  assert.equal(derToP1363(new Uint8Array([...edgeDer, 0x00]), 32), null);
  assert.equal(derToP1363(new Uint8Array([0x31, ...edgeDer.subarray(1)]), 32), null);
  assert.equal(derToP1363(new Uint8Array([0x30, 0x06, 0x02, 0x02, 0x00, 0x01, 0x02, 0x01, 0x01]), 32), null);

  for (let i = 0; i < 30; i += 1) {
    const webLease = await signKeyLeaseWeb({
      keyId: `RVRA-0000-0000-${String(i).padStart(4, "0")}`, deviceId: "desktop-device-001",
      telegramUserId: "123456", issuedAt: 1_760_000_000_000, activatedAt: 1_760_000_001_000,
      expiresAt: 1_760_086_400_000, privateKey: pair.privateKey, publicKeyB64: pair.publicKeyB64,
      now: 1_760_000_002_000,
    });
    assert.equal(await verifyKeyLeaseWeb(webLease, pair.publicKeyB64), true);
    assert.equal(badgeServerCrypto.verifyKeyLease(webLease, pair.publicKeyB64), true);
    assert.equal(await verifyKeyLeaseWeb({ ...webLease, expiresAt: webLease.expiresAt + 1 }, pair.publicKeyB64), false);

    const nodeLease = badgeServerCrypto.signKeyLease({
      keyId: `RVRA-1111-2222-${String(i).padStart(4, "0")}`, deviceId: "desktop-device-002",
      telegramUserId: "", issuedAt: 1_760_000_000_000, activatedAt: 1_760_000_001_000,
      expiresAt: 1_760_086_400_000, privateKeyB64: pair.privateKeyB64, publicKeyB64: pair.publicKeyB64,
      now: 1_760_000_002_000,
    });
    assert.equal(await verifyKeyLeaseWeb(nodeLease, pair.publicKeyB64), true);
  }

  const webAssertion = await signAssertionWeb({
    userId: "user_web", perks: true, badges: [{ id: "vip", label: "VIP", color: "#FFD700" }],
    ttlSeconds: 3600, privateKeyB64: pair.privateKeyB64, publicKeyB64: pair.publicKeyB64,
    now: 1_760_000_000_000,
  });
  assert.equal(await verifyAssertionWeb(webAssertion, pair.publicKeyB64), true);
  assert.equal(badgeServerCrypto.verifyAssertion(webAssertion, pair.publicKeyB64), true);
  assert.equal(await verifyAssertionWeb({ ...webAssertion, perks: false }, pair.publicKeyB64), false);

  const nodeAssertion = badgeServerCrypto.signAssertion({
    userId: "user_node", perks: false, badges: [], ttlSeconds: 3600,
    privateKeyB64: pair.privateKeyB64, publicKeyB64: pair.publicKeyB64, now: 1_760_000_000_000,
  });
  assert.equal(await verifyAssertionWeb(nodeAssertion, pair.publicKeyB64), true);

  let importCalls = 0;
  const cachedImport = createKeyCache(async (b64) => {
    importCalls += 1;
    return importEcdsaPrivateKey(b64);
  });
  await assert.rejects(() => cachedImport("invalid!!!"));
  const k1 = await cachedImport(pair.privateKeyB64);
  const k2 = await cachedImport(`  ${pair.privateKeyB64}\n`);
  assert.equal(k1, k2);
  assert.equal(importCalls, 2);
});

test("validation helpers cover key formats, Yoto issue inputs, code options and normalizers", () => {
  assert.match(generateDesktopKey(), /^RVRA-[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$/);
  assert.match(generateCode(), /^ORPH-[A-Z2-9]{4}-[A-Z2-9]{4}$/);

  assert.equal(isValidDesktopKey("RVRA-ABCD-EFGH-JKLM"), true);
  assert.equal(isValidDesktopKey("abc"), false);
  assert.equal(isValidDesktopKey("rvra-lower"), false);
  assert.equal(isValidDeviceId("desktop-device-001"), true);
  assert.equal(isValidDeviceId("short"), false);
  assert.equal(isValidDeviceId("bad/device/id"), false);

  assert.equal(normalizeDesktopKey(" rvra-1234 "), "RVRA-1234");
  assert.equal(normalizeCustomDesktopKey("rvra!@#_12.34-a"), "RVRA_12.34-A");
  assert.equal(normalizeCode(" orph-1234 "), "ORPH-1234");
  assert.equal(normalizeCustomCode("orph!12_34-a"), "ORPH12_34-A");

  assert.equal(keyOverlapsSecret("RVRA-AAAA-BBBB-CCCC", "AAAA"), true);
  assert.equal(keyOverlapsSecret("RVRA-AAAA-BBBB-CCCC", "unrelated-secret"), false);
  assert.equal(keyOverlapsSecret("RVRA-AAAA-BBBB-CCCC", ""), false);

  const uuid = "16c59547-7728-45eb-8e5b-bb727646d2f3";
  const fetchReq = new Request("https://keys.example/api/v1/yoto/issue", {
    method: "POST", headers: { "Idempotency-Key": uuid.toUpperCase() },
  });
  assert.deepEqual(
    parseYotoIssueInput(fetchReq, { request_id: uuid, user_id: 42, duration_seconds: MIN_YOTO_DURATION_SECONDS }),
    { requestId: uuid, userId: "42", durationSeconds: MIN_YOTO_DURATION_SECONDS },
  );
  assert.deepEqual(
    parseYotoIssueInput({ headers: { "idempotency-key": [uuid] } }, {
      request_id: uuid, user_id: 99, duration_seconds: MAX_YOTO_DURATION_SECONDS,
    }),
    { requestId: uuid, userId: "99", durationSeconds: MAX_YOTO_DURATION_SECONDS },
  );

  assert.deepEqual(parseYotoIssueInput("not-a-uuid", {}), { error: "invalid_idempotency_key" });
  assert.deepEqual(
    parseYotoIssueInput(uuid, { request_id: "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", user_id: 1, duration_seconds: 3600 }),
    { error: "request_id_mismatch" },
  );
  assert.deepEqual(parseYotoIssueInput(uuid, { request_id: uuid, user_id: 0, duration_seconds: 3600 }), { error: "invalid_user_id" });
  assert.deepEqual(parseYotoIssueInput(uuid, { request_id: uuid, user_id: "123", duration_seconds: 3600 }), { error: "invalid_user_id" });
  assert.deepEqual(parseYotoIssueInput(uuid, { request_id: uuid, user_id: 1, duration_seconds: 1800 }), { error: "invalid_duration_seconds" });
  assert.deepEqual(parseYotoIssueInput(uuid, { request_id: uuid, user_id: 1, duration_seconds: 5400 }), { error: "invalid_duration_seconds" });
  assert.deepEqual(
    parseYotoIssueInput(uuid, { request_id: uuid, user_id: 1, duration_seconds: MAX_YOTO_DURATION_SECONDS + 3600 }),
    { error: "invalid_duration_seconds" },
  );

  assert.deepEqual(
    mergeBadges([{ id: "vip", label: "Old", color: "#000000" }], { id: "vip", label: "New", color: "#FFFFFF" }),
    [{ id: "vip", label: "New", color: "#FFFFFF" }],
  );
  const codeOpts = parseCodeOptions({ maxUses: 3, expiresInHours: 2, perks: false }, 1_000_000);
  assert.equal(codeOpts.perks, false);
  assert.equal(codeOpts.maxUses, 3);
  assert.equal(codeOpts.usesLeft, 3);
  assert.equal(codeOpts.expiresAt, 1_000_000 + 7_200_000);
  assert.deepEqual(parseBoundDevices('["d1", 2]'), ["d1", "2"]);
  assert.deepEqual(parseBoundDevices("not-json"), []);
});

test("HTTP utilities enforce byte limits, parse headers/CORS, and bound rate limiters", async () => {
  assert.deepEqual(parseJsonObjectText(""), {});
  assert.deepEqual(parseJsonObjectText("   "), {});
  assert.deepEqual(parseJsonObjectText('{"ok":true}'), { ok: true });
  for (const invalid of ["[]", "null", "{bad"]) {
    assert.throws(() => parseJsonObjectText(invalid), (err) => err.status === 400 && err.message === "invalid_json");
  }

  const multiByteOverflow = JSON.stringify({ s: "\u{1F600}".repeat(5000) });
  assert.throws(
    () => parseJsonObjectText(multiByteOverflow, MAX_BODY_BYTES),
    (err) => err.status === 413 && err.message === "payload_too_large",
  );

  const okReq = new Request("https://example.test/api", {
    method: "POST",
    headers: { Authorization: "Bearer tok-123", "Content-Type": "application/json" },
    body: JSON.stringify({ hello: "world" }),
  });
  assert.equal(readBearerToken(okReq), "tok-123");
  assert.equal(readBearerToken({ headers: { authorization: "Bearer node-tok" } }), "node-tok");
  assert.equal(readBearerToken({ headers: { authorization: "Basic abc" } }), "");
  assert.equal(getHeader({ headers: { "x-test": ["first", "second"] } }, "X-Test"), "first");
  assert.deepEqual(await readJsonRequestBody(okReq), { hello: "world" });

  const bigReq = new Request("https://example.test/api", {
    method: "POST", body: JSON.stringify({ data: "x".repeat(MAX_BODY_BYTES + 100) }),
  });
  await assert.rejects(() => readJsonRequestBody(bigReq), (err) => err.status === 413 && err.message === "payload_too_large");

  assert.equal(extractForwardedClientIp("1.1.1.1, 2.2.2.2, 3.3.3.3", 1), "3.3.3.3");
  assert.equal(extractForwardedClientIp("1.1.1.1, 2.2.2.2, 3.3.3.3", 2), "2.2.2.2");
  assert.equal(extractForwardedClientIp("", 1), "");

  assert.deepEqual(buildCorsHeaders("https://app.revera.dev", ["https://app.revera.dev"]), {
    "Access-Control-Allow-Origin": "https://app.revera.dev", Vary: "Origin",
  });
  assert.deepEqual(buildCorsHeaders("https://evil.example", ["https://app.revera.dev"]), {});
  assert.deepEqual(buildCorsHeaders("https://any.example", ["*"]), {
    "Access-Control-Allow-Origin": "*", Vary: "Origin",
  });

  const res = jsonResponse({ ok: true }, 201, { "X-Custom": "1" });
  assert.equal(res.status, 201);
  assert.equal(res.headers.get("cache-control"), "no-store");
  assert.equal(res.headers.get("x-content-type-options"), "nosniff");
  assert.equal(res.headers.get("x-custom"), "1");
  assert.deepEqual(await res.json(), { ok: true });

  const errRes = errorResponse(429, "rate_limited", { "Retry-After": "5" });
  assert.equal(errRes.status, 429);
  assert.equal(errRes.headers.get("retry-after"), "5");
  assert.deepEqual(await errRes.json(), { error: "rate_limited" });

  const limiter = createRateLimiter(10_000, 2, 2);
  assert.equal(limiter("ip1", 1000).allowed, true);
  assert.equal(limiter("ip1", 2000).allowed, true);
  const blocked = limiter("ip1", 3000);
  assert.equal(blocked.allowed, false);
  assert.equal(blocked.retryAfterSec, 8);
  assert.equal(limiter("ip1", 11_000).allowed, true);
  assert.equal(limiter("ip2", 11_000).allowed, true);
  assert.equal(limiter("ip3", 11_000).allowed, true);

  const limiters = createRateLimiters({ publicMax: 1 });
  assert.equal(limiters.checkPublicLimit("k", 1000).allowed, true);
  assert.equal(limiters.checkPublicLimit("k", 1001).allowed, false);
});

test("yoto-worker entrypoint resolves badge-core imports cleanly and signs verifiable leases", async () => {
  const pair = await generateEcdsaP256KeyPair();
  const yotoRequests = new Map();
  const desktopKeys = new Map();
  const mockDb = {
    prepare(sql) {
      let args = [];
      const stmt = {
        bind(...values) { args = values; return stmt; },
        async first() {
          if (sql.includes("FROM yoto_requests WHERE request_id = ?")) return yotoRequests.get(args[0]) || null;
          if (sql.includes("FROM desktop_keys WHERE key_id = ?")) return desktopKeys.get(args[0]) || null;
          return null;
        },
        async run() {
          if (sql.startsWith("INSERT INTO desktop_keys")) {
            const [keyId, requestId, tgUser, durationSeconds, issuedAt, expiresAt, maxDevices] = args;
            if (desktopKeys.has(keyId)) throw new Error("UNIQUE constraint failed: desktop_keys.key_id");
            desktopKeys.set(keyId, {
              key_id: keyId, source: "yoto", request_id: requestId, telegram_user_id: tgUser,
              note: "", duration_seconds: durationSeconds, issued_at: issuedAt, expires_at: expiresAt,
              activated_at: null, max_devices: maxDevices, bound_devices: "[]", revoked: 0, revoked_at: null,
            });
            return { meta: { changes: 1 } };
          }
          if (sql.startsWith("INSERT INTO yoto_requests")) {
            const [requestId, userId, durationSeconds, keyId, issuedAt] = args;
            if (yotoRequests.has(requestId)) throw new Error("UNIQUE constraint failed: yoto_requests.request_id");
            yotoRequests.set(requestId, {
              request_id: requestId, user_id: userId, duration_seconds: durationSeconds,
              key_id: keyId, issued_at: issuedAt,
            });
            return { meta: { changes: 1 } };
          }
          if (sql.startsWith("UPDATE desktop_keys SET bound_devices = ?, activated_at = ?")) {
            const [nextBound, nextActivatedAt, keyId, expectedBound] = args;
            const row = desktopKeys.get(keyId);
            if (!row || row.bound_devices !== expectedBound || row.revoked !== 0) return { meta: { changes: 0 } };
            row.bound_devices = nextBound;
            row.activated_at = nextActivatedAt;
            return { meta: { changes: 1 } };
          }
          return { meta: { changes: 0 } };
        },
        async all() { return { results: Array.from(desktopKeys.values()) }; },
      };
      return stmt;
    },
    async batch(statements) {
      const results = [];
      for (const s of statements) results.push(await s.run());
      return results;
    },
  };

  const env = {
    DB: mockDb, YOTO_KEY_MAX_DEVICES: "1", KEY_ADMIN_TOKEN: "worker-admin-token-001",
    KEY_PRIVATE_KEY_B64: pair.privateKeyB64, KEY_PUBLIC_KEY_B64: pair.publicKeyB64,
    YOTO_KEY_DELIVERY_SECRET: "worker-yoto-secret-001",
  };

  const healthRes = await yotoWorker.fetch(new Request("https://keys.example/health"), env);
  assert.equal(healthRes.status, 200);
  const health = await healthRes.json();
  assert.equal(health.ok, true);
  assert.equal(health.yotoEnabled, true);
  assert.equal(health.publicKey, pair.publicKeyB64);

  const reqId = "16c59547-7728-45eb-8e5b-bb727646d2f3";
  const issueRes = await yotoWorker.fetch(new Request("https://keys.example/api/v1/yoto/issue", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${env.YOTO_KEY_DELIVERY_SECRET}`,
      "Content-Type": "application/json", "Idempotency-Key": reqId,
    },
    body: JSON.stringify({ request_id: reqId, user_id: 777, duration_seconds: 86400 }),
  }), env);
  assert.equal(issueRes.status, 200);
  const { key } = await issueRes.json();
  assert.match(key, /^RVRA-[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$/);

  const actRes = await yotoWorker.fetch(new Request("https://keys.example/api/v1/keys/activate", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ key, deviceId: "desktop-worker-001" }),
  }), env);
  assert.equal(actRes.status, 200);
  const lease = await actRes.json();
  assert.equal(await verifyKeyLeaseWeb(lease, pair.publicKeyB64), true);
  assert.equal(badgeServerCrypto.verifyKeyLease(lease, pair.publicKeyB64), true);

  const adminRes = await yotoWorker.fetch(new Request("https://keys.example/api/v1/admin/keys", {
    headers: { Authorization: `Bearer ${env.KEY_ADMIN_TOKEN}` },
  }), env);
  assert.equal(adminRes.status, 200);
  assert.equal(Object.hasOwn((await adminRes.json()).keys, key), true);
});

test("badge-firebase standalone helpers maintain byte-for-byte parity with badge-core", async () => {
  const pair = await generateEcdsaP256KeyPair();
  const badgeInput = { id: "Founder!", label: "  Founder\t1 ", color: "#ffb020" };
  assert.deepEqual(firebaseCrypto.normalizeBadge(badgeInput), normalizeBadge(badgeInput));

  const assertionParams = {
    userId: "fb_user_1", perks: true, issuedAt: 1_760_000_000_000,
    expiresAt: 1_760_604_800_000, badges: [normalizeBadge(badgeInput)],
  };
  assert.equal(firebaseCrypto.canonicalPayload(assertionParams), canonicalPayload(assertionParams));

  const leaseParams = {
    keyId: "RVRA-ABCD-EFGH-JKLM", deviceId: "desktop-device-001",
    telegramUserId: "999", issuedAt: 1000, activatedAt: 2000, expiresAt: 3000,
  };
  assert.equal(firebaseCrypto.canonicalKeyLeasePayload(leaseParams), canonicalKeyLeasePayload(leaseParams));

  const fbAssertion = firebaseCrypto.signAssertion({
    userId: "fb_user_1", perks: true, badges: [badgeInput], ttlSeconds: 3600,
    privateKeyB64: pair.privateKeyB64, publicKeyB64: pair.publicKeyB64, now: 1_760_000_000_000,
  });
  assert.equal(await verifyAssertionWeb(fbAssertion, pair.publicKeyB64), true);

  const fbLease = firebaseCrypto.signKeyLease({
    ...leaseParams, privateKeyB64: pair.privateKeyB64, publicKeyB64: pair.publicKeyB64, now: 2500,
  });
  assert.equal(await verifyKeyLeaseWeb(fbLease, pair.publicKeyB64), true);

  assert.equal(firebaseCrypto.timingSafeTokenEqual("abc", "abc"), true);
  assert.equal(firebaseCrypto.timingSafeTokenEqual("", ""), false);
  assert.equal(firebaseValidation.isValidDocId("__proto__"), false);
  assert.equal(firebaseValidation.isValidDesktopKey("CONSTRUCTOR"), false);
  assert.equal(firebaseValidation.isValidDeviceId("prototype"), false);

  const uuid = "16c59547-7728-45eb-8e5b-bb727646d2f3";
  const fbReq = { headers: { "idempotency-key": uuid } };
  const fbBody = { request_id: uuid, user_id: 123, duration_seconds: 86400 };
  assert.deepEqual(firebaseValidation.parseYotoIssueInput(fbReq, fbBody), parseYotoIssueInput(fbReq, fbBody));

  const fbLimiter = firebaseHttp.createRateLimiter(10_000, 1, 10);
  const coreLimiter = createRateLimiter(10_000, 1, 10);
  assert.deepEqual(fbLimiter("ip", 5000), coreLimiter("ip", 5000));
  assert.deepEqual(fbLimiter("ip", 6000), coreLimiter("ip", 6000));
});
