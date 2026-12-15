// Background script:
// 1. Strips Spotify CSP on main/sub frames so the MAIN-world bridge & eval run cleanly.
// 2. Patches Access-Control-Allow-Headers on Spotify / SpotifyCDN responses to allow
//    'user-agent' (works around GeckoView desktop-mode CORS preflight rejection).
// 3. Seeds migrated Spotify cookies via browser.cookies.set on first GeckoView boot.

let nativePort = null;
let reconnectTimer = null;

if (browser.webRequest && browser.webRequest.onHeadersReceived) {
  browser.webRequest.onHeadersReceived.addListener(
    (details) => {
      if (!details.responseHeaders) return {};
      const isFrame = details.type === "main_frame" || details.type === "sub_frame";
      let hasAcah = false;
      let hasAcao = false;
      const out = [];
      for (const h of details.responseHeaders) {
        const lower = (h.name || "").toLowerCase();
        if (isFrame && (lower === "content-security-policy" || lower === "content-security-policy-report-only")) {
          continue;
        }
        if (lower === "access-control-allow-origin") {
          hasAcao = true;
          out.push(h);
        } else if (lower === "access-control-allow-headers") {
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
      if (!hasAcah && (hasAcao || details.method === "OPTIONS")) {
        out.push({ name: "Access-Control-Allow-Headers", value: "user-agent" });
      }
      return { responseHeaders: out };
    },
    { urls: ["https://*.spotify.com/*", "https://*.spotifycdn.com/*"] },
    ["blocking", "responseHeaders"]
  );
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
