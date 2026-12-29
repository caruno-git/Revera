import { initializeApp } from "firebase-admin/app";
import { getFirestore } from "firebase-admin/firestore";
import { defineSecret } from "firebase-functions/params";
import { onRequest } from "firebase-functions/v2/https";
import { signAssertion, signKeyLease, timingSafeTokenEqual } from "./crypto.mjs";
import { handleAdminRoutes } from "./handlers-admin.mjs";
import {
  handleGetBadges,
  handleKeyActivateOrVerify,
  handleRedeemBadge,
  handleYotoIssue,
} from "./handlers-public.mjs";
import { createLimiters, getClientIp, readBearerToken, sendJson } from "./http-utils.mjs";
import { TTL_SECONDS } from "./validation.mjs";

initializeApp();
const db = getFirestore();

const ADMIN_TOKEN = defineSecret("BADGE_ADMIN_TOKEN");
const PRIVATE_KEY_B64 = defineSecret("BADGE_PRIVATE_KEY_B64");
const PUBLIC_KEY_B64 = defineSecret("BADGE_PUBLIC_KEY_B64");
const YOTO_SECRET = defineSecret("YOTO_KEY_DELIVERY_SECRET");

const limiters = createLimiters();

export const api = onRequest(
  {
    region: "europe-west1",
    maxInstances: 10,
    concurrency: 80,
    secrets: [ADMIN_TOKEN, PRIVATE_KEY_B64, PUBLIC_KEY_B64, YOTO_SECRET],
  },
  async (req, res) => {
    try {
      const pathname = req.path || "/";
      const method = req.method || "GET";
      const clientIp = getClientIp(req);
      const publicKeyB64 = PUBLIC_KEY_B64.value().trim();
      const privateKeyB64 = PRIVATE_KEY_B64.value().trim();
      const adminToken = ADMIN_TOKEN.value().trim();
      const yotoSecret = YOTO_SECRET.value().trim();

      const ctx = {
        db,
        limiters,
        yotoSecret,
        signFor: (userId, entry) =>
          signAssertion({
            userId,
            perks: Boolean(entry?.perks),
            badges: entry?.badges || [],
            ttlSeconds: TTL_SECONDS,
            privateKeyB64,
            publicKeyB64,
          }),
        signLeaseFor: (entry, deviceId, now) =>
          signKeyLease({
            keyId: entry.key,
            deviceId,
            telegramUserId: entry.telegramUserId || "",
            issuedAt: entry.issuedAt,
            activatedAt: entry.activatedAt || now,
            expiresAt: entry.expiresAt,
            privateKeyB64,
            publicKeyB64,
            now,
          }),
        isAuthorized: () => {
          const token = readBearerToken(req);
          return Boolean(token) && timingSafeTokenEqual(token, adminToken);
        },
        isYotoAuthorized: () => {
          if (!yotoSecret) return false;
          const token = readBearerToken(req);
          return Boolean(token) && timingSafeTokenEqual(token, yotoSecret);
        },
      };

      if (method === "GET" && pathname === "/health") {
        sendJson(res, 200, { ok: true, publicKey: publicKeyB64, yotoEnabled: Boolean(yotoSecret) });
        return;
      }

      if (method === "POST" && (pathname === "/api/v1/yoto/issue" || pathname === "/issue")) {
        await handleYotoIssue(ctx, req, res, clientIp);
        return;
      }

      if (method === "POST" && (pathname === "/api/v1/keys/activate" || pathname === "/api/v1/keys/verify")) {
        await handleKeyActivateOrVerify(ctx, req, res, clientIp, pathname === "/api/v1/keys/activate");
        return;
      }

      if (method === "GET" && pathname.startsWith("/api/v1/badges/")) {
        await handleGetBadges(ctx, res, clientIp, pathname);
        return;
      }

      if (method === "POST" && pathname === "/api/v1/badges/redeem") {
        await handleRedeemBadge(ctx, req, res, clientIp);
        return;
      }

      if (pathname.startsWith("/api/v1/admin/")) {
        const handled = await handleAdminRoutes(ctx, req, res, clientIp, method, pathname);
        if (handled) return;
      }

      sendJson(res, 404, { error: "not_found" });
    } catch (err) {
      const status = err?.status || 500;
      const code = status === 500 ? "internal_error" : err.message;
      sendJson(res, status, { error: code });
    }
  },
);
