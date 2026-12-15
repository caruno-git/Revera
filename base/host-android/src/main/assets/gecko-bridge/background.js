// Background script:
// 1. Strips Spotify CSP on main/sub frames so the MAIN-world bridge & eval run cleanly.
// 2. Patches Access-Control-Allow-Headers on Spotify / SpotifyCDN responses to allow
//    'user-agent' (works around GeckoView desktop-mode CORS preflight rejection).
// 3. Seeds migrated Spotify cookies via browser.cookies.set on first GeckoView boot.
// 4. Maintains a self-reconnecting native GeckoView messaging port ("revera_bridge")
//    and forwards evaluate / evaluateValue commands to the active open.spotify.com content script.

let nativePort = null;
let reconnectTimer = null;
let activeTabId = null;
const pendingToContent = [];
const pendingToNative = [];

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

function sendToNative(payload) {
  if (nativePort) {
    try {
      nativePort.postMessage(payload);
      return;
    } catch (_) {}
  }
  if (pendingToNative.length < 128) pendingToNative.push(payload);
}

function flushToNative() {
  if (!nativePort) return;
  while (pendingToNative.length > 0) {
    const item = pendingToNative.shift();
    try {
      nativePort.postMessage(item);
    } catch (_) {
      pendingToNative.unshift(item);
      break;
    }
  }
}

function dispatchToTab(tabId, msg) {
  return browser.tabs.sendMessage(tabId, msg).catch(() => {
    if (msg.type === "eval") {
      if (pendingToContent.length < 64) pendingToContent.push(msg);
    } else if (msg.type === "eval_val" && typeof msg.reqId === "number") {
      sendToNative({ type: "eval_res", reqId: msg.reqId, value: "null" });
    }
  });
}

function flushToContent() {
  if (activeTabId === null) return;
  const tabId = activeTabId;
  while (pendingToContent.length > 0) {
    const msg = pendingToContent.shift();
    dispatchToTab(tabId, msg);
  }
}

async function seedCookies(cookies) {
  if (!browser.cookies || !Array.isArray(cookies) || cookies.length === 0) {
    sendToNative({ type: "cookies_seeded", count: 0 });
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
  sendToNative({ type: "cookies_seeded", count });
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
      if (!msg) return;
      if (msg.type === "seed_cookies") {
        seedCookies(msg.cookies);
        return;
      }
      if ((msg.type !== "eval" && msg.type !== "eval_val") || typeof msg.script !== "string") return;
      if (activeTabId !== null) {
        dispatchToTab(activeTabId, msg);
      } else {
        browser.tabs.query({ url: "https://*.spotify.com/*" }).then((tabs) => {
          if (tabs && tabs.length > 0 && typeof tabs[0].id === "number") {
            activeTabId = tabs[0].id;
            dispatchToTab(activeTabId, msg);
          } else if (msg.type === "eval") {
            if (pendingToContent.length < 64) pendingToContent.push(msg);
          } else if (msg.type === "eval_val" && typeof msg.reqId === "number") {
            sendToNative({ type: "eval_res", reqId: msg.reqId, value: "null" });
          }
        }).catch(() => {
          if (msg.type === "eval" && pendingToContent.length < 64) pendingToContent.push(msg);
        });
      }
    });
    port.onDisconnect.addListener(() => {
      if (nativePort === port) nativePort = null;
      reconnectTimer = setTimeout(connectNative, 250);
    });
    flushToNative();
  } catch (_) {
    nativePort = null;
    reconnectTimer = setTimeout(connectNative, 250);
  }
}

browser.runtime.onMessage.addListener((msg, sender) => {
  if (sender && sender.tab && typeof sender.tab.id === "number") {
    activeTabId = sender.tab.id;
  }
  if (!msg) return;
  if (msg.type === "content_ready") {
    flushToContent();
  } else if (msg.type === "host_msg" && typeof msg.payload === "string") {
    sendToNative({ type: "host_msg", payload: msg.payload });
  } else if (msg.type === "eval_res" && typeof msg.reqId === "number") {
    sendToNative({ type: "eval_res", reqId: msg.reqId, value: msg.value ?? "null" });
  }
});

connectNative();
