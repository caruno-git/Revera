/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

/**
 * Harmony MSE cache-poisoning guard script for Spotify TV.
 *
 * Clears rejected `_initBufferPromise` handles on Harmony track content objects so a single
 * transient network hiccup cannot permanently poison a track at `0:00` buffering in Harmony's LRU
 * track cache.
 */
internal object DesktopSpotifyTvHarmonyCacheScript {
    const val CACHE_GUARD_SCRIPT: String = """
(() => {
  if (window.__reveraTvHarmonyCacheGuardInstalled) return;
  window.__reveraTvHarmonyCacheGuardInstalled = true;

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
})();
"""
}
