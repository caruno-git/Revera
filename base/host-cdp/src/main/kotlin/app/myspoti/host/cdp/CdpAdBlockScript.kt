/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

/**
 * Document-start JavaScript ad-block scriptlet for Spotify Web Player and Spotify TV CDP tabs.
 *
 * Rewrites `/track-playback/` `state_machine` replies (fetch, XHR, and dealer WebSockets) to skip
 * ad transitions, short-circuits ad slot fetches, and enforces emergency silent fast-forward on
 * ad audio elements.
 */
internal object CdpAdBlockScript {
    const val SPOTIFY_DOCUMENT_START_SCRIPT: String = """
(() => {
  if (window.__reveraSpotifyAdBlockInstalled) return;
  window.__reveraSpotifyAdBlockInstalled = true;
  if (typeof window.__reveraAdBlockEnabled !== 'boolean') window.__reveraAdBlockEnabled = true;
  window.__reveraAdMuted = false;
  const stats = window.__reveraAdStats || (window.__reveraAdStats = { blockedRequests: 0, rewrittenStates: 0, mutedAds: 0 });
  const media = window.__mspMedia || (window.__mspMedia = new Set());
  const SILENT = 0.001;

  const isAdTrack = track => {
    if (!track || typeof track !== 'object') return false;
    const ct = String(track.content_type || '').toUpperCase();
    if (ct === 'AD') return true;
    const tType = String(track.type || '').toLowerCase();
    if (tType === 'ad' || tType === 'interruption') return true;
    if (typeof track.uri === 'string' && (track.uri.startsWith('spotify:ad:') || track.uri.startsWith('spotify:interruption:'))) return true;
    const meta = track.metadata;
    if (!meta || typeof meta !== 'object') return false;
    if (meta.is_advertisement === true || String(meta.is_advertisement).toLowerCase() === 'true') return true;
    if (typeof meta.uri === 'string' && (meta.uri.startsWith('spotify:ad:') || meta.uri.startsWith('spotify:interruption:'))) return true;
    if (typeof meta.ad_id === 'string' && meta.ad_id.trim().length > 0) return true;
    return false;
  };

  const rewriteStateMachineObject = root => {
    if (!root || typeof root !== 'object') return false;
    let changed = false;
    if (Array.isArray(root.ads) && root.ads.length > 0) {
      root.ads = [];
      changed = true;
    }
    if (Array.isArray(root.ad_slots) && root.ad_slots.length > 0) {
      root.ad_slots = [];
      changed = true;
    }
    const machine = root.state_machine;
    if (!machine || typeof machine !== 'object') return changed;
    const tracks = machine.tracks;
    const states = machine.states;
    if (!Array.isArray(tracks) || !Array.isArray(states)) return changed;

    const trackOf = idx => {
      const st = states[idx];
      if (!st || typeof st !== 'object') return null;
      const tIdx = Number(st.track);
      return Number.isInteger(tIdx) ? tracks[tIdx] : null;
    };
    const isAdState = idx => {
      if (!Number.isInteger(idx)) return false;
      const st = states[idx];
      if (!st || typeof st !== 'object') return false;
      return Boolean(st.ad_break_context) || isAdTrack(trackOf(idx));
    };
    for (let t = 0; t < tracks.length; t++) {
      const tr = tracks[t];
      if (!isAdTrack(tr)) continue;
      if (typeof tr.ms_played_until_update !== 'number' || tr.ms_played_until_update <= 0 || tr.ms_played_until_update > 250) {
        tr.ms_played_until_update = 250;
        changed = true;
      }
      if (typeof tr.ms_playing_update_interval !== 'number' || tr.ms_playing_update_interval <= 0 || tr.ms_playing_update_interval > 250) {
        tr.ms_playing_update_interval = 250;
        changed = true;
      }
    }
    const nextIdx = (idx, key) => {
      const st = states[idx];
      const tr = st && st.transitions && st.transitions[key];
      if (!tr || typeof tr !== 'object') return null;
      const n = Number(tr.state_index);
      return Number.isInteger(n) ? n : null;
    };
    const findPostAdTransition = fromIdx => {
      let cur = nextIdx(fromIdx, 'advance');
      let hops = 0;
      while (cur !== null && isAdState(cur) && hops < 8) {
        const after = nextIdx(cur, 'advance');
        if (after === null || after === cur) break;
        cur = after;
        hops++;
      }
      if (cur !== null && !isAdState(cur)) {
        const st = states[fromIdx];
        const base = (st && st.transitions && st.transitions.skip_next && !isAdState(Number(st.transitions.skip_next.state_index)))
          ? st.transitions.skip_next
          : (st && st.transitions && st.transitions.advance);
        if (base && typeof base === 'object') {
          return Object.assign({}, base, { state_index: cur });
        }
        return { state_index: cur };
      }
      const st = states[fromIdx];
      const skip = st && st.transitions && st.transitions.skip_next;
      if (skip && typeof skip === 'object' && !isAdState(Number(skip.state_index))) {
        return skip;
      }
      return null;
    };

    for (let i = 0; i < states.length; i++) {
      const st = states[i];
      if (!st || !st.transitions) continue;
      const advIdx = nextIdx(i, 'advance');
      if (advIdx !== null && isAdState(advIdx)) {
        const replacement = findPostAdTransition(i);
        if (replacement) {
          st.transitions.advance = replacement;
          changed = true;
        }
      }
      if (!isAdState(i)) {
        const showIdx = nextIdx(i, 'show_next');
        if (showIdx !== null && isAdState(showIdx)) {
          const replacement = findPostAdTransition(i);
          if (replacement) {
            st.transitions.show_next = replacement;
            changed = true;
          }
        }
      }
      const skipIdx = nextIdx(i, 'skip_next');
      if (skipIdx !== null && isAdState(skipIdx)) {
        const replacement = findPostAdTransition(i);
        if (replacement) {
          st.transitions.skip_next = replacement;
          changed = true;
        }
      }
    }
    // Only rewrite root.state_ref (replace_state commands). Never mutate root.updated_state_ref,
    // because Harmony _handleStateUpdateResponse validates state_id equality against the sent state_ref.
    const refObj = (root.state_ref && typeof root.state_ref === 'object') ? root.state_ref : null;
    if (refObj && Number.isInteger(Number(refObj.state_index)) && isAdState(Number(refObj.state_index))) {
      let cur = Number(refObj.state_index), hops = 0;
      while (cur !== null && isAdState(cur) && hops < 8) {
        const after = nextIdx(cur, 'advance');
        if (after === null || after === cur) break;
        cur = after;
        hops++;
      }
      if (cur !== null && !isAdState(cur)) {
        refObj.state_index = cur;
        changed = true;
      }
    }
    const updRef = (root.updated_state_ref && typeof root.updated_state_ref === 'object') ? root.updated_state_ref : null;
    if (updRef && Number.isInteger(Number(updRef.state_index))) {
      const updIdx = Number(updRef.state_index);
      if (isAdState(updIdx) && nextIdx(updIdx, 'advance') !== null) {
        window.__reveraAdHasNext = true;
        setTimeout(() => {
          try {
            document.querySelectorAll('audio,video').forEach(el => {
              if (!el.__reveraAdFastForward && !isAdAudioSrc(String(el.currentSrc || el.src || ''))) return;
              if (el.ended) el.dispatchEvent(new Event('ended'));
              else if (Number.isFinite(el.duration) && el.duration > 0.2) el.currentTime = Math.max(0, el.duration - 0.05);
            });
          } catch (e) { void e; }
        }, 35);
      }
    }
    if (changed) stats.rewrittenStates++;
    return changed;
  };

  const isBlockedAdApiPath = rawUrl => {
    try {
      const u = new URL(rawUrl, location.href);
      const p = u.pathname.toLowerCase();
      if (p.includes('/ad-logic/v1/ads') || p.includes('/ad-logic/v2/ads') ||
          p.includes('/ad-logic/v1/slots') || p.includes('/ad-logic/v2/slots') ||
          p.includes('/ad-logic/flashcards') || p.includes('/audio-ads/') ||
          p.includes('/sponsorships/') || p.includes('/leavebehinds/') ||
          p.includes('/sponsoredplaylist/') || /\/ads\/v\d+\//.test(p)) {
        return true;
      }
    } catch (e) { void e; }
    return false;
  };

  const isTrackPlaybackUrl = rawUrl => {
    try {
      const u = new URL(rawUrl, location.href);
      return u.pathname.includes('/track-playback/');
    } catch (e) { return false; }
  };

  if (typeof window.fetch === 'function' && typeof Response === 'function') {
    const origFetch = window.fetch;
    window.fetch = function (input, init) {
      const rawUrl = typeof input === 'string' ? input : (input && input.url ? input.url : '');
      if (window.__reveraAdBlockEnabled && isBlockedAdApiPath(rawUrl)) {
        stats.blockedRequests++;
        return Promise.resolve(new Response('{}', {
          status: 200,
          headers: { 'content-type': 'application/json' },
        }));
      }
      const pending = origFetch.apply(this, arguments);
      if (!window.__reveraAdBlockEnabled || !isTrackPlaybackUrl(rawUrl)) return pending;
      return pending.then(async resp => {
        try {
          if (!resp.ok) return resp;
          const text = await resp.clone().text();
          if (!text || text.indexOf('state_machine') < 0) return resp;
          const parsed = JSON.parse(text);
          if (!rewriteStateMachineObject(parsed)) return resp;
          const headers = new Headers(resp.headers);
          headers.delete('content-length');
          headers.delete('content-encoding');
          return new Response(JSON.stringify(parsed), {
            status: resp.status,
            statusText: resp.statusText,
            headers,
          });
        } catch (e) {
          return resp;
        }
      });
    };
  }

  if (typeof window.XMLHttpRequest === 'function') {
    const reqMeta = new WeakMap();
    const OrigXhr = window.XMLHttpRequest;
    window.XMLHttpRequest = class extends OrigXhr {
      open(method, url, ...rest) {
        const strUrl = String(url || '');
        reqMeta.set(this, { url: strUrl, trackPlayback: isTrackPlaybackUrl(strUrl) });
        return super.open(method, url, ...rest);
      }
      get responseText() {
        const raw = super.responseText;
        const meta = reqMeta.get(this);
        if (!window.__reveraAdBlockEnabled || !meta || !meta.trackPlayback) return raw;
        if (meta.cachedRaw === raw) return meta.cachedOut;
        let out = raw;
        try {
          if (typeof raw === 'string' && raw.indexOf('state_machine') >= 0) {
            const parsed = JSON.parse(raw);
            if (rewriteStateMachineObject(parsed)) out = JSON.stringify(parsed);
          }
        } catch (e) { void e; }
        meta.cachedRaw = raw;
        meta.cachedOut = out;
        return out;
      }
      get response() {
        const meta = reqMeta.get(this);
        if (window.__reveraAdBlockEnabled && meta && meta.trackPlayback) {
          if (this.responseType === '' || this.responseType === 'text') {
            return this.responseText;
          }
          if (this.responseType === 'json') {
            const rawObj = super.response;
            if (rawObj && typeof rawObj === 'object') {
              if (meta.cachedJsonIn === rawObj) return meta.cachedJsonOut;
              let outObj = rawObj;
              try {
                const cloned = JSON.parse(JSON.stringify(rawObj));
                if (rewriteStateMachineObject(cloned)) outObj = cloned;
              } catch (e) { void e; }
              meta.cachedJsonIn = rawObj;
              meta.cachedJsonOut = outObj;
              return outObj;
            }
          }
        }
        return super.response;
      }
    };
  }

  if (typeof window.WebSocket === 'function' && typeof MessageEvent === 'function') {
    const rewriteDealerMessage = evt => {
      if (!window.__reveraAdBlockEnabled || !evt || typeof evt.data !== 'string') return evt;
      if (evt.data.indexOf('state_machine') < 0) return evt;
      try {
        const parsed = JSON.parse(evt.data);
        let mutated = rewriteStateMachineObject(parsed);
        if (Array.isArray(parsed && parsed.payloads)) {
          for (let i = 0; i < parsed.payloads.length; i++) {
            const p = parsed.payloads[i];
            if (p && typeof p === 'object') {
              if (rewriteStateMachineObject(p)) mutated = true;
              if (p.state_machine && rewriteStateMachineObject(p)) mutated = true;
            } else if (typeof p === 'string' && p.indexOf('state_machine') >= 0) {
              try {
                const inner = JSON.parse(p);
                if (rewriteStateMachineObject(inner)) {
                  parsed.payloads[i] = JSON.stringify(inner);
                  mutated = true;
                }
              } catch (e) { void e; }
            }
          }
        }
        if (mutated) {
          return new MessageEvent('message', {
            data: JSON.stringify(parsed),
            origin: evt.origin,
            lastEventId: evt.lastEventId,
          });
        }
      } catch (e) { void e; }
      return evt;
    };
    const origAdd = WebSocket.prototype.addEventListener;
    WebSocket.prototype.addEventListener = function (type, listener, options) {
      if (type === 'message' && typeof listener === 'function') {
        const wrapped = function (evt) { return listener.call(this, rewriteDealerMessage(evt)); };
        return origAdd.call(this, type, wrapped, options);
      }
      return origAdd.call(this, type, listener, options);
    };
    const desc = Object.getOwnPropertyDescriptor(WebSocket.prototype, 'onmessage');
    if (desc && desc.set) {
      Object.defineProperty(WebSocket.prototype, 'onmessage', {
        configurable: true,
        get: desc.get,
        set(fn) {
          if (typeof fn === 'function') {
            desc.set.call(this, function (evt) { return fn.call(this, rewriteDealerMessage(evt)); });
          } else {
            desc.set.call(this, fn);
          }
        },
      });
    }
  }

  const AD_AUDIO_SRC_RE = /adstudio-assets\.scdn\.co|\/mp3-ad\/|\/audio-ads\//i;
  const isAdAudioSrc = src => typeof src === 'string' && AD_AUDIO_SRC_RE.test(src);
  const rateDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'playbackRate');
  const defRateDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'defaultPlaybackRate');
  const setNativeRate = (el, r) => {
    try {
      if (defRateDesc && defRateDesc.set) defRateDesc.set.call(el, r);
      if (rateDesc && rateDesc.set) rateDesc.set.call(el, r);
    } catch (e) { void e; }
  };
  [['playbackRate', rateDesc], ['defaultPlaybackRate', defRateDesc]].forEach(([prop, d]) => {
    if (d && d.get && d.set) {
      Object.defineProperty(HTMLMediaElement.prototype, prop, {
        configurable: true,
        get() { return this.__reveraAdFastForward ? 1.0 : d.get.call(this); },
        set(v) { if (!this.__reveraAdFastForward) d.set.call(this, v); },
      });
    }
  });
  window.__reveraAdHasNext = false;
  let lastAdEndKickUri = '';

  const syncAdElement = el => {
    if (!el) return;
    if (!el.__reveraAdMuteGuard) {
      el.__reveraAdMuteGuard = () => syncAdElement(el);
      el.addEventListener('ratechange', e => { if (el.__reveraAdFastForward) e.stopImmediatePropagation(); }, true);
      ['volumechange', 'playing', 'loadstart', 'loadedmetadata', 'timeupdate'].forEach(ev => el.addEventListener(ev, el.__reveraAdMuteGuard));
    }
    const src = String(el.currentSrc || el.src || '');
    const adActive = Boolean(window.__reveraAdBlockEnabled) &&
      (isAdAudioSrc(src) || (Boolean(window.__reveraAdMuted) && (!src.startsWith('blob:') || !el.paused)));
    try {
      if (adActive) {
        if (typeof el.__reveraPreAdVolume !== 'number') { el.__reveraPreAdVolume = el.volume; el.__reveraPreAdMuted = el.muted; }
        el.__reveraAdFastForward = true;
        if (!el.muted) el.muted = true;
        if (el.volume > SILENT) el.volume = SILENT;
        const targetRate = (el.currentTime >= 31 && !window.__reveraAdHasNext) ? 2.0 : 16.0;
        if (rateDesc && rateDesc.get && Math.abs(rateDesc.get.call(el) - targetRate) > 0.1) setNativeRate(el, targetRate);
      } else {
        if (el.__reveraAdFastForward) {
          el.__reveraAdFastForward = false;
          setNativeRate(el, Math.max(0.5, Math.min(2.0, Number(window.__reveraPlaybackRate) || 1.0)));
        }
        if (typeof el.__reveraPreAdVolume === 'number') {
          const hasDesired = typeof window.__reveraDesiredVolume === 'number' && Number.isFinite(window.__reveraDesiredVolume);
          const restoreVol = hasDesired ? Math.max(0, Math.min(1, window.__reveraDesiredVolume)) : el.__reveraPreAdVolume;
          const restoreMuted = hasDesired ? restoreVol <= 0.0005 : Boolean(el.__reveraPreAdMuted);
          el.muted = Boolean(window.__reveraMirrorMuted) || restoreMuted;
          el.volume = Boolean(window.__reveraMirrorMuted) ? 0 : restoreVol;
          delete el.__reveraPreAdVolume; delete el.__reveraPreAdMuted;
        }
      }
    } catch (e) { void e; }
  };

  const origAdPlay = HTMLMediaElement.prototype.play;
  HTMLMediaElement.prototype.play = function () {
    media.add(this);
    syncAdElement(this);
    return origAdPlay.apply(this, arguments);
  };

  const syncAllMedia = () => {
    media.forEach(syncAdElement);
    try { document.querySelectorAll('audio,video').forEach(el => { media.add(el); syncAdElement(el); }); } catch (e) { void e; }
  };

  window.__reveraSetAdBlockEnabled = on => { window.__reveraAdBlockEnabled = Boolean(on); syncAllMedia(); };
  window.__reveraSetAdMuted = on => {
    const next = Boolean(on);
    if (next && !window.__reveraAdMuted) stats.mutedAds++;
    window.__reveraAdMuted = next;
    if (!next) { window.__reveraAdHasNext = false; lastAdEndKickUri = ''; }
    syncAllMedia();
    if (!next && typeof window.__reveraReapplyVolume === 'function') {
      try { window.__reveraReapplyVolume(); } catch (e) { void e; }
    }
  };
  window.__reveraOnTvAdState = (isAd, hasNext, adUri) => {
    const adOn = Boolean(isAd) && Boolean(window.__reveraAdBlockEnabled);
    window.__reveraAdHasNext = Boolean(hasNext);
    window.__reveraSetAdMuted(adOn);
    if (adOn && hasNext && adUri && lastAdEndKickUri !== adUri) {
      try {
        document.querySelectorAll('audio,video').forEach(el => {
          if (el.ended) { lastAdEndKickUri = String(adUri); el.dispatchEvent(new Event('ended')); }
        });
      } catch (e) { void e; }
    }
  };
})();
"""
}
