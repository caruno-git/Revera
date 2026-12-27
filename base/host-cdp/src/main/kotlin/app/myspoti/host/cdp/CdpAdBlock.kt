/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

import app.myspoti.spotify.bridge.AdBlock
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * uBlock Origin uAssets / EasyList network rules and document-start scriptlets for desktop
 * Chromium CDP hosts (Spotify Web Player + YouTube Music).
 *
 * Layered defence:
 * 1. Native Chromium `Network.setBlockedURLs` + CDP `Fetch.enable` (apex + wildcard subdomains)
 *    blocking third-party ad networks, Spotify audio/display ad hosts, and ad telemetry.
 * 2. Document-start `fetch` / `XMLHttpRequest` interceptor on `open.spotify.com` that rewrites
 *    `/track-playback/` `state_machine` replies in-page to jump straight over ad transitions
 *    (multi-hop safe) and short-circuits `/ads/` + `/sponsorships/` slot fetches cleanly.
 * 3. Emergency local media mute guard (`window.__reveraSetAdMuted`) so even an already-queued
 *    server-side ad break never plays audibly through desktop speakers.
 *
 * Never blocks song audio CDNs, Widevine DRM licenses, `open.spotify.com` scripts, or auth.
 */
object CdpAdBlock {
    /**
     * Strict Chromium `Network.setBlockedURLs` & `Fetch.enable` rules derived from uBlock Origin
     * uAssets + EasyList/EasyPrivacy.
     *
     * IMPORTANT: Never include bare apex/wildcard patterns for shared Spotify CDN hosts
     * (`spotifycdn.com`, `scdn.co`, `spotify.com`) because `open.spotifycdn.com` serves the Web
     * Player JS/CSS bundle and `encore.scdn.co` / `i.scdn.co` serve fonts & cover art. Path-scoped
     * rules (`/mp3-ad/`, `/cdn/js/retargeting-pixels*`, `/ads/`, `/sponsorships/`) are safe.
     */
    /**
     * Ad audio asset URLs fulfilled with a valid 32s silent MP3 via CDP `Fetch.fulfillRequest`
     * instead of `BlockedByClient`. Played silently at 16x (with `playbackRate` spoofed to `1.0`
     * for Harmony's tracker) so Harmony fires `STARTED_PLAYING`, `PLAYED_THRESHOLD_REACHED`, and
     * `PROGRESS` within ~2s and advances natively instead of freezing for 60s.
     */
    val SPOTIFY_SILENT_AUDIO_AD_URLS: List<String> = listOf(
        "*://adstudio-assets.scdn.co/*",
        "*://*.adstudio-assets.scdn.co/*",
        "*://*.scdn.co/mp3-ad/*",
        "*://scdn.co/mp3-ad/*",
        "*://*.spotify.com/audio-ads/*",
    )

    val SPOTIFY_AD_BLOCKED_URLS: List<String> = listOf(
        "*://adstudio-assets.scdn.co/*",
        "*://*.adstudio-assets.scdn.co/*",
        "*://*.scdn.co/mp3-ad/*",
        "*://scdn.co/mp3-ad/*",
        "*://*.doubleclick.net/*",
        "*://doubleclick.net/*",
        "*://*.googlesyndication.com/*",
        "*://googlesyndication.com/*",
        "*://*.googleadservices.com/*",
        "*://googleadservices.com/*",
        "*://*.2mdn.net/*",
        "*://2mdn.net/*",
        "*://*.adxcel.com/*",
        "*://adxcel.com/*",
        "*://*.amillionads.com/*",
        "*://amillionads.com/*",
        "*://imasdk.googleapis.com/*",
        "*://*.moatads.com/*",
        "*://*.adsafeprotected.com/*",
        "*://adeventtracker.spotify.com/*",
        "*://*.spotify.com/ads/*",
        "*://*.spotify.com/sponsorships/*",
        "*://*.spotify.com/ad-logic/flashcards*",
        "*://*.spotify.com/ad-logic/v1/ads*",
        "*://*.spotify.com/ad-logic/v2/ads*",
        "*://*.spotify.com/ad-logic/v1/slots*",
        "*://*.spotify.com/ad-logic/v2/slots*",
        "*://*.spotify.com/audio-ads/*",
        "*://*.googletagmanager.com/*",
        "*://googletagmanager.com/*",
        "*://*.google-analytics.com/*",
        "*://google-analytics.com/*",
        "*://*.scorecardresearch.com/*",
        "*://scorecardresearch.com/*",
        "*://*.fastly-insights.com/*",
        "*://fastly-insights.com/*",
        "*://*.spotifycdn.com/cdn/js/retargeting-pixels*",
        "*://spotifycdn.com/cdn/js/retargeting-pixels*",
    )

    /**
     * Patterns safe for Chromium's `Network.setBlockedURLs`: excludes [SPOTIFY_SILENT_AUDIO_AD_URLS]
     * so `Fetch.requestPaused` can fulfill ad MP3s with silent audio rather than triggering a fatal
     * media element error that locks Spotify TV at 0:00.
     */
    val SPOTIFY_NETWORK_BLOCKED_URLS: List<String> =
        SPOTIFY_AD_BLOCKED_URLS.filterNot { it in SPOTIFY_SILENT_AUDIO_AD_URLS }

    val YTM_AD_BLOCKED_URLS: List<String> = listOf(
        "*://*.doubleclick.net/*",
        "*://doubleclick.net/*",
        "*://*.googlesyndication.com/*",
        "*://googlesyndication.com/*",
        "*://*.googleadservices.com/*",
        "*://googleadservices.com/*",
        "*://*.2mdn.net/*",
        "*://2mdn.net/*",
        "*://*.youtube.com/api/stats/ads*",
        "*://*.youtube.com/pagead/*",
        "*://*.youtube.com/ptracking*",
        "*://*.youtube.com/get_midroll_*",
        "*://*.youtube.com/youtubei/v1/log_event*",
    )

    private val spotifyBlockedRegexes: List<Regex> by lazy {
        SPOTIFY_AD_BLOCKED_URLS.map(CdpHost::wildcardPatternToRegex)
    }

    private val silentAudioAdRegexes: List<Regex> by lazy {
        SPOTIFY_SILENT_AUDIO_AD_URLS.map(CdpHost::wildcardPatternToRegex)
    }

    /**
     * 445 valid silent MPEG-2.5 Layer III frames (8 kHz, 8 kbps, mono, 72 bytes / 72 ms each =
     * 32.04s of digital silence in 32,040 bytes). Covers 15s-30s Spotify ads and completes in ~2s
     * at Chromium's 16x playbackRate so Harmony reports full `msPlayed` to Spotify's backend.
     */
    private const val SILENT_MP3_FRAME_BYTES: Int = 72
    private const val SILENT_MP3_FRAME_COUNT: Int = 445
    internal const val SILENT_MP3_BYTE_LENGTH: Int = SILENT_MP3_FRAME_BYTES * SILENT_MP3_FRAME_COUNT
    internal val SILENT_MP3_BASE64: String by lazy {
        val frame = ByteArray(SILENT_MP3_FRAME_BYTES)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xE3.toByte()
        frame[2] = 0x18.toByte()
        frame[3] = 0xC4.toByte()
        val combined = ByteArray(SILENT_MP3_BYTE_LENGTH)
        for (i in 0 until SILENT_MP3_FRAME_COUNT) {
            System.arraycopy(frame, 0, combined, i * SILENT_MP3_FRAME_BYTES, SILENT_MP3_FRAME_BYTES)
        }
        Base64.getEncoder().encodeToString(combined)
    }

    fun isSilentAudioAdUrl(url: String, blocking: Boolean = AdBlock.active.value): Boolean {
        if (!blocking || url.isBlank()) return false
        return silentAudioAdRegexes.any { it.matches(url) }
    }

    fun isBlockedSpotifyAdUrl(url: String, blocking: Boolean = AdBlock.active.value): Boolean {
        if (!blocking || url.isBlank()) return false
        if (AdBlock.isBlocked(url)) return true
        return spotifyBlockedRegexes.any { it.matches(url) }
    }

    internal fun buildFetchReply(
        cmdId: Int,
        requestId: String,
        url: String,
        method: String,
        blocking: Boolean = AdBlock.active.value,
        onAdBlocked: ((String) -> Unit)? = null,
    ): String {
        val quotedId = Json.encodeToString(String.serializer(), requestId)
        if (isSilentAudioAdUrl(url, blocking)) {
            onAdBlocked?.invoke(url)
            if (method.equals("OPTIONS", ignoreCase = true)) {
                return """{"id":$cmdId,"method":"Fetch.fulfillRequest","params":{"requestId":$quotedId,"responseCode":204,"responseHeaders":[{"name":"Access-Control-Allow-Origin","value":"*"},{"name":"Access-Control-Allow-Methods","value":"GET, HEAD, OPTIONS"},{"name":"Access-Control-Allow-Headers","value":"*"}]}}"""
            }
            val bodyJson = if (method.equals("HEAD", ignoreCase = true)) "" else ""","body":"$SILENT_MP3_BASE64""""
            return """{"id":$cmdId,"method":"Fetch.fulfillRequest","params":{"requestId":$quotedId,"responseCode":200,"responseHeaders":[{"name":"Content-Type","value":"audio/mpeg"},{"name":"Content-Length","value":"$SILENT_MP3_BYTE_LENGTH"},{"name":"Access-Control-Allow-Origin","value":"*"},{"name":"Accept-Ranges","value":"bytes"},{"name":"Cache-Control","value":"no-store"}]$bodyJson}}"""
        }
        if (isBlockedSpotifyAdUrl(url, blocking)) {
            onAdBlocked?.invoke(url)
            return """{"id":$cmdId,"method":"Fetch.failRequest","params":{"requestId":$quotedId,"errorReason":"BlockedByClient"}}"""
        }
        return """{"id":$cmdId,"method":"Fetch.continueRequest","params":{"requestId":$quotedId}}"""
    }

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
      if (typeof tr.ms_played_until_update !== 'number' || tr.ms_played_until_update > 12000) {
        tr.ms_played_until_update = 12000;
        changed = true;
      }
      if (typeof tr.ms_playing_update_interval !== 'number' || tr.ms_playing_update_interval > 1000) {
        tr.ms_playing_update_interval = 1000;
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
      if (isAdState(i)) continue;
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
      const showIdx = nextIdx(i, 'show_next');
      if (showIdx !== null && isAdState(showIdx)) {
        const replacement = findPostAdTransition(i);
        if (replacement) {
          st.transitions.show_next = replacement;
          changed = true;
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
    const refObj = (root.state_ref && typeof root.state_ref === 'object') ? root.state_ref : root.updated_state_ref;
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
          p.includes('/sponsorships/') || /\/ads\/v\d+\//.test(p)) {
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
        const targetRate = (el.currentTime >= 26 && !window.__reveraAdHasNext) ? 4.0 : 16.0;
        if (rateDesc && rateDesc.get && Math.abs(rateDesc.get.call(el) - targetRate) > 0.1) setNativeRate(el, targetRate);
      } else {
        if (el.__reveraAdFastForward) {
          el.__reveraAdFastForward = false;
          setNativeRate(el, Math.max(0.5, Math.min(2.0, Number(window.__reveraPlaybackRate) || 1.0)));
        }
        if (typeof el.__reveraPreAdVolume === 'number') {
          el.muted = Boolean(el.__reveraPreAdMuted); el.volume = el.__reveraPreAdVolume;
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
