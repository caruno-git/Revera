// R3919-01. Keep this listener within the bridge's existing host permissions.
if (browser.webRequest && browser.webRequest.onBeforeSendHeaders) {
  const packages = new Set(["app.revera.dev", "app.revera.dev.debug",
                            "app.revera.automixlab", "app.revera.automixlab.debug"]);
  browser.webRequest.onBeforeSendHeaders.addListener(
    ({requestHeaders}) => {
      if (!requestHeaders) return {};
      const keep = h => (h.name || "").toLowerCase() !== "x-requested-with" ||
        !(h.value || "").split(",").some(v => packages.has(v.trim().toLowerCase()));
      if (requestHeaders.every(keep)) return {};
      return {requestHeaders: requestHeaders.filter(keep)};
    },
    {urls: ["https://*.spotify.com/*", "https://*.spotifycdn.com/*", "https://*.scdn.co/*"]},
    ["blocking", "requestHeaders"]
  );
}

// Background script:
// 1. Strips Spotify CSP on main/sub frames ONLY (zero overhead on scripts/styles/API).
// 2. Patches Access-Control-Allow-Headers on CORS preflight OPTIONS responses for
//    *.spotify.com, *.spotifycdn.com, and *.scdn.co to allow 'user-agent'.
// 3. Seeds migrated Spotify cookies via browser.cookies.set on first GeckoView boot.

let nativePort = null;
let reconnectTimer = null;

if (browser.webRequest && browser.webRequest.onHeadersReceived) {
  // Listener 1: strip CSP only on HTML documents (1-2 requests per load).
  browser.webRequest.onHeadersReceived.addListener(
    (details) => {
      if (!details.responseHeaders) return {};
      const out = details.responseHeaders.filter((h) => {
        const lower = (h.name || "").toLowerCase();
        return lower !== "content-security-policy" && lower !== "content-security-policy-report-only";
      });
      return { responseHeaders: out };
    },
    { urls: ["https://*.spotify.com/*"], types: ["main_frame", "sub_frame"] },
    ["blocking", "responseHeaders"]
  );

  // Listener 2: patch CORS preflight OPTIONS responses only (never blocks normal GET/POST/JS/CSS).
  browser.webRequest.onHeadersReceived.addListener(
    (details) => {
      if (details.method !== "OPTIONS" || !details.responseHeaders) return {};
      let hasAcah = false;
      const out = [];
      for (const h of details.responseHeaders) {
        const lower = (h.name || "").toLowerCase();
        if (lower === "access-control-allow-headers") {
          hasAcah = true;
          const val = h.value || "";
          if (val !== "*" && !/\buser-agent\b/i.test(val)) {
            out.push({ name: h.name, value: val ? `${val}, user-agent` : "user-agent" });
          } else {
            out.push(h);
          }
        } else {
          out.push(h);
        }
      }
      if (!hasAcah) {
        out.push({ name: "Access-Control-Allow-Headers", value: "user-agent" });
      }
      return { responseHeaders: out };
    },
    {
      urls: ["https://*.spotify.com/*", "https://*.spotifycdn.com/*", "https://*.scdn.co/*"],
      types: ["xmlhttprequest"]
    },
    ["blocking", "responseHeaders"]
  );
  // Listener 3: drop non-essential visual/beacon assets inside the hidden open.spotify.com
  // player tab only (never touches accounts.spotify.com login or NeckoHttp tabId=-1 requests).
  if (browser.webRequest.onBeforeRequest) {
    browser.webRequest.onBeforeRequest.addListener(
      (details) => {
        if (details.tabId < 0) return {};
        const doc = details.documentUrl || details.originUrl || "";
        if (!doc.startsWith("https://open.spotify.com/")) return {};
        return { cancel: true };
      },
      {
        urls: ["https://*.scdn.co/*", "https://*.spotifycdn.com/*", "https://*.spotify.com/*"],
        types: ["image", "font", "beacon"]
      },
      ["blocking"]
    );
  }
}

async function seedCookies(cookies) {
  if (!browser.cookies || !Array.isArray(cookies) || cookies.length === 0) {
    if (nativePort) try { nativePort.postMessage({ type: "cookies_seeded", count: 0 }); } catch (_) {}
    return;
  }
  let count = 0;
  const expirationDate = Math.floor(Date.now() / 1000) + 365 * 24 * 3600;
  for (const c of cookies) {
    if (!c || !c.name || !c.value) continue;
    try {
      await browser.cookies.set({
        url: c.url || "https://open.spotify.com/",
        name: String(c.name),
        value: String(c.value),
        domain: c.domain || ".spotify.com",
        path: c.path || "/",
        secure: true,
        httpOnly: c.name === "sp_dc" || c.name === "sp_key",
        sameSite: "no_restriction",
        expirationDate,
      });
      count++;
    } catch (_) {}
  }
  if (nativePort) try { nativePort.postMessage({ type: "cookies_seeded", count }); } catch (_) {}
}

function connectNative() {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  try {
    const port = browser.runtime.connectNative("revera_bridge");
    nativePort = port;
    port.onMessage.addListener((msg) => {
      if (msg && msg.type === "seed_cookies") {
        seedCookies(msg.cookies);
      }
    });
    port.onDisconnect.addListener(() => {
      if (nativePort === port) nativePort = null;
      reconnectTimer = setTimeout(connectNative, 500);
    });
  } catch (_) {
    nativePort = null;
    reconnectTimer = setTimeout(connectNative, 500);
  }
}

connectNative();
