// Background script: strips Spotify's CSP so the MAIN-world bridge & eval run cleanly,
// maintains a self-reconnecting native GeckoView messaging port ("revera_bridge"),
// and forwards evaluate / evaluateValue commands to the active open.spotify.com content script.

let nativePort = null;
let reconnectTimer = null;
let activeTabId = null;
const pendingToContent = [];
const pendingToNative = [];

// Strip CSP headers on Spotify frames so content.js MAIN-world shim & eval are never blocked.
if (browser.webRequest && browser.webRequest.onHeadersReceived) {
  browser.webRequest.onHeadersReceived.addListener(
    (details) => {
      if (!details.responseHeaders) return {};
      const filtered = details.responseHeaders.filter((h) => {
        const name = (h.name || "").toLowerCase();
        return name !== "content-security-policy" && name !== "content-security-policy-report-only";
      });
      return { responseHeaders: filtered };
    },
    { urls: ["https://*.spotify.com/*"], types: ["main_frame", "sub_frame"] },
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

function connectNative() {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  try {
    const port = browser.runtime.connectNative("revera_bridge");
    nativePort = port;
    port.onMessage.addListener((msg) => {
      if (!msg || (msg.type !== "eval" && msg.type !== "eval_val") || typeof msg.script !== "string") return;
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
