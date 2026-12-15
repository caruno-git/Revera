// Content script injected at document_start into https://*.spotify.com/*.
// Connects DIRECTLY to GeckoPlayerHost via GeckoView's session-scoped native messaging
// port ("revera_bridge_content") — no background/tabs.sendMessage indirection.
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

  let port = null;
  const outQueue = [];

  function post(obj) {
    if (port) {
      try {
        port.postMessage(obj);
        return;
      } catch (_) {}
    }
    if (outQueue.length < 128) outQueue.push(obj);
  }

  function connect() {
    try {
      const p = browser.runtime.connectNative("revera_bridge_content");
      port = p;
      p.onMessage.addListener((msg) => {
        if (!msg || typeof msg.script !== "string") return;
        if (msg.type === "eval") {
          window.dispatchEvent(new CustomEvent(HOST_EVENT, { detail: JSON.stringify({ script: msg.script }) }));
        } else if (msg.type === "eval_val") {
          window.dispatchEvent(new CustomEvent(HOST_EVENT, { detail: JSON.stringify({ script: msg.script, reqId: msg.reqId }) }));
        }
      });
      p.onDisconnect.addListener(() => {
        if (port === p) port = null;
        setTimeout(connect, 250);
      });
      const shimOk = Boolean(window.wrappedJSObject && window.wrappedJSObject.MyspotiHost && window.wrappedJSObject.MyspotiHost.__gecko);
      p.postMessage({ type: "debug", msg: "content_ready shim=" + shimOk + " url=" + location.href });
      while (outQueue.length > 0) {
        const item = outQueue.shift();
        try {
          p.postMessage(item);
        } catch (_) {
          outQueue.unshift(item);
          break;
        }
      }
    } catch (e) {
      port = null;
      setTimeout(connect, 250);
    }
  }

  window.addEventListener(PAGE_EVENT, (ev) => {
    const payload = typeof ev.detail === "string" ? ev.detail : "";
    if (payload) post({ type: "host_msg", payload });
  });

  window.addEventListener(RES_EVENT, (ev) => {
    let d = {};
    try {
      d = typeof ev.detail === "string" ? JSON.parse(ev.detail) : (ev.detail || {});
    } catch (_) {
      return;
    }
    if (typeof d.reqId === "number") {
      post({ type: "eval_res", reqId: d.reqId, value: String(d.value ?? "null") });
    }
  });

  connect();
})();
