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
}


// Observe only completed audio-licence HTTP status. No header, body, URL query or cookie is forwarded.
if (browser.webRequest && browser.webRequest.onCompleted) {
  browser.webRequest.onCompleted.addListener((d) => {
    if (d.tabId < 0 || !d.documentUrl || d.frameId !== 0) return;
    try {
      const url = new URL(d.url);
      const page = new URL(d.documentUrl);
      if (page.origin !== "https://open.spotify.com" || url.protocol !== "https:" ||
          !(url.hostname === "spotify.com" || url.hostname.endsWith(".spotify.com")) ||
          url.pathname !== "/widevine-license/v1/audio/license" ||
          !Number.isInteger(d.statusCode) || d.statusCode < 100 || d.statusCode > 599) return;
      browser.tabs.sendMessage(d.tabId, {
        type: "revera_audio_licence_status", status: d.statusCode,
        page: page.href, at: d.timeStamp
      }, { frameId: 0 }).catch(() => {});
    } catch (_) {}
  }, { urls: ["https://*.spotify.com/widevine-license/v1/audio/license*"] });
}
