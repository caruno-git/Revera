/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

/**
 * Direct ad-free Widevine MSE playback engine and Harmony cache-poisoning guard for Spotify TV.
 *
 * When ad blocking is active on Spotify Free, deregisters Harmony's server-side
 * `TrackPlaybackServiceClient` (`track-playback/v1/devices` state machine, where Spotify injects
 * `ads/inject_tracks` and locks skip/seek transitions) and drives Harmony's local `TrackPlayer`
 * (`mse.load` / `mse.preload`) directly using per-track media manifests from
 * `@webgate/track-playback/v1/media/<uri>`.
 */
internal object DesktopSpotifyTvDirectScript {
    const val DIRECT_ENGINE_SCRIPT: String = """
(() => {
  if (window.__reveraTvDirectHelpersInstalled) return;
  window.__reveraTvDirectHelpersInstalled = true;

  const resolveHarmonyMsePlayer = async player => {
    const s = player && player.harmony && player.harmony._streamer;
    if (!s) return null;
    const pending = s._playerPromise || (s._listPlayer && s._listPlayer._trackPlayerPromise);
    if (pending && typeof pending.then === 'function') {
      try { return await pending; } catch (e) { void e; return null; }
    }
    return (s._listPlayer && (s._listPlayer._player || s._listPlayer._mediaPlayer)) || null;
  };

  const hasPopulatedInitBuffer = content => Boolean(
    content && content._initSegment && content._initSegment.bufferSet &&
    content._initSegment.bufferSet.audio && content._initSegment.bufferSet.audio.buffer &&
    content._initSegment.bufferSet.audio.buffer.byteLength > 0
  );

  const guardContentInitPromise = content => {
    if (!content || typeof content !== 'object') return content;
    if (content._initBufferPromise && !hasPopulatedInitBuffer(content)) content._initBufferPromise = null;
    const proto = Object.getPrototypeOf(content);
    if (proto && typeof proto.getInitBufferSet === 'function' && !proto.__reveraInitPromisePatched) {
      proto.__reveraInitPromisePatched = true;
      const origGetInitBufferSet = proto.getInitBufferSet;
      proto.getInitBufferSet = function() {
        const self = this;
        const p = origGetInitBufferSet.apply(this, arguments);
        if (p && typeof p.then === 'function' && !p.__reveraClearOnReject) {
          p.__reveraClearOnReject = true;
          p.then(
            buf => {
              if (!(buf && buf.audio && buf.audio.buffer && buf.audio.buffer.byteLength > 0) && self._initBufferPromise === p) {
                self._initBufferPromise = null;
              }
            },
            () => { if (self._initBufferPromise === p) self._initBufferPromise = null; }
          );
        }
        return p;
      };
    }
    return content;
  };

  window.__reveraTvResolveMse = resolveHarmonyMsePlayer;

  window.__reveraTvInstallHarmonyCacheGuard = player => {
    resolveHarmonyMsePlayer(player).then(mse => {
      if (!mse || typeof mse !== 'object') return;
      if (mse._cache && typeof mse._cache.values === 'function') {
        try { for (const cached of mse._cache.values()) guardContentInitPromise(cached); } catch (e) { void e; }
      }
      if (mse._currentContent) guardContentInitPromise(mse._currentContent);
      if (typeof mse._getContentPromise === 'function' && !mse.__reveraContentGuardInstalled) {
        mse.__reveraContentGuardInstalled = true;
        const origGetContent = mse._getContentPromise;
        mse._getContentPromise = function() {
          return Promise.resolve(origGetContent.apply(this, arguments)).then(guardContentInitPromise);
        };
      }
      if (typeof mse._createContent === 'function' && !mse.__reveraCreateGuardInstalled) {
        mse.__reveraCreateGuardInstalled = true;
        const origCreateContent = mse._createContent;
        mse._createContent = function() {
          return Promise.resolve(origCreateContent.apply(this, arguments)).then(guardContentInitPromise);
        };
      }
    }).catch(() => {});
  };

  window.__reveraTvResetHarmonyCache = async player => {
    const mse = await resolveHarmonyMsePlayer(player);
    if (!mse || typeof mse !== 'object') return false;
    window.__reveraTvInstallHarmonyCacheGuard(player);
    try { if (mse._cache && typeof mse._cache.clear === 'function') mse._cache.clear(); } catch (e) { void e; }
    try {
      if (mse._currentContent && !hasPopulatedInitBuffer(mse._currentContent)) mse._currentContent._initBufferPromise = null;
    } catch (e) { void e; }
    try {
      if (mse._preloadingTracks && typeof mse._preloadingTracks === 'object') {
        for (const key of Object.keys(mse._preloadingTracks)) delete mse._preloadingTracks[key];
      }
    } catch (e) { void e; }
    return true;
  };

  window.__reveraTvCreateDirectEngine = ({ post, getPlayer, getVolume, applyElementVolume }) => {
    const metaCache = new Map();
    const warmedFiles = new Map();
    let active = false, tpDisconnected = false, contextUri = null;
    let baseOrder = [], contextOrder = [], contextIndex = -1, userQueue = [], history = [];
    let currentUri = null, currentIsQueued = false, shuffleOn = false, repeatMode = 'OFF';
    let pausedState = false, bufferingState = false, speedState = 1.0, playSeq = 0, boundMse = null;
    let preloadedUri = null, preloadingUri = null, drmErrorOnTrack = false, lastDrmSeq = -1, lastDrmAt = 0;
    let freezeSeq = -1, freezeBaseTime = -1, freezeSinceMs = 0, freezeTimer = null;

    const isPlayableUri = u => typeof u === 'string' && (u.startsWith('spotify:track:') || u.startsWith('spotify:episode:'));
    const currentPosMs = () => {
      const el = boundMse && boundMse._player;
      return (el && Number.isFinite(el.currentTime)) ? Math.max(0, Math.round(el.currentTime * 1000)) : 0;
    };

    const reportDrmError = (status, reason, overridePosMs) => {
      if (active) {
        if (lastDrmSeq === playSeq) return;
        lastDrmSeq = playSeq;
        drmErrorOnTrack = true;
        const posMs = typeof overridePosMs === 'number' && Number.isFinite(overridePosMs)
          ? Math.max(0, Math.round(overridePosMs)) : currentPosMs();
        post({ type: 'tv_drm_error', status, reason, uri: currentUri, positionMs: posMs });
        return;
      }
      const now = Date.now();
      if (now - lastDrmAt < 2500) return;
      lastDrmAt = now;
      const p = getPlayer();
      const st = p && p.state && p.state.getState ? p.state.getState() : null;
      const uri = (st && st.track_window && st.track_window.current_track && st.track_window.current_track.uri) || null;
      const posMs = typeof overridePosMs === 'number' && Number.isFinite(overridePosMs)
        ? Math.max(0, Math.round(overridePosMs)) : Math.max(0, Math.round(Number((st && st.position) || 0)));
      post({ type: 'tv_drm_error', status, reason, uri, positionMs: posMs });
    };

    const isBufferedAhead = (el, aheadSec) => {
      try {
        const b = el && el.buffered;
        const t = el && el.currentTime;
        if (!b || !Number.isFinite(t)) return false;
        for (let i = 0; i < b.length; i++) {
          if (b.start(i) <= t + 0.25 && b.end(i) >= t + aheadSec) return true;
        }
      } catch (e) { void e; }
      return false;
    };

    const bindPlayerElement = el => {
      if (!el || el.__reveraWaitingKeyBound) return;
      el.__reveraWaitingKeyBound = true;
      try {
        el.addEventListener('waitingforkey', () => {
          if (!active || pausedState || el.paused || el.ended) return;
          const seq = playSeq;
          const t0 = Number.isFinite(el.currentTime) ? el.currentTime : 0;
          setTimeout(() => {
            if (!active || seq !== playSeq || pausedState || el.paused || el.ended) return;
            const t1 = Number.isFinite(el.currentTime) ? el.currentTime : 0;
            if (Math.abs(t1 - t0) < 0.15) reportDrmError(429, 'waitingforkey_stall', Math.round(t1 * 1000));
          }, 1500);
        });
      } catch (e) { void e; }
    };

    const ensureMonitorTimer = () => {
      if (freezeTimer !== null) return;
      freezeTimer = setInterval(() => {
        if (!active) return;
        const el = boundMse && boundMse._player;
        if (el) bindPlayerElement(el);
        maybePreloadNext();
        if (pausedState || !el || el.paused || el.ended || !Number.isFinite(el.currentTime)) {
          freezeBaseTime = -1; freezeSinceMs = 0; return;
        }
        const t = el.currentTime;
        if (t < 6.0 || !isBufferedAhead(el, 1.0)) { freezeBaseTime = -1; freezeSinceMs = 0; return; }
        if (freezeSeq !== playSeq || freezeBaseTime < 0 || Math.abs(t - freezeBaseTime) >= 0.15) {
          freezeSeq = playSeq; freezeBaseTime = t; freezeSinceMs = Date.now(); return;
        }
        if (Date.now() - freezeSinceMs >= 2500) {
          freezeBaseTime = -1; freezeSinceMs = 0;
          reportDrmError(429, 'waitingforkey_stall', Math.round(t * 1000));
        }
      }, 500);
    };

    const mapMetaToItem = (uri, meta, isQueued) => {
      const isEp = uri.startsWith('spotify:episode:');
      const uid = uri.split(':').pop() || null;
      if (!meta) {
        return {
          kind: isEp ? 'EPISODE' : 'TRACK', uri, uid, name: '', artists: [], album: null,
          imageUrl: null, durationMs: 0, explicit: false, isQueued: Boolean(isQueued),
          provider: isQueued ? 'queue' : 'context', mediaType: 'audio',
        };
      }
      const artists = Array.isArray(meta.authors)
        ? meta.authors.map(a => ({ uri: String(a.uri || ''), name: String(a.name || '') })).filter(a => a.name) : [];
      const images = Array.isArray(meta.images)
        ? meta.images.map(img => ({
            url: String(img.url || ''),
            width: typeof img.width === 'number' ? img.width : null,
            height: typeof img.height === 'number' ? img.height : null,
          })).filter(i => i.url) : [];
      return {
        kind: isEp ? 'EPISODE' : 'TRACK', uri, uid, name: String(meta.name || ''), artists,
        album: meta.group_name ? { uri: String(meta.group_uri || ''), name: String(meta.group_name || ''), images } : null,
        imageUrl: images.length > 0 ? images[0].url : null, durationMs: Number(meta.duration || 0) || 0,
        explicit: Boolean(meta.is_explicit), isQueued: Boolean(isQueued),
        provider: isQueued ? 'queue' : 'context', mediaType: 'audio',
      };
    };

    const ensureMseAndTp = async () => {
      const player = getPlayer();
      const s = player && player.harmony && player.harmony._streamer;
      const mse = await resolveHarmonyMsePlayer(player);
      if (!s || !mse) throw new Error('Spotify TV MSE player is not ready yet');
      const tp = s._playbackServiceClient;
      if (tp && !tpDisconnected) {
        tpDisconnected = true;
        try { tp.stop(); } catch (e) { void e; }
        try { Promise.resolve(tp.deregister()).catch(() => {}); } catch (e) { void e; }
      }
      if (boundMse !== mse) {
        boundMse = mse;
        if (!mse.__reveraDirectListeners) {
          mse.__reveraDirectListeners = true;
          mse.on('playing', () => { if (!active) return; pausedState = false; bufferingState = false; emitState(); });
          mse.on('paused', () => { if (!active) return; pausedState = true; emitState(); });
          mse.on('rebuffering_start', () => { if (!active) return; bufferingState = true; emitState(); });
          mse.on('rebuffering_end', () => {
            if (!active) return;
            bufferingState = false;
            pausedState = Boolean(mse._player && mse._player.paused);
            emitState();
          });
          mse.on('position_changed', () => { if (active) { emitState(); maybePreloadNext(); } });
          mse.on('duration_changed', () => { if (active) emitState(); });
          mse.on('can_preload', () => { if (active) maybePreloadNext(); });
          mse.on('ended', () => { if (active) advanceTrack(false).catch(() => {}); });
        }
      }
      if (mse._player) bindPlayerElement(mse._player);
      return { mse, tp };
    };

    const fetchMediaEntry = async (mse, uri) => {
      if (metaCache.has(uri)) return metaCache.get(uri);
      const q = 'manifestFileFormat=file_ids_mp4&manifestFileFormat=file_ids_mp4_dual&manifestFileFormat=file_urls_mp3&manifestFileFormat=file_urls_external';
      const resp = await mse._transport.request('@webgate/track-playback/v1/media/' + uri + '?' + q, {
        method: 'GET', responseType: 'json',
      });
      const item = resp && resp.status === 200 && resp.body && resp.body.media && resp.body.media[uri] && resp.body.media[uri].item;
      if (!item) throw new Error('Spotify track media unavailable for ' + uri);
      if (metaCache.size >= 256) {
        const oldest = metaCache.keys().next().value;
        if (oldest) metaCache.delete(oldest);
      }
      metaCache.set(uri, item);
      return item;
    };

    const buildLoadTrack = async (tp, uri, rawItem, startPosMs, seqTag) => {
      const cloned = JSON.parse(JSON.stringify(rawItem));
      if (cloned.manifest && window.__reveraAdBlockEnabled !== false) {
        if (Array.isArray(cloned.manifest.file_ids_mp4)) {
          const low = cloned.manifest.file_ids_mp4.filter(f => !f.bitrate || f.bitrate <= 160000);
          if (low.length > 0) cloned.manifest.file_ids_mp4 = low;
        }
        if (Array.isArray(cloned.manifest.file_ids_mp4_dual)) {
          const low = cloned.manifest.file_ids_mp4_dual.filter(f => !f.bitrate || f.bitrate <= 160000);
          if (low.length > 0) cloned.manifest.file_ids_mp4_dual = low;
        }
      }
      const resolver = tp && tp._manifestTrackResolver;
      if (!resolver || typeof resolver.resolveFromStateTrack !== 'function') {
        throw new Error('Spotify TV manifest resolver unavailable');
      }
      const resolved = await resolver.resolveFromStateTrack(cloned);
      if (!resolved || !resolved.playable) throw new Error('Unplayable Spotify item ' + uri);
      return Object.assign({}, resolved, {
        playableURI: resolved.uri, contentType: 'music',
        options: {
          position: startPosMs, paused: false, playedThreshold: 30000,
          useDefaultPlaybackSpeed: false, playbackSpeed: speedState, mediaPlaybackMode: 'audio',
        },
        logData: {
          noLog: true, noTSV: true, deviceId: 'local', playbackId: 'revera-direct-' + seqTag,
          reason: 'clickrow', displayTrack: uri, playContext: contextUri || uri,
          uriType: resolved.uriType || 'track',
          displayTitle: (cloned.metadata && cloned.metadata.name) || '',
          displayGroup: (cloned.metadata && cloned.metadata.group_name) || '',
          displayDuration: (cloned.metadata && cloned.metadata.duration) || 0,
          playbackService: 'local', format: { codec: resolved.format, bitrate: resolved.bitrate },
        },
      });
    };

    const buildState = () => {
      if (!active || !currentUri) return null;
      const el = boundMse && boundMse._player;
      const curEntry = metaCache.get(currentUri);
      const curItem = mapMetaToItem(currentUri, curEntry && curEntry.metadata, currentIsQueued);
      const posMs = currentPosMs();
      if (el && Number.isFinite(el.duration) && el.duration > 0 && !curItem.durationMs) {
        curItem.durationMs = Math.round(el.duration * 1000);
      }
      const nextList = [];
      for (const u of userQueue) {
        const e = metaCache.get(u);
        nextList.push(mapMetaToItem(u, e && e.metadata, true));
      }
      if (contextIndex >= 0 && contextIndex + 1 < contextOrder.length) {
        const end = Math.min(contextOrder.length, contextIndex + 25);
        for (let i = contextIndex + 1; i < end; i++) {
          const u = contextOrder[i];
          const e = metaCache.get(u);
          nextList.push(mapMetaToItem(u, e && e.metadata, false));
        }
      }
      const prevUri = history.length > 0 ? history[history.length - 1] : null;
      const prevEntry = prevUri ? metaCache.get(prevUri) : null;
      return {
        item: curItem, contextUri: contextUri || currentUri, contextName: null,
        previous: prevUri ? mapMetaToItem(prevUri, prevEntry && prevEntry.metadata, false) : null,
        next: nextList.length > 0 ? nextList[0] : null, nextTracks: nextList,
        isPaused: Boolean(pausedState), isBuffering: Boolean(bufferingState),
        positionMs: posMs, timestampMs: Date.now(), speed: speedState,
        shuffle: shuffleOn, repeat: repeatMode,
        restrictions: {
          canPause: true, canResume: true, canSeek: true,
          canSkipNext: true, canSkipPrevious: true, canAddToQueue: true, canSetQueue: true,
        },
      };
    };

    const emitState = () => post({ type: 'tv_state', state: buildState() });

    const peekNextUri = () => {
      if (userQueue.length > 0) return userQueue[0];
      if (contextIndex >= 0 && contextIndex + 1 < contextOrder.length) return contextOrder[contextIndex + 1];
      if (repeatMode === 'CONTEXT' && contextOrder.length > 0) return contextOrder[0];
      return null;
    };

    const pickWarmFileId = rawItem => {
      const m = rawItem && rawItem.manifest;
      if (!m) return null;
      const list = Array.isArray(m.file_ids_mp4) && m.file_ids_mp4.length > 0
        ? m.file_ids_mp4 : (Array.isArray(m.file_ids_mp4_dual) ? m.file_ids_mp4_dual : []);
      if (list.length === 0) return null;
      const eligible = list.filter(f => f && (!f.bitrate || f.bitrate <= 160000));
      const pool = eligible.length > 0 ? eligible : list;
      let best = pool[0];
      for (let i = 1; i < pool.length; i++) {
        if ((pool[i].bitrate || 0) > (best.bitrate || 0)) best = pool[i];
      }
      const fid = best && (best.file_id || best.fileId);
      return fid ? String(fid) : null;
    };

    const warmFileAssets = async (mse, rawItem) => {
      const fileId = pickWarmFileId(rawItem);
      if (!fileId || warmedFiles.has(fileId)) return;
      if (warmedFiles.size >= 64) {
        const oldest = warmedFiles.keys().next().value;
        if (oldest) warmedFiles.delete(oldest);
      }
      warmedFiles.set(fileId, Date.now());
      const encId = encodeURIComponent(fileId);
      fetch('https://seektables.spotifycdn.com/v1/seektable/' + encId, { mode: 'cors', credentials: 'omit' })
        .then(r => (r && r.ok && typeof r.arrayBuffer === 'function') ? r.arrayBuffer() : null)
        .catch(() => {});
      try {
        const sr = await mse._transport.request(
          '@webgate/storage-resolve/v2/files/audio/interactive/10/' + encId + '?version=10000000&product=9&platform=39&alt=json',
          { method: 'GET', responseType: 'json' }
        );
        const urls = sr && sr.status === 200 && sr.body && Array.isArray(sr.body.cdnurl) ? sr.body.cdnurl : [];
        const cdnUrl = urls.find(u => typeof u === 'string' && u.startsWith('http'));
        if (cdnUrl) {
          const res = await fetch(cdnUrl, {
            method: 'GET', mode: 'cors', credentials: 'omit', headers: { Range: 'bytes=0-262143' },
          });
          if (res && res.ok) await res.arrayBuffer();
        }
      } catch (e) { void e; }
    };

    const warmUpcoming = mse => {
      const upcoming = userQueue.slice(0, 2);
      if (upcoming.length < 2 && contextIndex >= 0) {
        for (let i = contextIndex + 1; i < contextOrder.length && upcoming.length < 2; i++) upcoming.push(contextOrder[i]);
      }
      if (upcoming.length < 2 && repeatMode === 'CONTEXT' && contextOrder.length > 0) {
        for (let i = 0; i < contextOrder.length && upcoming.length < 2; i++) {
          if (contextOrder[i] !== currentUri && !upcoming.includes(contextOrder[i])) upcoming.push(contextOrder[i]);
        }
      }
      if (upcoming.length === 0) return;
      Promise.all(upcoming.map(u => fetchMediaEntry(mse, u).then(item => {
        warmFileAssets(mse, item).catch(() => {});
        return item;
      }).catch(() => null))).then(() => { if (active) emitState(); });
    };

    const isSafeToPreload = () => {
      if (!active || pausedState || drmErrorOnTrack) return false;
      const el = boundMse && boundMse._player;
      if (!el || el.paused || el.ended || !Number.isFinite(el.currentTime)) return false;
      const pos = el.currentTime;
      const curMeta = currentUri && metaCache.get(currentUri);
      const metaDur = (curMeta && curMeta.metadata && curMeta.metadata.duration) ? Number(curMeta.metadata.duration) / 1000 : 0;
      const dur = (Number.isFinite(el.duration) && el.duration > 0) ? el.duration : metaDur;
      if (dur > 0 && dur < 35) return pos >= 8;
      if (dur > 0 && (dur - pos) <= 25) return true;
      return pos >= 15;
    };

    const preloadNext = async targetUri => {
      const nextU = targetUri || peekNextUri();
      if (!nextU || drmErrorOnTrack) return false;
      const { mse, tp } = await ensureMseAndTp();
      if (typeof mse.preload !== 'function') return false;
      const raw = await fetchMediaEntry(mse, nextU);
      if (!active || drmErrorOnTrack) return false;
      const trackObj = await buildLoadTrack(tp, nextU, raw, 0, 'preload');
      await mse.preload(trackObj);
      return true;
    };

    const maybePreloadNext = () => {
      if (!isSafeToPreload()) return;
      const nextU = peekNextUri();
      if (!nextU || nextU === preloadedUri || nextU === preloadingUri) return;
      preloadingUri = nextU;
      const seq = playSeq;
      preloadNext(nextU).then(ok => {
        if (preloadingUri === nextU) preloadingUri = null;
        if (ok && seq === playSeq && peekNextUri() === nextU) preloadedUri = nextU;
      }).catch(() => { if (preloadingUri === nextU) preloadingUri = null; });
    };

    const loadAndPlay = async (uri, isQueued, startPosMs = 0, errDepth = 0) => {
      const seq = ++playSeq;
      active = true; currentUri = uri; currentIsQueued = Boolean(isQueued);
      pausedState = false; bufferingState = true; drmErrorOnTrack = false;
      preloadedUri = null; preloadingUri = null; freezeBaseTime = -1; freezeSinceMs = 0;
      ensureMonitorTimer();
      if (window.__reveraSetAdMuted) window.__reveraSetAdMuted(false);
      emitState();
      try {
        const { mse, tp } = await ensureMseAndTp();
        const rawItem = await fetchMediaEntry(mse, uri);
        if (seq !== playSeq) return;
        const loadTrack = await buildLoadTrack(tp, uri, rawItem, startPosMs, seq);
        if (seq !== playSeq) return;
        await mse.load(loadTrack, { position: startPosMs, autoplay: true, muted: false });
        if (seq !== playSeq) return;
        if (mse._player) bindPlayerElement(mse._player);
        applyElementVolume(getVolume());
        pausedState = Boolean(mse._player && mse._player.paused);
        bufferingState = Boolean(mse._rebuffering);
        emitState();
        warmUpcoming(mse);
      } catch (err) {
        if (seq !== playSeq) return;
        const canAdvance = userQueue.length > 0 || (contextIndex >= 0 && contextIndex + 1 < contextOrder.length);
        if (errDepth < 4 && canAdvance) { await advanceTrack(false, errDepth + 1); }
        else { bufferingState = false; pausedState = true; emitState(); throw err; }
      }
    };

    const advanceTrack = async (manual, errDepth = 0) => {
      if (!manual && repeatMode === 'TRACK' && currentUri) {
        await loadAndPlay(currentUri, currentIsQueued, 0, errDepth);
        return true;
      }
      if (currentUri) { history.push(currentUri); if (history.length > 50) history.shift(); }
      if (userQueue.length > 0) { await loadAndPlay(userQueue.shift(), true, 0, errDepth); return true; }
      if (contextIndex >= 0 && contextIndex + 1 < contextOrder.length) {
        contextIndex++;
        await loadAndPlay(contextOrder[contextIndex], false, 0, errDepth);
        return true;
      }
      if (repeatMode === 'CONTEXT' && contextOrder.length > 0) {
        contextIndex = 0;
        await loadAndPlay(contextOrder[0], false, 0, errDepth);
        return true;
      }
      pausedState = true; bufferingState = false; emitState();
      return false;
    };

    const shuffleRemaining = (list, anchorUri) => {
      const rest = list.filter(u => u !== anchorUri);
      for (let i = rest.length - 1; i > 0; i--) {
        const j = Math.floor(Math.random() * (i + 1));
        const tmp = rest[i]; rest[i] = rest[j]; rest[j] = tmp;
      }
      return [anchorUri, ...rest];
    };

    return {
      isActive: () => active,
      onDrmHttpError: (status, reason) => reportDrmError(status, reason),
      deactivate: () => {
        active = false; playSeq++; preloadedUri = null; preloadingUri = null;
        freezeBaseTime = -1; freezeSinceMs = 0;
        if (freezeTimer !== null) { clearInterval(freezeTimer); freezeTimer = null; }
      },
      canHandlePlay: (uri, trackUri, order) => {
        if (window.__reveraAdBlockEnabled === false) return false;
        const list = Array.isArray(order) ? order.filter(isPlayableUri) : [];
        return isPlayableUri(trackUri) || isPlayableUri(uri) || list.length > 0;
      },
      getState: buildState,
      refreshState: async () => { const st = buildState(); post({ type: 'tv_state', state: st }); return st; },
      play: async (uri, trackUri, order) => {
        const list = Array.isArray(order) ? order.filter(isPlayableUri) : [];
        const target = isPlayableUri(trackUri) ? trackUri : (isPlayableUri(uri) ? uri : (list[0] || null));
        if (!target) return false;
        contextUri = typeof uri === 'string' && uri ? uri : target;
        baseOrder = list.length > 0 ? list.slice() : [target];
        contextOrder = baseOrder.slice();
        let idx = contextOrder.indexOf(target);
        if (idx < 0) { baseOrder.unshift(target); contextOrder.unshift(target); idx = 0; }
        if (shuffleOn && contextOrder.length > 1) { contextOrder = shuffleRemaining(baseOrder, target); idx = 0; }
        contextIndex = idx; userQueue = [];
        await loadAndPlay(target, false, 0);
        return true;
      },
      pause: async () => { const { mse } = await ensureMseAndTp(); pausedState = true; await mse.pause(); emitState(); return true; },
      resume: async () => {
        const { mse } = await ensureMseAndTp(); pausedState = false; await mse.resume();
        applyElementVolume(getVolume()); emitState(); return true;
      },
      seek: async ms => {
        const { mse } = await ensureMseAndTp();
        mse.seek(Math.max(0, Math.round(Number(ms || 0))));
        emitState(); maybePreloadNext(); return true;
      },
      next: async () => advanceTrack(true),
      previous: async () => {
        const { mse } = await ensureMseAndTp();
        const el = mse._player;
        if (el && el.currentTime > 3.5) { mse.seek(0); emitState(); return true; }
        if (contextIndex > 0) { contextIndex--; await loadAndPlay(contextOrder[contextIndex], false, 0); return true; }
        if (history.length > 0) { await loadAndPlay(history.pop(), false, 0); return true; }
        mse.seek(0); emitState(); return true;
      },
      setShuffle: async on => {
        shuffleOn = Boolean(on);
        if (currentUri && baseOrder.length > 1) {
          if (shuffleOn) { contextOrder = shuffleRemaining(baseOrder, currentUri); contextIndex = 0; }
          else { contextOrder = baseOrder.slice(); contextIndex = Math.max(0, contextOrder.indexOf(currentUri)); }
        }
        if (peekNextUri() !== preloadedUri) preloadedUri = null;
        if (boundMse) warmUpcoming(boundMse);
        maybePreloadNext(); emitState(); return true;
      },
      setRepeat: async mode => {
        repeatMode = (mode === 'TRACK' || mode === 'CONTEXT') ? mode : 'OFF';
        if (peekNextUri() !== preloadedUri) preloadedUri = null;
        if (boundMse) warmUpcoming(boundMse);
        maybePreloadNext(); emitState(); return true;
      },
      addToQueue: async uris => {
        const clean = Array.isArray(uris) ? uris.filter(isPlayableUri) : [];
        if (clean.length === 0) return true;
        for (const u of clean) userQueue.push(u);
        if (peekNextUri() !== preloadedUri) preloadedUri = null;
        if (boundMse) warmUpcoming(boundMse);
        maybePreloadNext(); emitState(); return true;
      },
      setSpeed: async speed => {
        speedState = Math.max(0.5, Math.min(2.0, Number(speed || 1.0)));
        if (window.__reveraSetPlaybackRate) window.__reveraSetPlaybackRate(speedState, true);
        if (boundMse && typeof boundMse.setPlaybackSpeed === 'function') {
          try { boundMse.setPlaybackSpeed(speedState); } catch (e) { void e; }
        }
        if (active) emitState();
        return speedState;
      },
    };
  };
})();
"""
}
