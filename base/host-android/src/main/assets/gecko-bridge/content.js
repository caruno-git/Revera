// Content script injected at document_start into open.spotify.com.
// Exposes window.MyspotiHost.postMessage(str) in page MAIN world and executes
// scripts sent from GeckoPlayerHost.evaluate / evaluateValue.
// NOTE: Firefox/GeckoView Xray vision blocks page-world access to object properties
// on CustomEvent.detail created in a content script — pass JSON strings only.
(function () {
  const PAGE_EVENT = "__revera_gecko_to_host__";
  const HOST_EVENT = "__revera_host_to_gecko__";
  const RES_EVENT = "__revera_gecko_eval_res__";

  const shim = document.createElement("script");
  shim.textContent = `
    (function() {
      if (window.MyspotiHost && window.MyspotiHost.__gecko) return;
      window.MyspotiHost = {
        __gecko: true,
        postMessage: function(payload) {
          window.dispatchEvent(new CustomEvent("${PAGE_EVENT}", { detail: String(payload) }));
        }
      };
      window.addEventListener("${HOST_EVENT}", function(ev) {
        let d = {};
        try {
          d = typeof ev.detail === "string" ? JSON.parse(ev.detail) : (ev.detail || {});
        } catch (e) {
          console.error("[ReveraGecko] parse", e);
          return;
        }
        let out = "null";
        try {
          const r = (0, eval)(d.script);
          if (d.reqId !== undefined) {
            out = r === undefined ? "null" : JSON.stringify(r);
          }
        } catch (e) {
          console.error("[ReveraGecko] eval", e);
        }
        if (d.reqId !== undefined) {
          window.dispatchEvent(new CustomEvent("${RES_EVENT}", { detail: JSON.stringify({ reqId: d.reqId, value: out }) }));
        }
      });
    })();
  `;
  (document.documentElement || document.head || document).appendChild(shim);
  shim.remove();

  window.addEventListener(PAGE_EVENT, (ev) => {
    const payload = typeof ev.detail === "string" ? ev.detail : "";
    browser.runtime.sendMessage({ type: "host_msg", payload }).catch(() => {});
  });

  window.addEventListener(RES_EVENT, (ev) => {
    let d = {};
    try {
      d = typeof ev.detail === "string" ? JSON.parse(ev.detail) : (ev.detail || {});
    } catch (_) {
      return;
    }
    if (typeof d.reqId === "number") {
      browser.runtime.sendMessage({ type: "eval_res", reqId: d.reqId, value: String(d.value ?? "null") }).catch(() => {});
    }
  });

  browser.runtime.onMessage.addListener((msg) => {
    if (!msg || typeof msg.script !== "string") return;
    if (msg.type === "eval") {
      window.dispatchEvent(new CustomEvent(HOST_EVENT, { detail: JSON.stringify({ script: msg.script }) }));
    } else if (msg.type === "eval_val") {
      window.dispatchEvent(new CustomEvent(HOST_EVENT, { detail: JSON.stringify({ script: msg.script, reqId: msg.reqId }) }));
    }
  });

  browser.runtime.sendMessage({ type: "content_ready", url: location.href }).catch(() => {});
})();
