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

  const resolveHarmonyMsePlayer = player => (
    typeof window.__reveraTvResolveMse === 'function' ? window.__reveraTvResolveMse(player) : Promise.resolve(null)
  );

  window.__reveraTvCreateDirectEngine = ({ post, getPlayer, getVolume, applyElementVolume }) => {
    const metaCache = new Map();
    const warmedFiles = new Map();
    let active = false, tpDisconnected = false, contextUri = null;
    let baseOrder = [], contextOrder = [], contextIndex = -1, userQueue = [], history = [];
    let currentUri = null, currentIsQueued = false, shuffleOn = false, repeatMode = 'OFF';
    let pausedState = false, userPaused = false, switchingTrack = false, loadingMse = false, bufferingState = false, speedState = 1.0;
    let playSeq = 0, mseLoadSeq = 0, seekSeq = 0, autoKickSeq = -1, pendingSeekMs = -1, pendingSeekUntil = 0, boundMse = null;
    let preloadedUri = null, preloadingUri = null, drmErrorOnTrack = false, lastDrmSeq = -1, lastDrmAt = 0, lastPosEmitAt = 0;
    let freezeSeq = -1, freezeBaseTime = -1, freezeSinceMs = 0, freezeTimer = null;

    const pauseMediaElements = () => {
      try { if (boundMse && boundMse._player) boundMse._player.pause(); } catch (e) { void e; }
      try { if (window.__mspMedia) window.__mspMedia.forEach(el => { try { el.pause(); } catch (e) { void e; } }); } catch (e) { void e; }
      try { document.querySelectorAll('audio,video').forEach(el => { try { el.pause(); } catch (e) { void e; } }); } catch (e) { void e; }
    };

    const stopMonitorTimer = () => {
      if (freezeTimer !== null) { clearInterval(freezeTimer); freezeTimer = null; }
      freezeBaseTime = -1; freezeSinceMs = 0;
    };

    const pauseMseNow = mse => {
      if (mse && typeof mse.pause === 'function') {
        try { Promise.resolve(mse.pause()).catch(() => {}); } catch (e) { void e; }
      }
      pauseMediaElements();
    };

    const withTimeout = (promise, ms, label) => new Promise((resolve, reject) => {
      let done = false;
      const t = setTimeout(() => { if (!done) { done = true; reject(new Error(label)); } }, ms);
      Promise.resolve(promise).then(
        v => { if (!done) { done = true; clearTimeout(t); resolve(v); } },
        e => { if (!done) { done = true; clearTimeout(t); reject(e); } }
      );
    });

    const abortPlaybackOnDrm = () => {
      drmErrorOnTrack = true; userPaused = true; switchingTrack = false; pausedState = true; bufferingState = false;
      window.__reveraHostPaused = true; playSeq++; seekSeq++; pendingSeekMs = -1; pendingSeekUntil = 0; preloadedUri = null; preloadingUri = null; stopMonitorTimer();
      pauseMseNow(boundMse);
    };

    const isPlayableUri = u => typeof u === 'string' && (u.startsWith('spotify:track:') || u.startsWith('spotify:episode:'));
    const currentPosMs = () => {
      const el = boundMse && boundMse._player;
      const raw = (el && Number.isFinite(el.currentTime)) ? Math.max(0, Math.round(el.currentTime * 1000)) : 0;
      if (pendingSeekMs >= 0 && Date.now() < pendingSeekUntil) return pendingSeekMs;
      return raw;
    };

    const reportDrmError = (status, reason, overridePosMs) => {
      if (active) {
        if (lastDrmSeq === playSeq) return;
        const posMs = typeof overridePosMs === 'number' && Number.isFinite(overridePosMs)
          ? Math.max(0, Math.round(overridePosMs)) : currentPosMs();
        const uri = currentUri;
        abortPlaybackOnDrm();
        lastDrmSeq = playSeq;
        post({ type: 'tv_drm_error', status, reason, uri, positionMs: posMs });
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

    window.__reveraOnKeyTimeout = () => {
      if (active && !pausedState && !drmErrorOnTrack) {
        reportDrmError(429, 'eme_key_timeout');
      }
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
      if (!el) return;
      try {
        const set = window.__mspMedia || (window.__mspMedia = new Set());
        set.add(el);
      } catch (e) { void e; }
      applyElementVolume(getVolume());
      if (el.__reveraWaitingKeyBound) return;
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
          }, 450);
        });
        el.addEventListener('seeked', () => {
          if (!active) return;
          pendingSeekMs = -1; pendingSeekUntil = 0; freezeBaseTime = -1; freezeSinceMs = 0; lastPosEmitAt = Date.now();
          emitState();
        });
      } catch (e) { void e; }
    };

    const ensurePlayingEl = async (mse, seq) => {
      if (seq !== playSeq || !active || userPaused || window.__reveraHostPaused) return;
      const el = mse && mse._player;
      if (el && typeof window.__mspClearKeyHold === 'function') window.__mspClearKeyHold(el);
      applyElementVolume(getVolume());
      if (!el || !el.paused || el.ended || el.__mspKeyHold) return;
      try { if (mse && typeof mse.resume === 'function') await withTimeout(Promise.resolve(mse.resume()), 2500, 'resume').catch(() => {}); } catch (e) { void e; }
      if (seq !== playSeq || !active || userPaused || window.__reveraHostPaused) return;
      const curEl = mse && mse._player;
      if (curEl && curEl.paused && !curEl.ended && !curEl.__mspKeyHold) {
        if (typeof window.__mspClearKeyHold === 'function') window.__mspClearKeyHold(curEl);
        try { Promise.resolve(curEl.play()).catch(() => {}); } catch (e) { void e; }
      }
      applyElementVolume(getVolume());
    };

    const ensureMonitorTimer = () => {
      if (freezeTimer !== null) return;
      freezeTimer = setInterval(() => {
        if (!active || userPaused || window.__reveraHostPaused) { stopMonitorTimer(); return; }
        const el = boundMse && boundMse._player;
        if (el) bindPlayerElement(el);
        maybePreloadNext();
        if (el && el.paused && !el.ended && !switchingTrack && !loadingMse && !el.__mspKeyHold && el.readyState >= 2 && autoKickSeq !== playSeq) {
          autoKickSeq = playSeq;
          ensurePlayingEl(boundMse, playSeq).then(() => {
            const cur = boundMse && boundMse._player;
            if (active && cur && !cur.paused && pausedState) { pausedState = false; bufferingState = false; emitState(); }
          }).catch(() => {});
          return;
        }
        if (pausedState || !el || el.paused || el.ended || el.seeking || (pendingSeekMs >= 0 && Date.now() < pendingSeekUntil) || !Number.isFinite(el.currentTime)) {
          freezeBaseTime = -1; freezeSinceMs = 0; return;
        }
        const t = el.currentTime;
        if (t < 6.0 || !isBufferedAhead(el, 0.75)) { freezeBaseTime = -1; freezeSinceMs = 0; return; }
        if (freezeSeq !== playSeq || freezeBaseTime < 0 || Math.abs(t - freezeBaseTime) >= 0.15) {
          freezeSeq = playSeq; freezeBaseTime = t; freezeSinceMs = Date.now(); return;
        }
        const stallThresholdMs = (t >= 8.5 && t <= 12.0) ? 900 : 2000;
        if (Date.now() - freezeSinceMs >= stallThresholdMs) {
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
        ? meta.images.map(img => ({ url: String(img.url || ''), width: typeof img.width === 'number' ? img.width : null, height: typeof img.height === 'number' ? img.height : null })).filter(i => i.url) : [];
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
          mse.on('playing', () => {
            if (!active || userPaused || window.__reveraHostPaused) { pauseMseNow(mse); return; }
            if (switchingTrack) { pauseMediaElements(); return; }
            pausedState = false; bufferingState = false; applyElementVolume(getVolume()); emitState();
          });
          mse.on('paused', () => { if (!active || switchingTrack || loadingMse) return; pausedState = true; emitState(); });
          mse.on('rebuffering_start', () => { if (!active) return; bufferingState = true; emitState(); });
          mse.on('rebuffering_end', () => {
            if (!active) return;
            bufferingState = false;
            pausedState = Boolean(mse._player && mse._player.paused);
            emitState();
          });
          mse.on('position_changed', () => {
            if (!active) return;
            const now = Date.now();
            if (now - lastPosEmitAt >= 1000) { lastPosEmitAt = now; emitState(); }
            maybePreloadNext();
          });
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
      const resp = await withTimeout(mse._transport.request('@webgate/track-playback/v1/media/' + uri + '?' + q, { method: 'GET', responseType: 'json' }), 10000, 'Spotify media request timed out (network)');
      const item = resp && resp.status === 200 && resp.body && resp.body.media && resp.body.media[uri] && resp.body.media[uri].item;
      if (!item) throw new Error('Spotify track media unavailable for ' + uri);
      if (metaCache.size >= 256) { const oldest = metaCache.keys().next().value; if (oldest) metaCache.delete(oldest); }
      metaCache.set(uri, item);
      return item;
    };

    const buildLoadTrack = async (tp, uri, rawItem, startPosMs, seqTag, allowLogging = false) => {
      const cloned = JSON.parse(JSON.stringify(rawItem));
      if (cloned.manifest && window.__reveraAdBlockEnabled !== false) {
        const capBitrate = arr => { if (!Array.isArray(arr)) return arr; const low = arr.filter(f => !f.bitrate || f.bitrate <= 160000); return low.length > 0 ? low : arr; };
        cloned.manifest.file_ids_mp4 = capBitrate(cloned.manifest.file_ids_mp4);
        cloned.manifest.file_ids_mp4_dual = capBitrate(cloned.manifest.file_ids_mp4_dual);
      }
      const resolver = tp && tp._manifestTrackResolver;
      if (!resolver || typeof resolver.resolveFromStateTrack !== 'function') throw new Error('Spotify TV manifest resolver unavailable');
      const resolved = await resolver.resolveFromStateTrack(cloned);
      if (!resolved || !resolved.playable) throw new Error('Unplayable Spotify item ' + uri);
      return Object.assign({}, resolved, {
        playableURI: resolved.uri, contentType: 'music',
        options: { position: startPosMs, paused: false, playedThreshold: 30000, useDefaultPlaybackSpeed: false, playbackSpeed: speedState, mediaPlaybackMode: 'audio' },
        logData: {
          noLog: !allowLogging, noTSV: !allowLogging, deviceId: 'local', playbackId: 'revera-direct-' + seqTag,
          reason: 'clickrow', displayTrack: uri, playContext: contextUri || uri, uriType: resolved.uriType || 'track',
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
      for (const u of userQueue) { const e = metaCache.get(u); nextList.push(mapMetaToItem(u, e && e.metadata, true)); }
      if (contextIndex >= 0 && contextIndex + 1 < contextOrder.length) {
        const end = Math.min(contextOrder.length, contextIndex + 25);
        for (let i = contextIndex + 1; i < end; i++) { const u = contextOrder[i]; const e = metaCache.get(u); nextList.push(mapMetaToItem(u, e && e.metadata, false)); }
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
        restrictions: { canPause: true, canResume: true, canSeek: true, canSkipNext: true, canSkipPrevious: true, canAddToQueue: true, canSetQueue: true },
      };
    };

    const emitState = () => post({ type: 'tv_state', state: buildState() });

    const peekNextUri = () => {
      if (userQueue.length > 0) return userQueue[0];
      if (contextIndex >= 0 && contextIndex + 1 < contextOrder.length) return contextOrder[contextIndex + 1];
      if (repeatMode === 'CONTEXT' && contextOrder.length > 0) return contextOrder[0];
      return null;
    };

    const warmFileAssets = (mse, rawItem) => (typeof window.__reveraTvWarmFileAssets === 'function' ? window.__reveraTvWarmFileAssets(mse, rawItem, warmedFiles) : Promise.resolve());

    let metaWarmGen = 0;
    const warmQueueMeta = async (mse, uris, gen) => {
      for (let i = 0; i < uris.length; i += 3) {
        if (!active || gen !== metaWarmGen || window.__reveraMirrorMuted) return;
        const batch = uris.slice(i, i + 3).filter(u => !metaCache.has(u));
        if (batch.length === 0) continue;
        const res = await Promise.all(batch.map(u => fetchMediaEntry(mse, u).catch(() => null)));
        if (active && gen === metaWarmGen && res.some(Boolean)) emitState();
      }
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
      const visibleMeta = [];
      for (const u of userQueue) { if (!upcoming.includes(u) && !metaCache.has(u)) visibleMeta.push(u); }
      if (contextIndex >= 0 && contextIndex + 1 < contextOrder.length) {
        const end = Math.min(contextOrder.length, contextIndex + 25);
        for (let i = contextIndex + 1; i < end; i++) {
          const u = contextOrder[i];
          if (!upcoming.includes(u) && !visibleMeta.includes(u) && !metaCache.has(u)) visibleMeta.push(u);
        }
      }
      const gen = ++metaWarmGen;
      if (upcoming.length === 0) { if (visibleMeta.length > 0) warmQueueMeta(mse, visibleMeta, gen).catch(() => {}); return; }
      Promise.all(upcoming.map(u => fetchMediaEntry(mse, u).then(item => { warmFileAssets(mse, item).catch(() => {}); return item; }).catch(() => null))).then(() => {
        if (active) emitState();
        if (active && visibleMeta.length > 0) warmQueueMeta(mse, visibleMeta, gen).catch(() => {});
      });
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

    const loadAndPlay = async (uri, isQueued, startPosMs = 0, errDepth = 0, allowLogging = false) => {
      const seq = ++playSeq;
      active = true; currentUri = uri; currentIsQueued = Boolean(isQueued);
      userPaused = false; switchingTrack = true; pausedState = false; bufferingState = true; drmErrorOnTrack = false;
      window.__reveraHostPaused = false;
      preloadedUri = null; preloadingUri = null; seekSeq++; pendingSeekMs = -1; pendingSeekUntil = 0; freezeBaseTime = -1; freezeSinceMs = 0; lastPosEmitAt = Date.now();
      // Silence previous track synchronously (never fire an unawaited async mse.pause() that races with mse.load()).
      pauseMediaElements();
      ensureMonitorTimer();
      if (window.__reveraSetAdMuted) window.__reveraSetAdMuted(false);
      emitState();
      try {
        const { mse, tp } = await ensureMseAndTp();
        const rawItem = await fetchMediaEntry(mse, uri);
        if (seq !== playSeq || !active || userPaused || window.__reveraHostPaused) return;
        const loadTrack = await buildLoadTrack(tp, uri, rawItem, startPosMs, seq, allowLogging);
        if (seq !== playSeq || !active || userPaused || window.__reveraHostPaused) return;
        if (mse._player && typeof window.__mspClearKeyHold === 'function') window.__mspClearKeyHold(mse._player);
        switchingTrack = false; loadingMse = true;
        mseLoadSeq = seq;
        try {
          await withTimeout(mse.load(loadTrack, { position: startPosMs, autoplay: true, muted: Boolean(window.__reveraMirrorMuted) }), 12000, 'Spotify audio load timed out (network)');
        } finally { if (seq === playSeq) loadingMse = false; }
        if (seq !== playSeq || !active || userPaused || window.__reveraHostPaused) {
          if (mseLoadSeq === seq || !active || userPaused || window.__reveraHostPaused) pauseMseNow(mse);
          return;
        }
        if (mse._player) bindPlayerElement(mse._player);
        await ensurePlayingEl(mse, seq);
        if (seq !== playSeq || !active || userPaused || window.__reveraHostPaused) return;
        pausedState = Boolean(mse._player && mse._player.paused && !mse._player.__mspKeyHold);
        bufferingState = Boolean(mse._rebuffering);
        emitState();
        setTimeout(() => { ensurePlayingEl(mse, seq).catch(() => {}); }, 250);
        if (!window.__reveraMirrorMuted) warmUpcoming(mse);
      } catch (err) {
        if (seq === playSeq) { switchingTrack = false; loadingMse = false; }
        if (seq !== playSeq || !active || userPaused || window.__reveraHostPaused) return;
        const errMsg = String((err && err.message) || err || '');
        const isUnplayable = errMsg.includes('Unplayable Spotify item');
        const canAdvance = userQueue.length > 0 || (contextIndex >= 0 && contextIndex + 1 < contextOrder.length);
        if (isUnplayable && errDepth < 2 && canAdvance) { await advanceTrack(false, errDepth + 1); }
        else { bufferingState = false; pausedState = true; stopMonitorTimer(); emitState(); throw err; }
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

    const seekToMs = async ms => {
      const { mse } = await ensureMseAndTp();
      const el = mse._player;
      const curMeta = currentUri && metaCache.get(currentUri);
      const durMs = (el && Number.isFinite(el.duration) && el.duration > 0) ? Math.round(el.duration * 1000) : ((curMeta && curMeta.metadata && Number(curMeta.metadata.duration)) || 0);
      let target = Math.max(0, Math.round(Number(ms || 0)));
      if (durMs > 0) target = Math.min(target, durMs);
      const seq = ++seekSeq; pendingSeekMs = target; pendingSeekUntil = Date.now() + 4000; freezeBaseTime = -1; freezeSinceMs = 0;
      await withTimeout(Promise.resolve(mse.seek(target)), 8000, 'Spotify TV seek timed out').catch(() => {});
      if (seq !== seekSeq || !active) return false;
      const curEl = boundMse && boundMse._player;
      const raw = (curEl && Number.isFinite(curEl.currentTime)) ? Math.round(curEl.currentTime * 1000) : -1;
      if (!curEl || (!curEl.seeking && (raw < 0 || Math.abs(raw - target) <= 500))) { pendingSeekMs = -1; pendingSeekUntil = 0; }
      pausedState = Boolean(curEl && curEl.paused); bufferingState = Boolean(mse._rebuffering); lastPosEmitAt = Date.now();
      emitState(); maybePreloadNext(); return true;
    };

    return {
      isActive: () => active,
      isTpDisconnected: () => tpDisconnected,
      getMediaElement: () => (boundMse && boundMse._player) || null,
      getMse: () => boundMse,
      onDrmHttpError: (status, reason) => reportDrmError(status, reason),
      abortOnDrmError: () => abortPlaybackOnDrm(),
      deactivate: () => {
        active = false; userPaused = true; switchingTrack = false; loadingMse = false; pausedState = true; bufferingState = false;
        window.__reveraHostPaused = true; playSeq++; seekSeq++; pendingSeekMs = -1; pendingSeekUntil = 0; preloadedUri = null; preloadingUri = null; stopMonitorTimer();
        pauseMseNow(boundMse);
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
        await loadAndPlay(target, false, 0, 0, false);
        return true;
      },
      playMirror: async (uri, trackUri, posMs) => {
        const target = isPlayableUri(trackUri) ? trackUri : (isPlayableUri(uri) ? uri : null);
        if (!target) return false;
        contextUri = typeof uri === 'string' && uri ? uri : target;
        baseOrder = [target]; contextOrder = [target]; contextIndex = 0; userQueue = [];
        await loadAndPlay(target, false, Math.max(0, Math.round(Number(posMs || 0))), 0, true);
        return true;
      },
      pause: async () => {
        playSeq++; userPaused = true; switchingTrack = false; pausedState = true; bufferingState = false;
        window.__reveraHostPaused = true; stopMonitorTimer(); pauseMseNow(boundMse);
        try { const { mse } = await ensureMseAndTp(); await mse.pause(); } catch (e) { void e; }
        pauseMediaElements(); emitState(); return true;
      },
      resume: async () => {
        userPaused = false; switchingTrack = false; window.__reveraHostPaused = false;
        const { mse } = await ensureMseAndTp(); pausedState = false; await mse.resume();
        ensureMonitorTimer(); applyElementVolume(getVolume()); emitState(); return true;
      },
      seek: ms => seekToMs(ms),
      next: async () => { userPaused = false; window.__reveraHostPaused = false; return advanceTrack(true); },
      previous: async () => {
        userPaused = false; window.__reveraHostPaused = false;
        const { mse } = await ensureMseAndTp();
        const el = mse._player;
        if (el && el.currentTime > 3.5) return seekToMs(0);
        if (contextIndex > 0) { contextIndex--; await loadAndPlay(contextOrder[contextIndex], false, 0); return true; }
        if (history.length > 0) { await loadAndPlay(history.pop(), false, 0); return true; }
        return seekToMs(0);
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
        if (boundMse && typeof boundMse.setPlaybackSpeed === 'function') { try { boundMse.setPlaybackSpeed(speedState); } catch (e) { void e; } }
        if (active) emitState(); return speedState;
      },
    };
  };
})();
"""
}
