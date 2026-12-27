import http from "node:http";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import {
  ensureEnv,
  importPrivateKey,
  signAssertion,
  signKeyLease,
  timingSafeTokenEqual,
} from "./crypto.mjs";
import { handleAdminRoutes } from "./handlers-admin.mjs";
import {
  handleGetBadges,
  handleKeyActivateOrVerify,
  handleRedeemBadge,
  handleYotoIssue,
} from "./handlers-public.mjs";
import {
  createRateLimiters,
  getClientIp,
  readBearerToken,
  sendJson,
} from "./http-utils.mjs";
import {
  allocateUniqueDesktopKey,
  createLogWriter,
  createStoreManager,
} from "./store.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));

export async function startServer(opts = {}) {
  const envPath = opts.envPath || path.join(HERE, ".env");
  const dataDir = opts.dataDir || path.join(HERE, "data");
  const logFile = opts.logFile || path.join(HERE, "logs", "badge-server.log");
  const storePath = path.join(dataDir, "store.json");

  const cfg = ensureEnv(envPath);
  const privateKeyObj = importPrivateKey(cfg.privateKeyB64);
  const host = opts.host ?? cfg.host;
  const port = opts.port ?? cfg.port;
  const nowFn = typeof opts.now === "function" ? opts.now : () => Date.now();
  const yotoSecret = String(opts.yotoSecret ?? cfg.yotoSecret ?? "").trim();
  const parsedMaxDevices = Number.parseInt(String(opts.yotoMaxDevices ?? cfg.yotoMaxDevices ?? 1), 10);
  const yotoMaxDevices = Number.isFinite(parsedMaxDevices) && parsedMaxDevices >= 1 ? parsedMaxDevices : 1;
  const parsedHops = Number.parseInt(String(opts.trustedProxyHops ?? process.env.BADGE_TRUSTED_PROXY_HOPS ?? "0"), 10);
  const trustedProxyHops = Number.isFinite(parsedHops) && parsedHops > 0 ? parsedHops : 0;

  const storeManager = createStoreManager(storePath);
  const logWriter = await createLogWriter(logFile);
  const limiters = createRateLimiters(opts.rateLimit);

  const ctx = {
    cfg,
    nowFn,
    yotoSecret,
    yotoMaxDevices,
    store: storeManager.store,
    saveStore: storeManager.saveStore,
    writeLog: logWriter.writeLog,
    limiters,
    signFor: (userId) => {
      const entry = Object.hasOwn(storeManager.store.users, userId) ? storeManager.store.users[userId] : null;
      return signAssertion({
        userId,
        perks: Boolean(entry?.perks),
        badges: entry?.badges || [],
        ttlSeconds: cfg.ttlSeconds,
        privateKeyObj,
        publicKeyB64: cfg.publicKeyB64,
        now: nowFn(),
      });
    },
    signLeaseFor: (entry, deviceId, now) =>
      signKeyLease({
        keyId: entry.key,
        deviceId,
        telegramUserId: entry.telegramUserId || "",
        issuedAt: entry.issuedAt,
        activatedAt: entry.activatedAt || now,
        expiresAt: entry.expiresAt,
        privateKeyObj,
        publicKeyB64: cfg.publicKeyB64,
        now,
      }),
    isAuthorized: (req) => {
      const token = readBearerToken(req);
      return Boolean(token) && timingSafeTokenEqual(token, cfg.adminToken);
    },
    isYotoAuthorized: (req) => {
      if (!yotoSecret) return false;
      const token = readBearerToken(req);
      return Boolean(token) && timingSafeTokenEqual(token, yotoSecret);
    },
    allocateUniqueDesktopKey: (customKey = "") =>
      allocateUniqueDesktopKey(storeManager.store, yotoSecret, customKey),
  };

  const server = http.createServer(async (req, res) => {
    try {
      const parsedUrl = new URL(req.url || "/", "http://127.0.0.1");
      const pathname = parsedUrl.pathname;
      const method = req.method || "GET";
      const clientIp = getClientIp(req, trustedProxyHops);

      if (method === "GET" && pathname === "/health") {
        sendJson(res, 200, { ok: true, publicKey: cfg.publicKeyB64, yotoEnabled: Boolean(yotoSecret) });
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
        handleGetBadges(ctx, res, clientIp, pathname);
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
      if (status >= 500) {
        logWriter.writeLog(`error status=${status} msg=${err?.message || err}`);
      }
      if (!res.headersSent) {
        sendJson(res, status, { error: code });
      }
    }
  });

  server.requestTimeout = 10_000;
  server.headersTimeout = 10_000;

  await new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(port, host, () => {
      server.off("error", reject);
      resolve();
    });
  });

  const addr = server.address();
  const actualPort = typeof addr === "object" && addr ? addr.port : port;
  const boundUrl = `http://${host === "0.0.0.0" ? "127.0.0.1" : host}:${actualPort}`;
  logWriter.writeLog(`listening url=${boundUrl}`);

  return {
    server,
    config: cfg,
    port: actualPort,
    url: boundUrl,
    close: async () => {
      await new Promise((resolve) => server.close(() => resolve()));
      await Promise.allSettled([storeManager.flush(), logWriter.flush()]);
    },
  };
}

if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) {
  startServer()
    .then((handle) => {
      process.stdout.write(`Revera badge server listening on ${handle.url}\n`);
      process.stdout.write(`Public key: ${handle.config.publicKeyB64}\n`);
    })
    .catch((err) => {
      process.stderr.write(`Failed to start badge server: ${err?.message || err}\n`);
      process.exitCode = 1;
    });
}
