// Content script injected at document_start into https://*.spotify.com/*.
// Connects DIRECTLY to GeckoPlayerHost via GeckoView's session-scoped native messaging
// port ("revera_bridge_content") — no background/tabs.sendMessage indirection.
(function () {
  const PAGE_EVENT = "__revera_gecko_to_host__";
  const HOST_EVENT = "__revera_host_to_gecko__";
  const RES_EVENT = "__revera_gecko_eval_res__";

  let port = null;
  let retired = false;
  let retryTimer = null;
  const outQueue = [];
  // Diagnostics never enter the script/response queue. Keep only bounded, typed facts.
  const diagKinds = new Set('exception rejection console parse eval mediaError scriptLoad installed restored play playing pause waiting stalled seeking seeked ended emptied waitingforkey encrypted abort loadedmetadata online offline hidden visible command'.split(' '));
  const diagQueue = [];
  let diagSince = performance.now(), diagCount = 0, diagLost = 0;
  function forwardDiag(event) {
    if (retired || location.origin !== 'https://open.spotify.com') return;
    try {
      if (typeof event.detail !== 'string' || event.detail.length > 640) return;
      const now = performance.now();
      if (now-diagSince >= 10000) { diagSince=now; diagCount=0; }
      if (diagCount >= 64) { diagLost++; return; }
      const data = JSON.parse(event.detail);
      if (!data || !diagKinds.has(data.kind)) return;
      diagCount++;
      const safe = {type:'gecko_diag',kind:data.kind};
      for(const key of ['cls','cause','resource']) if(typeof data[key]==='string' && /^[a-zA-Z]{1,24}$/.test(data[key])) safe[key]=data[key];
      for(const key of ['line','column','ms','dropped','media','pos','ready','net','code','paused','seeking'])
        if(Number.isSafeInteger(data[key]) && data[key]>=0 && data[key]<=2147483647) safe[key]=data[key];
      safe.dropped = Math.min(2147483647,(safe.dropped || 0) + diagLost);
      if (port) port.postMessage(safe);
      else if (diagQueue.length < 16) diagQueue.push(safe);
      else { diagLost++; return; }
      diagLost=0;
    } catch (_) { diagLost++; }
  }
  window.addEventListener('__revera_diag_v1__',forwardDiag);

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
      if (location.origin === "https://open.spotify.com") {
        try {
          let budget = 60, since = performance.now(), dropped = 0, active = true;
          const mediaIds = new WeakMap();
          let serial = 0;
          function note(kind, error, line, column, media, hint) {
            try {
              if (!active) return;
              const now = performance.now();
              if (now - since >= 10000) { since = now; budget = 60; }
              if (budget <= 0 || (media && budget <= 12)) { dropped++; return; }
              budget--;
              const name = String(error && error.name || '').slice(0, 48);
              const cls = /^(TypeError|SyntaxError|RangeError|ReferenceError|Error|AbortError|NotAllowedError|NotSupportedError|NetworkError|SecurityError|InvalidStateError|QuotaExceededError|TimeoutError|DataError|DOMException)$/.test(name) ? name : 'other';
              const text = (typeof error === 'string' ? error : typeof hint === 'string' ? hint :
                error && typeof error.message === 'string' ? error.message : '').slice(0, 512);
              const cause = /timeout|timed out/i.test(text) ? 'timeout' : /fetch|network|offline/i.test(text) ? 'network' :
                /undefined|null/i.test(text) ? 'missing' : /json|parse|syntax/i.test(text) ? 'parse' :
                /denied|permission|not allowed/i.test(text) ? 'denied' : /abort/i.test(text) ? 'abort' :
                /decode|codec/i.test(text) ? 'decode' : /drm|license|licence|widevine/i.test(text) ? 'licence' : 'other';
              const data = {kind,cls,cause,line:line || error?.lineNumber,column:column || error?.columnNumber,
                ms:Math.round(now), dropped};
              if (kind==='scriptLoad') data.resource=hint;
              if (media) {
                if (!mediaIds.has(media)) mediaIds.set(media,++serial);
                Object.assign(data,{media:mediaIds.get(media),pos:Math.round(media.currentTime*1000),
                  ready:media.readyState,net:media.networkState,code:media.error?.code || 0,
                  paused:media.paused ? 1 : 0, seeking:media.seeking ? 1 : 0});
              }
              window.dispatchEvent(new CustomEvent('__revera_diag_v1__',{detail:JSON.stringify(data)}));
              dropped = 0;
            } catch (_) {}
          }
          window.addEventListener('pagehide',()=>{active=false;});
          window.addEventListener('pageshow',e=>{if(e.persisted){active=true;}});
          window.addEventListener('error',e=>{
            if(e.target === window) note('exception',e.error,e.lineno,e.colno,null,e.message);
            else if(e.target instanceof HTMLMediaElement) note('mediaError',null,0,0,e.target);
            else if(e.target?.tagName === 'SCRIPT') {
              let resource='unknown';
              try {
                const u=new URL(e.target.src,location.href);
                resource=!e.target.src?'inline':u.protocol==='blob:'?'blob':u.origin===location.origin?'sameOrigin':
                  (u.hostname.endsWith('.scdn.co') || u.hostname.endsWith('.spotifycdn.com'))?'spotifyCdn':'external';
              } catch (_) {}
              note('scriptLoad',null,null,null,null,resource);
            }
          },true);
          window.addEventListener('unhandledrejection',e=>note('rejection',e.reason));
          for (const type of ['play','playing','pause','waiting','stalled','seeking','seeked','ended','emptied','waitingforkey','encrypted','abort','loadedmetadata']) {
            window.addEventListener(type,e=>{if(e.target instanceof HTMLMediaElement) note(type,null,0,0,e.target);},true);
          }
          window.addEventListener('online',()=>note('online'));
          window.addEventListener('offline',()=>note('offline'));
          document.addEventListener('visibilitychange',()=>note(document.hidden?'hidden':'visible'));
          window.MyspotiHost.__diagnose = note;
          const original = console.error;
          if (typeof original === 'function') {
            console.error = function(...args) {
              try {
                if (args[0] !== '[ReveraGecko] parse' && args[0] !== '[ReveraGecko] eval')
                  note('console',args.find(x=>x instanceof Error) || args[0],0,0,null,args[0]);
              } catch (_) {}
              return Reflect.apply(original,this,args);
            };
          }
          note('installed');
        } catch (_) {}
      }
      window.addEventListener("${HOST_EVENT}", function(ev) {
        let d = {};
        try {
          d = typeof ev.detail === "string" ? JSON.parse(ev.detail) : (ev.detail || {});
        } catch (e) {
          try { window.MyspotiHost.__diagnose?.("parse", e); } catch (_) {}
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
          try { window.MyspotiHost.__diagnose?.("eval", e); } catch (_) {}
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
  // Diagnostic queues are initialized before the page shim runs.

  function retryConnect() {
    if (retired || retryTimer !== null) return;
    retryTimer = setTimeout(() => { retryTimer = null; connect(); }, 250);
  }
  window.addEventListener("pagehide", () => {
    retired = true;
    diagQueue.length = 0; diagLost = 0;
    if (retryTimer !== null) clearTimeout(retryTimer);
    retryTimer = null;
    outQueue.length = 0;
    const old = port; port = null;
    if (old) try { old.disconnect(); } catch (_) {}
  });
  window.addEventListener("pageshow", (event) => {
    if (event.persisted && retired) {
      retired = false; connect();
      forwardDiag({detail: JSON.stringify({kind:'restored'})});
    }
  });

  function post(obj) {
    if (retired) return;
    if (port) {
      try {
        port.postMessage(obj);
        return;
      } catch (_) {}
    }
    if (outQueue.length < 128) outQueue.push(obj);
  }

  function connect() {
    if (retired || port) return;
    try {
      const p = browser.runtime.connectNative("revera_bridge_content");
      port = p;
      p.onMessage.addListener((msg) => {
        if (retired || port !== p || !msg || typeof msg.script !== "string") return;
        if (msg.type === "eval") {
          window.dispatchEvent(new CustomEvent(HOST_EVENT, { detail: JSON.stringify({ script: msg.script }) }));
        } else if (msg.type === "eval_val") {
          window.dispatchEvent(new CustomEvent(HOST_EVENT, { detail: JSON.stringify({ script: msg.script, reqId: msg.reqId }) }));
        }
      });
      p.onDisconnect.addListener(() => {
        if (port !== p) return;
        port = null;
        outQueue.length = 0;
        retryConnect();
      });
      const shimOk = Boolean(window.wrappedJSObject && window.wrappedJSObject.MyspotiHost && window.wrappedJSObject.MyspotiHost.__gecko);
      p.postMessage({ type: "debug", msg: "content_ready shim=" + shimOk });
      for (const item of diagQueue.splice(0)) { try { p.postMessage(item); } catch (_) { diagLost++; } }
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
      retryConnect();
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

  // Only messages from our own extension's background observer are accepted. Never expose this to page JS.
  browser.runtime.onMessage.addListener((message, sender) => {
    if (retired || !port || !message || message.type !== "revera_audio_licence_status" ||
        !sender || sender.id !== browser.runtime.id || location.origin !== "https://open.spotify.com" ||
        message.page !== location.href || !Number.isFinite(message.at) || message.at < performance.timeOrigin ||
        !Number.isInteger(message.status) || message.status < 100 || message.status > 599) return;
    try { port.postMessage({ type: "audio_licence_status", status: message.status }); } catch (_) {}
  });
  connect();
})();
