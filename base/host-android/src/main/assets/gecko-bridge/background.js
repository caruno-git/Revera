// Background script: connects native GeckoView messaging port ("revera_bridge")
// and forwards evaluate / evaluateValue commands to the active open.spotify.com content script.
const nativePort = browser.runtime.connectNative("revera_bridge");
let activeTabId = null;

browser.runtime.onMessage.addListener((msg, sender) => {
  if (sender && sender.tab && typeof sender.tab.id === "number") {
    activeTabId = sender.tab.id;
  }
  if (!msg) return;
  if (msg.type === "host_msg" && typeof msg.payload === "string") {
    nativePort.postMessage({ type: "host_msg", payload: msg.payload });
  } else if (msg.type === "eval_res" && typeof msg.reqId === "number") {
    nativePort.postMessage({ type: "eval_res", reqId: msg.reqId, value: msg.value ?? "null" });
  }
});

nativePort.onMessage.addListener((msg) => {
  if (!msg || (msg.type !== "eval" && msg.type !== "eval_val") || typeof msg.script !== "string") return;
  const dispatch = (tabId) => {
    browser.tabs.sendMessage(tabId, msg).catch(() => {
      if (msg.type === "eval_val" && typeof msg.reqId === "number") {
        nativePort.postMessage({ type: "eval_res", reqId: msg.reqId, value: "null" });
      }
    });
  };
  if (activeTabId !== null) {
    dispatch(activeTabId);
  } else {
    browser.tabs.query({ url: "https://*.spotify.com/*" }).then((tabs) => {
      if (tabs && tabs.length > 0 && typeof tabs[0].id === "number") {
        activeTabId = tabs[0].id;
        dispatch(activeTabId);
      } else if (msg.type === "eval_val" && typeof msg.reqId === "number") {
        nativePort.postMessage({ type: "eval_res", reqId: msg.reqId, value: "null" });
      }
    }).catch(() => {});
  }
});
