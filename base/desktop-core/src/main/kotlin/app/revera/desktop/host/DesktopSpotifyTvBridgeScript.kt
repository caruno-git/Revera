/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

/**
 * Document-start JavaScript bridge for Spotify TV (`https://api-partner.spotify.com/tvapp?platform=vidaa`).
 *
 * Uses Spotify TV's built-in `window.__debug.init(store, platform)` hook to bind directly to
 * `platform.sessionsHandler` and `platform.player` (`HarmonyPlayer`), routing Free playback
 * through [DesktopSpotifyTvDirectScript]'s local Widevine MSE queue engine so server-side
 * `track-playback/v1/devices` ads are completely bypassed.
 */
internal object DesktopSpotifyTvBridgeScript {
    const val SPOTIFY_TV_URL = "https://api-partner.spotify.com/tvapp?platform=vidaa"
    const val SPOTIFY_TV_CLIENT_ID = "9482191078c54913873b2fffb3a44ed5"
    const val SPOTIFY_TV_SCOPE = "umbrella-tv streaming"

    private const val BRIDGE_BODY_SCRIPT: String = """
(() => {
  if (window.__reveraTvBridgeInstalled) return;
  window.__reveraTvBridgeInstalled = true;

  const post = payload => {
    try { if (typeof window.__mspHostPost === 'function') window.__mspHostPost(JSON.stringify(payload)); } catch (e) { void e; }
  };

  let tvStore = null, tvPlatform = null, activePlayer = null, stateSub = null, tokenReqSeq = 0, bridgePlaySeq = 0;
  let directEngine = null;
  const pendingTokenReqs = new Map();
  const mediaControls = window.__reveraTvCreateMediaControls({
    getDirectElement: () => (directEngine && typeof directEngine.getMediaElement === 'function' ? directEngine.getMediaElement() : null),
  });
  const { pauseAllMedia, applyToElement, applyElementVolume, clearAllKeyHolds, nudgePausedMedia } = mediaControls;
  const getDesiredVolume = () => mediaControls.getVolume();

  directEngine = typeof window.__reveraTvCreateDirectEngine === 'function'
    ? window.__reveraTvCreateDirectEngine({ post, getPlayer: () => activePlayer, getVolume: getDesiredVolume, applyElementVolume })
    : null;

  const isLicenseUrl = url => typeof url === 'string' &&
    (url.includes('widevine-license') || url.includes('/v1/audio/license'));
  const notifyDrmHttpError = (status, customReason) => {
    const reason = customReason || ('license_http_' + status);
    if (directEngine && typeof directEngine.onDrmHttpError === 'function') {
      directEngine.onDrmHttpError(status, reason);
      return;
    }
    post({ type: 'tv_drm_error', status, reason, uri: null, positionMs: 0 });
  };
  if (!window.__reveraDrmNetHooked) {
    window.__reveraDrmNetHooked = true;
    try {
      const origOpen = XMLHttpRequest.prototype.open;
      const origSend = XMLHttpRequest.prototype.send;
      XMLHttpRequest.prototype.open = function(method, url) {
        this.__reveraReqUrl = typeof url === 'string' ? url : String(url || '');
        return origOpen.apply(this, arguments);
      };
      XMLHttpRequest.prototype.send = function() {
        if (isLicenseUrl(this.__reveraReqUrl) && !this.__reveraDrmListener) {
          this.__reveraDrmListener = true;
          this.addEventListener('loadend', () => {
            if (this.status === 429 || this.status === 403) notifyDrmHttpError(this.status);
            else if (this.status === 0) notifyDrmHttpError(429, 'license_net_error');
          });
        }
        return origSend.apply(this, arguments);
      };
    } catch (e) { void e; }
    try {
      if (typeof window.fetch === 'function') {
        const origFetch = window.fetch.bind(window);
        window.fetch = function(input, init) {
          const url = typeof input === 'string' ? input : (input && input.url ? String(input.url) : '');
          const p = origFetch(input, init);
          if (isLicenseUrl(url)) {
            p.then(
              res => { if (res && (res.status === 429 || res.status === 403)) notifyDrmHttpError(res.status); },
              () => { notifyDrmHttpError(429, 'license_net_error'); }
            );
          }
          return p;
        };
      }
    } catch (e) { void e; }
  }

  try {
    const origMediaPlay = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function() {
      if (window.__reveraHostPaused) {
        try { this.pause(); } catch (e) { void e; }
        return Promise.resolve();
      }
      applyToElement(this);
      return origMediaPlay.apply(this, arguments);
    };
  } catch (e) { void e; }

  const mapTrack = raw => {
    if (!raw || typeof raw !== 'object' || !raw.uri) return null;
    const meta = (raw.metadata && typeof raw.metadata === 'object') ? raw.metadata : {};
    const uri = String(raw.uri);
    const contentType = String(raw.content_type || '').toLowerCase();
    const type = String(raw.type || '').toLowerCase();
    const isAd = contentType === 'ad' || type === 'ad' || uri.startsWith('spotify:ad:') ||
      meta.is_advertisement === true || String(meta.is_advertisement).toLowerCase() === 'true';
    const isEpisode = type === 'episode' || uri.startsWith('spotify:episode:');
    const artists = Array.isArray(raw.artists)
      ? raw.artists.map(a => ({ uri: String((a && a.uri) || ''), name: String((a && a.name) || '') })).filter(a => a.name)
      : [];
    const rawAlbum = raw.album && typeof raw.album === 'object' ? raw.album : null;
    const images = rawAlbum && Array.isArray(rawAlbum.images)
      ? rawAlbum.images.map(img => ({
          url: String((img && img.url) || ''),
          width: typeof (img && img.width) === 'number' ? img.width : null,
          height: typeof (img && img.height) === 'number' ? img.height : null,
        })).filter(img => img.url)
      : [];
    const cover = images.length > 0 ? images[0].url : (typeof meta.image_url === 'string' ? meta.image_url : null);
    const isQueued = meta.is_queued === 'true' || meta.is_queued === true;
    const provider = isQueued
      ? 'queue'
      : (typeof meta.provider === 'string' ? meta.provider : (typeof raw.provider === 'string' ? raw.provider : null));
    return {
      kind: isAd ? 'AD' : (isEpisode ? 'EPISODE' : 'TRACK'),
      uri,
      uid: raw.uid ? String(raw.uid) : null,
      name: String(raw.name || meta.title || ''),
      artists,
      album: rawAlbum ? { uri: String(rawAlbum.uri || ''), name: String(rawAlbum.name || ''), images } : null,
      imageUrl: cover,
      durationMs: Number(raw.duration_ms || raw.duration || 0) || 0,
      explicit: Boolean(raw.is_explicit || meta.is_explicit === 'true' || meta.is_explicit === true),
      isQueued,
      provider,
      mediaType: typeof raw.media_type === 'string' ? raw.media_type : 'audio',
    };
  };

  const normalizeState = st => {
    if (!st || typeof st !== 'object') return null;
    const tw = (st.track_window && typeof st.track_window === 'object') ? st.track_window : {};
    const dis = (st.disallows && typeof st.disallows === 'object') ? st.disallows : {};
    const speedObj = st.playback_features && st.playback_features.playback_speed;
    const speed = typeof (speedObj && speedObj.current) === 'number'
      ? speedObj.current
      : (typeof st.playback_speed === 'number' ? st.playback_speed : 1.0);
    const repeatMode = Number(st.repeat_mode || 0);
    const repeat = repeatMode === 2 ? 'TRACK' : (repeatMode === 1 ? 'CONTEXT' : 'OFF');
    const nextList = Array.isArray(tw.next_tracks) ? tw.next_tracks.map(mapTrack).filter(Boolean) : [];
    const prevList = Array.isArray(tw.previous_tracks) ? tw.previous_tracks.map(mapTrack).filter(Boolean) : [];
    return {
      item: mapTrack(tw.current_track),
      contextUri: (st.context && st.context.uri) ? String(st.context.uri) : null,
      contextName: (st.context && st.context.metadata && st.context.metadata.context_description)
        ? String(st.context.metadata.context_description)
        : null,
      previous: prevList.length > 0 ? prevList[prevList.length - 1] : null,
      next: nextList.length > 0 ? nextList[0] : null,
      nextTracks: nextList,
      isPaused: Boolean(st.paused),
      isBuffering: Boolean(st.loading),
      positionMs: Math.max(0, Math.round(Number(st.position || 0))),
      timestampMs: Math.round(Number(st.timestamp || Date.now())),
      speed: Number.isFinite(speed) ? speed : 1.0,
      shuffle: Boolean(st.shuffle),
      repeat,
      restrictions: {
        canPause: !dis.pausing,
        canResume: !dis.resuming,
        canSeek: !dis.seeking,
        canSkipNext: !dis.skipping_next,
        canSkipPrevious: !dis.skipping_prev,
        canAddToQueue: !dis.add_to_queue,
        canSetQueue: !dis.set_queue,
      },
    };
  };

  const emitState = st => {
    if (directEngine && directEngine.isActive()) return;
    const norm = normalizeState(st);
    try {
      const isAd = Boolean(norm && norm.item && norm.item.kind === 'AD');
      const hasNext = Boolean(norm && (norm.next || (Array.isArray(norm.nextTracks) && norm.nextTracks.length > 0)));
      const adUri = (norm && norm.item && norm.item.uri) || '';
      if (typeof window.__reveraOnTvAdState === 'function') {
        window.__reveraOnTvAdState(isAd, hasNext, adUri);
      }
    } catch (e) { void e; }
    post({ type: 'tv_state', state: norm });
  };

  const attachPlayer = player => {
    if (stateSub && typeof stateSub.release === 'function') {
      try { stateSub.release(); } catch (e) { void e; }
    }
    stateSub = null;
    activePlayer = player || null;
    if (!activePlayer) {
      if (directEngine) directEngine.deactivate();
      post({ type: 'tv_player_lost' });
      return;
    }
    if (typeof window.__reveraTvInstallHarmonyCacheGuard === 'function') {
      window.__reveraTvInstallHarmonyCacheGuard(activePlayer);
    }
    try {
      if (activePlayer.state && typeof activePlayer.state.subscribe === 'function') {
        stateSub = activePlayer.state.subscribe(st => emitState(st));
        emitState(activePlayer.state.getState ? activePlayer.state.getState() : null);
      }
    } catch (e) { void e; }
    applyElementVolume(getDesiredVolume());
    post({ type: 'tv_player_ready' });
  };

  const requestHostToken = forceRefresh => new Promise((resolve, reject) => {
    const reqId = ++tokenReqSeq;
    const timer = setTimeout(() => {
      pendingTokenReqs.delete(reqId);
      reject(new Error('Timed out waiting for host Spotify token'));
    }, 15000);
    pendingTokenReqs.set(reqId, {
      resolve: payload => {
        clearTimeout(timer);
        const token = String((payload && payload.token) || '');
        const expiresAtMs = Number((payload && payload.expiresAtMs) || (Date.now() + 3300000));
        if (!token) {
          reject(new Error('Host returned empty Spotify token'));
          return;
        }
        resolve({
          token,
          expiresAt: expiresAtMs,
          getExpiresIn: () => Math.max(60, Math.floor((expiresAtMs - Date.now()) / 1000)),
          isValid: margin => (expiresAtMs - Date.now()) / 1000 > (margin || 60),
        });
      },
      reject: err => {
        clearTimeout(timer);
        reject(new Error(String(err || 'Token refresh failed')));
      },
    });
    post({ type: 'tv_token_request', reqId, forceRefresh: Boolean(forceRefresh) });
  });

  window.__reveraTvResolveToken = (reqId, token, expiresAtMs, error) => {
    const entry = pendingTokenReqs.get(reqId);
    if (!entry) return;
    pendingTokenReqs.delete(reqId);
    if (error) entry.reject(error);
    else entry.resolve({ token, expiresAtMs });
  };

  const ensureHarmony = async () => {
    if (activePlayer && activePlayer.harmony) {
      if (typeof window.__reveraTvInstallHarmonyCacheGuard === 'function') {
        window.__reveraTvInstallHarmonyCacheGuard(activePlayer);
      }
      return activePlayer.harmony;
    }
    if (tvPlatform && tvPlatform.player && typeof tvPlatform.player.getState === 'function') {
      const current = tvPlatform.player.getState();
      if (current && current.harmony) {
        attachPlayer(current);
        return current.harmony;
      }
    }
    throw new Error('Spotify TV Harmony player is not ready yet');
  };

  window.__reveraTv = {
    isBooted: () => Boolean(tvPlatform && tvPlatform.sessionsHandler),
    isPlayerReady: () => Boolean(activePlayer && activePlayer.harmony),
    resetContentCache: async () => {
      if (typeof window.__reveraTvResetHarmonyCache === 'function') {
        return window.__reveraTvResetHarmonyCache(activePlayer);
      }
      return false;
    },
    abortOnDrmError: () => {
      bridgePlaySeq++;
      window.__reveraHostPaused = true;
      if (directEngine && typeof directEngine.abortOnDrmError === 'function') {
        directEngine.abortOnDrmError();
      }
      pauseAllMedia();
      if (activePlayer && activePlayer.harmony && typeof activePlayer.harmony.pause === 'function') {
        try { Promise.resolve(activePlayer.harmony.pause()).catch(() => {}); } catch (e) { void e; }
      }
      return true;
    },
    setLocalMute: async on => {
      window.__reveraMirrorMuted = Boolean(on);
      applyElementVolume(getDesiredVolume());
      return window.__reveraMirrorMuted;
    },
    setMirroring: async on => {
      window.__reveraMirrorActive = Boolean(on);
      return window.__reveraMirrorActive;
    },
    playMirror: async (uri, trackUri, positionMs) => {
      const seq = ++bridgePlaySeq;
      window.__reveraHostPaused = false;
      window.__reveraMirrorMuted = true;
      window.__reveraMirrorActive = true;
      applyElementVolume(getDesiredVolume());
      const h = await ensureHarmony();
      if (seq !== bridgePlaySeq || window.__reveraHostPaused) return false;
      const target = (typeof trackUri === 'string' && trackUri.startsWith('spotify:track:'))
        ? trackUri
        : (typeof uri === 'string' && uri.startsWith('spotify:track:') ? uri : null);
      if (!target) return false;
      const pos = Math.max(0, Math.round(Number(positionMs || 0)));
      if (directEngine && directEngine.isTpDisconnected && directEngine.isTpDisconnected()) {
        return directEngine.playMirror(uri || target, target, pos);
      }
      if (directEngine) directEngine.deactivate();
      window.__reveraHostPaused = false;
      const runMirrorPlay = async () => { await h.playTracks([target], '@local', {}); };
      try {
        await runMirrorPlay();
      } catch (err) {
        try {
          if (typeof h.transfer === 'function') await h.transfer('@local', { paused: false });
          await runMirrorPlay();
        } catch (fallbackErr) {
          if (directEngine && typeof directEngine.playMirror === 'function') {
            return directEngine.playMirror(uri || target, target, pos);
          }
          throw fallbackErr;
        }
      }
      if (seq !== bridgePlaySeq || window.__reveraHostPaused) {
        try { Promise.resolve(h.pause()).catch(() => {}); } catch (e) { void e; }
        pauseAllMedia();
        return false;
      }
      applyElementVolume(getDesiredVolume());
      if (pos > 1500) { try { await h.seek(pos); } catch (e) { void e; } }
      return true;
    },
    loginWithTokens: async (accessToken, expiresInSec, refreshToken) => {
      if (!tvPlatform || !tvPlatform.sessionsHandler) throw new Error('Spotify TV platform not booted');
      const sh = tvPlatform.sessionsHandler;
      const expiresAtMs = Date.now() + Math.max(60, Number(expiresInSec || 3600)) * 1000;
      const tokenObj = {
        token: String(accessToken || ''),
        expiresAt: expiresAtMs,
        getExpiresIn: () => Math.max(60, Math.floor((expiresAtMs - Date.now()) / 1000)),
        isValid: margin => (expiresAtMs - Date.now()) / 1000 > (margin || 60),
      };
      if (typeof sh.setupSessionWithTokenProvider === 'function') {
        let initialUsed = false;
        await sh.setupSessionWithTokenProvider(forceRefresh => {
          if (!forceRefresh && !initialUsed && tokenObj.token && tokenObj.getExpiresIn() > 120) {
            initialUsed = true;
            return Promise.resolve(tokenObj);
          }
          return requestHostToken(forceRefresh);
        });
        return 'token_provider';
      }
      if (refreshToken && typeof sh.loginAccessAndRefreshToken === 'function') {
        await sh.loginAccessAndRefreshToken(tokenObj, String(refreshToken));
        return 'refresh_token';
      }
      throw new Error('Spotify TV sessionsHandler missing token login method');
    },
    logout: async () => {
      if (directEngine) directEngine.deactivate();
      if (tvPlatform && tvPlatform.sessionsHandler && typeof tvPlatform.sessionsHandler.logout === 'function') {
        await tvPlatform.sessionsHandler.logout();
      }
    },
    getState: () => {
      if (directEngine && directEngine.isActive()) return directEngine.getState();
      if (!activePlayer || !activePlayer.state || typeof activePlayer.state.getState !== 'function') return null;
      return normalizeState(activePlayer.state.getState());
    },
    refreshState: async () => {
      if (directEngine && directEngine.isActive()) return directEngine.refreshState();
      const h = await ensureHarmony();
      const st = await h.getCurrentState();
      const norm = normalizeState(st);
      post({ type: 'tv_state', state: norm });
      return norm;
    },
    play: async (uri, trackUri, order) => {
      const seq = ++bridgePlaySeq;
      window.__reveraHostPaused = false;
      window.__reveraMirrorMuted = false;
      window.__reveraMirrorActive = false;
      pauseAllMedia();
      await ensureHarmony();
      if (seq !== bridgePlaySeq || window.__reveraHostPaused) return false;
      if (directEngine && directEngine.canHandlePlay(uri, trackUri, order)) {
        const handled = await directEngine.play(uri, trackUri, order);
        if (handled) {
          if (seq !== bridgePlaySeq || window.__reveraHostPaused) {
            directEngine.pause().catch(() => {});
            pauseAllMedia();
            return false;
          }
          window.__reveraMirrorMuted = false;
          window.__reveraMirrorActive = false;
          applyElementVolume(getDesiredVolume());
          return true;
        }
      }
      if (directEngine) directEngine.deactivate();
      window.__reveraHostPaused = false;
      clearAllKeyHolds();
      const h = await ensureHarmony();
      if (seq !== bridgePlaySeq || window.__reveraHostPaused) return false;
      const list = Array.isArray(order) ? order.filter(u => typeof u === 'string' && u.startsWith('spotify:')) : [];
      const opts = {};
      if (trackUri && typeof trackUri === 'string') opts.trackURI = trackUri;
      const isTrackUri = typeof uri === 'string' && (uri.startsWith('spotify:track:') || uri.startsWith('spotify:episode:'));
      const runPlay = async () => {
        if (list.length > 1 && isTrackUri) await h.playTracks(list, '@local', { trackURI: trackUri || uri });
        else if (isTrackUri) await h.playTracks([uri], '@local', {});
        else await h.playURI(uri, '@local', opts);
      };
      try {
        await runPlay();
      } catch (err) {
        const msg = String((err && err.message) || err || '');
        if (msg.includes('NO_DEVICE') || msg.includes('DEVICE') || msg.includes('404')) {
          try { if (typeof h.transfer === 'function') await h.transfer('@local', { paused: false }); } catch (e) { void e; }
          await runPlay();
        } else {
          throw err;
        }
      }
      if (seq !== bridgePlaySeq || window.__reveraHostPaused) {
        try { Promise.resolve(h.pause()).catch(() => {}); } catch (e) { void e; }
        pauseAllMedia();
        return false;
      }
      window.__reveraMirrorMuted = false;
      window.__reveraMirrorActive = false;
      if (typeof window.__reveraSetAdMuted === 'function' && !(typeof uri === 'string' && uri.startsWith('spotify:ad:'))) window.__reveraSetAdMuted(false);
      clearAllKeyHolds();
      applyElementVolume(getDesiredVolume());
      setTimeout(() => { if (seq === bridgePlaySeq && !window.__reveraHostPaused) nudgePausedMedia(); }, 250);
      return true;
    },
    pause: async () => {
      bridgePlaySeq++;
      window.__reveraHostPaused = true;
      pauseAllMedia();
      if (directEngine && directEngine.isActive()) return directEngine.pause();
      try { const h = await ensureHarmony(); await h.pause(); } catch (e) { void e; }
      pauseAllMedia();
      return true;
    },
    resume: async () => {
      window.__reveraHostPaused = false;
      clearAllKeyHolds();
      if (directEngine && directEngine.isActive()) return directEngine.resume();
      const h = await ensureHarmony();
      await h.resume();
      window.__reveraMirrorMuted = false;
      window.__reveraMirrorActive = false;
      applyElementVolume(getDesiredVolume());
      nudgePausedMedia();
      return true;
    },
    seek: async ms => {
      if (directEngine && directEngine.isActive()) return directEngine.seek(ms);
      const h = await ensureHarmony();
      await h.seek(Math.max(0, Math.round(Number(ms || 0))));
      try { const st = await h.getCurrentState(); if (st) emitState(st); } catch (e) { void e; }
      return true;
    },
    next: async () => {
      window.__reveraHostPaused = false;
      clearAllKeyHolds();
      if (directEngine && directEngine.isActive()) return directEngine.next();
      const h = await ensureHarmony(); await h.nextTrack();
      applyElementVolume(getDesiredVolume());
      setTimeout(() => { if (!window.__reveraHostPaused) nudgePausedMedia(); }, 250);
      return true;
    },
    previous: async () => {
      window.__reveraHostPaused = false;
      clearAllKeyHolds();
      if (directEngine && directEngine.isActive()) return directEngine.previous();
      const h = await ensureHarmony();
      if (typeof h.smartPreviousTrack === 'function') await h.smartPreviousTrack(); else await h.previousTrack();
      applyElementVolume(getDesiredVolume());
      setTimeout(() => { if (!window.__reveraHostPaused) nudgePausedMedia(); }, 250);
      return true;
    },
    setShuffle: async on => {
      if (directEngine && directEngine.isActive()) return directEngine.setShuffle(on);
      const h = await ensureHarmony(); await h.setShuffle(Boolean(on)); return true;
    },
    setRepeat: async mode => {
      if (directEngine && directEngine.isActive()) return directEngine.setRepeat(mode);
      const h = await ensureHarmony(); await h.setRepeatMode(mode === 'TRACK' ? 2 : (mode === 'CONTEXT' ? 1 : 0)); return true;
    },
    addToQueue: async uris => {
      if (directEngine && directEngine.isActive()) return directEngine.addToQueue(uris);
      const h = await ensureHarmony();
      const clean = Array.isArray(uris) ? uris.filter(Boolean) : [];
      if (clean.length === 0) return true;
      try { await h.addToQueue(clean); } catch (err) {
        if (clean.length <= 1) throw err;
        for (const u of clean) await h.addToQueue([u]);
      }
      return true;
    },
    getVolume: () => getDesiredVolume(),
    setVolume: async level => {
      const raw = Number(level);
      const clamped = Number.isFinite(raw) ? Math.max(0, Math.min(1, raw)) : getDesiredVolume();
      applyElementVolume(clamped);
      if (!window.__reveraMirrorMuted) {
        if (directEngine && directEngine.isActive()) {
          const mse = typeof directEngine.getMse === 'function' ? directEngine.getMse() : null;
          if (mse && typeof mse.setVolume === 'function') { try { Promise.resolve(mse.setVolume(clamped)).catch(() => {}); } catch (e) { void e; } }
        } else {
          ensureHarmony().then(h => { if (h && typeof h.setVolume === 'function') Promise.resolve(h.setVolume(clamped)).catch(() => {}); }).catch(() => {});
        }
      }
      return clamped;
    },
    setSpeed: async speed => {
      const clamped = Math.max(0.5, Math.min(2.0, Number(speed || 1.0)));
      if (directEngine && directEngine.isActive()) return directEngine.setSpeed(clamped);
      if (window.__reveraSetPlaybackRate) window.__reveraSetPlaybackRate(clamped, true);
      try { const h = await ensureHarmony(); if (typeof h.setPlaybackSpeed === 'function') await h.setPlaybackSpeed(clamped); } catch (e) { void e; }
      return clamped;
    },
  };

  window.__debug = {
    init: (store, platform) => {
      tvStore = store;
      tvPlatform = platform;
      try {
        const capsObs = platform && platform.getDeviceCapabilities && platform.getDeviceCapabilities();
        const caps = capsObs && capsObs.getState && capsObs.getState();
        if (caps && typeof caps === 'object') {
          caps.supportsVolumeControl = true;
        }
      } catch (e) { void e; }
      try {
        if (platform && platform.player && typeof platform.player.subscribe === 'function') {
          platform.player.subscribe(p => attachPlayer(p));
          const initial = platform.player.getState ? platform.player.getState() : null;
          if (initial) attachPlayer(initial);
        }
      } catch (e) { void e; }
      post({ type: 'tv_booted' });
    },
  };
})();
"""

    val DOCUMENT_START_SCRIPT: String =
        DesktopSpotifyTvHarmonyCacheScript.CACHE_GUARD_SCRIPT + "\n" +
            DesktopSpotifyTvMediaHelpersScript.MEDIA_HELPERS_SCRIPT + "\n" +
            DesktopSpotifyTvDirectScript.DIRECT_ENGINE_SCRIPT + "\n" +
            BRIDGE_BODY_SCRIPT
}
