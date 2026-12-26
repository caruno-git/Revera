import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { verifyAssertion, verifyKeyLease } from "./crypto.mjs";
import { startServer } from "./server.mjs";

test("badge server e2e issuance, redemption, verification and revocation", async (t) => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "orpheon-badge-test-"));
  const envPath = path.join(tmpDir, ".env");
  const dataDir = path.join(tmpDir, "data");
  const logFile = path.join(tmpDir, "logs", "server.log");

  const handle = await startServer({ envPath, dataDir, logFile, host: "127.0.0.1", port: 0 });
  t.after(async () => {
    await handle.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  });

  assert.equal(fs.existsSync(envPath), true);

  const healthRes = await fetch(`${handle.url}/health`);
  assert.equal(healthRes.status, 200);
  const health = await healthRes.json();
  assert.equal(health.ok, true);
  assert.equal(health.publicKey, handle.config.publicKeyB64);

  const unauthRes = await fetch(`${handle.url}/api/v1/admin/users`);
  assert.equal(unauthRes.status, 401);

  const adminHeaders = {
    Authorization: `Bearer ${handle.config.adminToken}`,
    "Content-Type": "application/json",
  };

  const grantRes = await fetch(`${handle.url}/api/v1/admin/grant`, {
    method: "POST",
    headers: adminHeaders,
    body: JSON.stringify({
      userId: "user_alpha",
      perks: true,
      badge: { id: "vip", label: "VIP", color: "#FFD700" },
    }),
  });
  assert.equal(grantRes.status, 200);
  const granted = await grantRes.json();
  assert.equal(granted.userId, "user_alpha");
  assert.equal(granted.perks, true);
  assert.equal(granted.badges.length, 1);
  assert.equal(verifyAssertion(granted, health.publicKey), true);

  const fetchRes = await fetch(`${handle.url}/api/v1/badges/user_alpha`);
  assert.equal(fetchRes.status, 200);
  const fetched = await fetchRes.json();
  assert.equal(verifyAssertion(fetched, health.publicKey), true);
  assert.equal(fetched.badges[0].label, "VIP");

  const tampered = { ...fetched, perks: false };
  assert.equal(verifyAssertion(tampered, health.publicKey), false);

  const codeRes = await fetch(`${handle.url}/api/v1/admin/codes`, {
    method: "POST",
    headers: adminHeaders,
    body: JSON.stringify({
      badge: { id: "early", label: "Early", color: "#509BF5" },
      perks: true,
      maxUses: 1,
    }),
  });
  assert.equal(codeRes.status, 201);
  const createdCode = await codeRes.json();
  assert.match(createdCode.code, /^ORPH-[A-Z0-9]{4}-[A-Z0-9]{4}$/);

  const redeemOk = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "user_beta", code: createdCode.code.toLowerCase() }),
  });
  assert.equal(redeemOk.status, 200);
  const redeemed = await redeemOk.json();
  assert.equal(verifyAssertion(redeemed, health.publicKey), true);
  assert.equal(redeemed.badges[0].id, "early");

  const redeemAgain = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "user_gamma", code: createdCode.code }),
  });
  assert.equal(redeemAgain.status, 409);

  const redeemInvalid = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "user_gamma", code: "NOPE-0000" }),
  });
  assert.equal(redeemInvalid.status, 404);

  const revokeRes = await fetch(`${handle.url}/api/v1/admin/revoke`, {
    method: "POST",
    headers: adminHeaders,
    body: JSON.stringify({ userId: "user_alpha" }),
  });
  assert.equal(revokeRes.status, 200);
  const revoked = await revokeRes.json();
  assert.equal(revoked.perks, false);
  assert.equal(revoked.badges.length, 0);
  assert.equal(verifyAssertion(revoked, health.publicKey), true);
});

test("badge server blocks prototype keys and enforces rate limits", async (t) => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "orpheon-badge-sec-"));
  const envPath = path.join(tmpDir, ".env");
  const dataDir = path.join(tmpDir, "data");
  const logFile = path.join(tmpDir, "logs", "server.log");

  const handle = await startServer({
    envPath,
    dataDir,
    logFile,
    host: "127.0.0.1",
    port: 0,
    rateLimit: { windowMs: 60_000, publicMax: 50, redeemMax: 2, adminMax: 50, adminFailMax: 2 },
  });
  t.after(async () => {
    await handle.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  });

  const adminHeaders = {
    Authorization: `Bearer ${handle.config.adminToken}`,
    "Content-Type": "application/json",
  };

  const codeRes = await fetch(`${handle.url}/api/v1/admin/codes`, {
    method: "POST",
    headers: adminHeaders,
    body: JSON.stringify({ maxUses: 5 }),
  });
  const { code } = await codeRes.json();

  const protoGet = await fetch(`${handle.url}/api/v1/badges/__proto__`);
  assert.equal(protoGet.status, 400);

  const protoRedeem = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "__proto__", code }),
  });
  assert.equal(protoRedeem.status, 400);

  const otherUser = await (await fetch(`${handle.url}/api/v1/badges/innocent_user`)).json();
  assert.equal(otherUser.perks, false);
  assert.equal(otherUser.badges.length, 0);

  const r2 = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "u1", code: "BAD-CODE" }),
  });
  assert.equal(r2.status, 404);

  const r3 = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "u1", code: "BAD-CODE" }),
  });
  assert.equal(r3.status, 429);

  const a1 = await fetch(`${handle.url}/api/v1/admin/users`, { headers: { Authorization: "Bearer wrong" } });
  const a2 = await fetch(`${handle.url}/api/v1/admin/users`, { headers: { Authorization: "Bearer wrong" } });
  const a3 = await fetch(`${handle.url}/api/v1/admin/users`, { headers: { Authorization: "Bearer wrong" } });
  assert.equal(a1.status, 401);
  assert.equal(a2.status, 401);
  assert.equal(a3.status, 429);
});

test("badge server rejects bad payloads, oversized bodies, all forbidden keys and handles idempotent redeem", async (t) => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "orpheon-badge-edge-"));
  const envPath = path.join(tmpDir, ".env");
  const dataDir = path.join(tmpDir, "data");
  const logFile = path.join(tmpDir, "logs", "server.log");

  const handle = await startServer({
    envPath,
    dataDir,
    logFile,
    host: "127.0.0.1",
    port: 0,
    rateLimit: { windowMs: 60_000, publicMax: 100, redeemMax: 100, adminMax: 100, adminFailMax: 100 },
  });
  t.after(async () => {
    await handle.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  });

  const adminHeaders = {
    Authorization: `Bearer ${handle.config.adminToken}`,
    "Content-Type": "application/json",
  };

  for (const badKey of ["__proto__", "constructor", "prototype"]) {
    assert.equal((await fetch(`${handle.url}/api/v1/badges/${badKey}`)).status, 400);
    assert.equal(
      (await fetch(`${handle.url}/api/v1/admin/grant`, {
        method: "POST",
        headers: adminHeaders,
        body: JSON.stringify({ userId: badKey, perks: true }),
      })).status,
      400,
    );
    assert.equal(
      (await fetch(`${handle.url}/api/v1/admin/revoke`, {
        method: "POST",
        headers: adminHeaders,
        body: JSON.stringify({ userId: badKey }),
      })).status,
      400,
    );
  }

  const badJson = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: "{not-json",
  });
  assert.equal(badJson.status, 400);

  const arrayJson = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: "[]",
  });
  assert.equal(arrayJson.status, 400);

  const huge = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "u1", code: "A".repeat(20_000) }),
  });
  assert.equal(huge.status, 413);

  const codeRes = await fetch(`${handle.url}/api/v1/admin/codes`, {
    method: "POST",
    headers: adminHeaders,
    body: JSON.stringify({ maxUses: 1 }),
  });
  const { code } = await codeRes.json();

  const first = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "same_user", code }),
  });
  assert.equal(first.status, 200);

  const secondSameUser = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "same_user", code }),
  });
  assert.equal(secondSameUser.status, 200);

  const otherUser = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "other_user", code }),
  });
  assert.equal(otherUser.status, 409);

  // Redeeming a second code merges the new badge instead of overwriting existing ones.
  const secondCodeRes = await fetch(`${handle.url}/api/v1/admin/codes`, {
    method: "POST",
    headers: adminHeaders,
    body: JSON.stringify({
      badge: { id: "founder", label: "Founder", color: "#FFB020" },
      perks: true,
      maxUses: 1,
    }),
  });
  const secondCode = (await secondCodeRes.json()).code;
  const mergedRes = await fetch(`${handle.url}/api/v1/badges/redeem`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: "same_user", code: secondCode }),
  });
  assert.equal(mergedRes.status, 200);
  const merged = await mergedRes.json();
  assert.deepEqual(merged.badges.map((b) => b.id).sort(), ["founder", "supporter"]);
});

test("yoto files key issuance contract, idempotency, desktop activation, expiry and revocation", async (t) => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "revera-yoto-test-"));
  const envPath = path.join(tmpDir, ".env");
  const dataDir = path.join(tmpDir, "data");
  const logFile = path.join(tmpDir, "logs", "server.log");
  let fakeNow = 1_760_000_000_000;
  const yotoSecret = "yoto-live-secret-token-9f8e7d6c5b4a";

  const handle = await startServer({
    envPath,
    dataDir,
    logFile,
    host: "127.0.0.1",
    port: 0,
    yotoSecret,
    yotoMaxDevices: 1,
    now: () => fakeNow,
    rateLimit: { windowMs: 60_000, publicMax: 100, redeemMax: 100, adminMax: 100, adminFailMax: 100, yotoMax: 100, yotoFailMax: 100, keyActivateMax: 100 },
  });
  t.after(async () => {
    await handle.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  });

  const health = await (await fetch(`${handle.url}/health`)).json();
  assert.equal(health.ok, true);
  assert.equal(health.yotoEnabled, true);

  const reqUuid = "16c59547-7728-45eb-8e5b-bb727646d2f3";
  const badAuth = await fetch(`${handle.url}/api/v1/yoto/issue`, {
    method: "POST",
    headers: {
      Authorization: "Bearer wrong-secret",
      "Content-Type": "application/json",
      "Idempotency-Key": reqUuid,
    },
    body: JSON.stringify({ request_id: reqUuid, user_id: 1234567890, duration_seconds: 86400 }),
  });
  assert.equal(badAuth.status, 401);

  const mismatchedIdem = await fetch(`${handle.url}/api/v1/yoto/issue`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${yotoSecret}`,
      "Content-Type": "application/json",
      "Idempotency-Key": reqUuid,
    },
    body: JSON.stringify({ request_id: "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", user_id: 1234567890, duration_seconds: 86400 }),
  });
  assert.equal(mismatchedIdem.status, 400);

  const badDuration = await fetch(`${handle.url}/api/v1/yoto/issue`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${yotoSecret}`,
      "Content-Type": "application/json",
      "Idempotency-Key": reqUuid,
    },
    body: JSON.stringify({ request_id: reqUuid, user_id: 1234567890, duration_seconds: 1800 }),
  });
  assert.equal(badDuration.status, 400);

  const issueRes1 = await fetch(`${handle.url}/api/v1/yoto/issue`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${yotoSecret}`,
      "Content-Type": "application/json",
      "Idempotency-Key": reqUuid,
    },
    body: JSON.stringify({ request_id: reqUuid, user_id: 1234567890, duration_seconds: 86400 }),
  });
  assert.equal(issueRes1.status, 200);
  const issueRaw = await issueRes1.text();
  assert.ok(Buffer.byteLength(issueRaw, "utf8") <= 4096);
  const issued1 = JSON.parse(issueRaw);
  assert.deepEqual(Object.keys(issued1), ["key"]);
  assert.match(issued1.key, /^RVRA-[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}$/);
  assert.equal(issued1.key.includes(yotoSecret), false);

  const issueRes2 = await fetch(`${handle.url}/issue`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${yotoSecret}`,
      "Content-Type": "application/json",
      "Idempotency-Key": reqUuid.toUpperCase(),
    },
    body: JSON.stringify({ request_id: reqUuid, user_id: 1234567890, duration_seconds: 86400 }),
  });
  assert.equal(issueRes2.status, 200);
  const issued2 = await issueRes2.json();
  assert.equal(issued2.key, issued1.key);

  const conflictRes = await fetch(`${handle.url}/api/v1/yoto/issue`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${yotoSecret}`,
      "Content-Type": "application/json",
      "Idempotency-Key": reqUuid,
    },
    body: JSON.stringify({ request_id: reqUuid, user_id: 999999, duration_seconds: 86400 }),
  });
  assert.equal(conflictRes.status, 409);

  const verifyBeforeActivate = await fetch(`${handle.url}/api/v1/keys/verify`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ key: issued1.key, deviceId: "desktop-device-001" }),
  });
  assert.equal(verifyBeforeActivate.status, 409);

  const activateRes = await fetch(`${handle.url}/api/v1/keys/activate`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ key: issued1.key.toLowerCase(), deviceId: "desktop-device-001" }),
  });
  assert.equal(activateRes.status, 200);
  const lease = await activateRes.json();
  assert.equal(lease.keyId, issued1.key);
  assert.equal(lease.deviceId, "desktop-device-001");
  assert.equal(lease.telegramUserId, "1234567890");
  assert.equal(lease.expiresAt, fakeNow + 86400 * 1000);
  assert.equal(verifyKeyLease(lease, health.publicKey), true);
  assert.equal(verifyKeyLease({ ...lease, expiresAt: lease.expiresAt + 1000 }, health.publicKey), false);

  const otherDevice = await fetch(`${handle.url}/api/v1/keys/activate`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ key: issued1.key, deviceId: "desktop-device-002" }),
  });
  assert.equal(otherDevice.status, 409);

  const verifyOk = await fetch(`${handle.url}/api/v1/keys/verify`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ key: issued1.key, deviceId: "desktop-device-001" }),
  });
  assert.equal(verifyOk.status, 200);
  const verifiedLease = await verifyOk.json();
  assert.equal(verifyKeyLease(verifiedLease, health.publicKey), true);

  const adminHeaders = {
    Authorization: `Bearer ${handle.config.adminToken}`,
    "Content-Type": "application/json",
  };
  const manualRes = await fetch(`${handle.url}/api/v1/admin/keys/create`, {
    method: "POST",
    headers: adminHeaders,
    body: JSON.stringify({ durationHours: 48, maxDevices: 2, telegramUserId: "55555", note: "tester" }),
  });
  assert.equal(manualRes.status, 201);
  const manualKey = await manualRes.json();
  assert.match(manualKey.key, /^RVRA-[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}$/);

  const revokeRes = await fetch(`${handle.url}/api/v1/admin/keys/revoke`, {
    method: "POST",
    headers: adminHeaders,
    body: JSON.stringify({ key: manualKey.key }),
  });
  assert.equal(revokeRes.status, 200);
  assert.equal((await revokeRes.json()).revokedCount, 1);

  const revokedActivate = await fetch(`${handle.url}/api/v1/keys/activate`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ key: manualKey.key, deviceId: "desktop-device-001" }),
  });
  assert.equal(revokedActivate.status, 403);

  fakeNow += 86400 * 1000 + 1;
  const expiredVerify = await fetch(`${handle.url}/api/v1/keys/verify`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ key: issued1.key, deviceId: "desktop-device-001" }),
  });
  assert.equal(expiredVerify.status, 410);
});
