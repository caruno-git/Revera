/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

/**
 * Shared Spotify TV media-element helpers for [DesktopSpotifyTvBridgeScript] and
 * [DesktopSpotifyTvDirectScript]: volume guard, EME key-hold reset, and CDN asset warm-up.
 */
internal object DesktopSpotifyTvMediaHelpersScript {
    const val MEDIA_HELPERS_SCRIPT: String = """
(() => {
  if (window.__reveraTvMediaHelpersInstalled) return;
  window.__reveraTvMediaHelpersInstalled = true;

  window.__reveraTvCreateMediaControls = ({ getDirectElement }) => {
    let desiredVolume = 1.0;
    window.__reveraDesiredVolume = desiredVolume;

    const pauseAllMedia = () => {
      const directEl = typeof getDirectElement === 'function' ? getDirectElement() : null;
      if (directEl) { try { directEl.pause(); } catch (e) { void e; } }
      try { if (window.__mspMedia) window.__mspMedia.forEach(el => { try { el.pause(); } catch (e) { void e; } }); } catch (e) { void e; }
      try { document.querySelectorAll('audio,video').forEach(el => { try { el.pause(); } catch (e) { void e; } }); } catch (e) { void e; }
    };

    const guardVolume = el => {
      if (!el || el.__reveraVolumeGuard) return;
      el.__reveraVolumeGuard = () => { if (!el.__reveraApplyingVol) applyToElement(el); };
      ['volumechange', 'playing', 'loadedmetadata', 'canplay'].forEach(ev => el.addEventListener(ev, el.__reveraVolumeGuard));
    };

    const applyToElement = el => {
      if (!el) return;
      try { const set = window.__mspMedia || (window.__mspMedia = new Set()); set.add(el); } catch (e) { void e; }
      guardVolume(el);
      if (window.__reveraAdMuted || el.__reveraAdFastForward) {
        if (typeof el.__reveraPreAdVolume === 'number') {
          el.__reveraPreAdVolume = desiredVolume;
          el.__reveraPreAdMuted = desiredVolume <= 0.0005;
        }
        return;
      }
      if (window.__mspQuiet && !window.__reveraMirrorMuted) return;
      const mirrorMuted = Boolean(window.__reveraMirrorMuted);
      const targetMuted = mirrorMuted ? true : desiredVolume <= 0.0005;
      const targetVol = mirrorMuted ? 0 : desiredVolume;
      if (el.__reveraApplyingVol) return;
      el.__reveraApplyingVol = true;
      try {
        if (el.muted !== targetMuted) el.muted = targetMuted;
        if (Math.abs(el.volume - targetVol) > 0.001) el.volume = targetVol;
      } catch (e) { void e; } finally { el.__reveraApplyingVol = false; }
    };

    const applyElementVolume = level => {
      const raw = Number(level);
      if (!Number.isFinite(raw)) return;
      desiredVolume = Math.max(0, Math.min(1, raw));
      window.__reveraDesiredVolume = desiredVolume;
      const directEl = typeof getDirectElement === 'function' ? getDirectElement() : null;
      if (directEl) applyToElement(directEl);
      if (window.__mspMedia && typeof window.__mspMedia.forEach === 'function') window.__mspMedia.forEach(applyToElement);
      try { document.querySelectorAll('audio,video').forEach(applyToElement); } catch (e) { void e; }
    };

    const clearAllKeyHolds = () => {
      const fn = window.__mspClearKeyHold;
      if (typeof fn !== 'function') return;
      const directEl = typeof getDirectElement === 'function' ? getDirectElement() : null;
      if (directEl) fn(directEl);
      if (window.__mspMedia && typeof window.__mspMedia.forEach === 'function') window.__mspMedia.forEach(fn);
      try { document.querySelectorAll('audio,video').forEach(fn); } catch (e) { void e; }
    };

    const nudgePausedMedia = () => {
      if (window.__reveraHostPaused) return;
      const kick = el => {
        if (!el || !el.paused || el.ended || el.__mspKeyHold || el.readyState < 2) return;
        if (typeof window.__mspClearKeyHold === 'function') window.__mspClearKeyHold(el);
        applyToElement(el);
        try { Promise.resolve(el.play()).catch(() => {}); } catch (e) { void e; }
      };
      try { document.querySelectorAll('audio,video').forEach(kick); } catch (e) { void e; }
    };

    window.__reveraReapplyVolume = () => applyElementVolume(desiredVolume);
    return {
      getVolume: () => desiredVolume,
      pauseAllMedia,
      applyToElement,
      applyElementVolume,
      clearAllKeyHolds,
      nudgePausedMedia,
    };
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
    for (let i = 1; i < pool.length; i++) { if ((pool[i].bitrate || 0) > (best.bitrate || 0)) best = pool[i]; }
    const fid = best && (best.file_id || best.fileId);
    return fid ? String(fid) : null;
  };

  window.__reveraTvWarmFileAssets = async (mse, rawItem, warmedFiles) => {
    const fileId = pickWarmFileId(rawItem);
    if (!fileId || warmedFiles.has(fileId)) return;
    if (warmedFiles.size >= 64) { const oldest = warmedFiles.keys().next().value; if (oldest) warmedFiles.delete(oldest); }
    warmedFiles.set(fileId, Date.now());
    const encId = encodeURIComponent(fileId);
    fetch('https://seektables.spotifycdn.com/v1/seektable/' + encId, { mode: 'cors', credentials: 'omit' })
      .then(r => (r && r.ok && typeof r.arrayBuffer === 'function') ? r.arrayBuffer() : null).catch(() => {});
    try {
      const sr = await mse._transport.request('@webgate/storage-resolve/v2/files/audio/interactive/10/' + encId + '?version=10000000&product=9&platform=39&alt=json', { method: 'GET', responseType: 'json' });
      const urls = sr && sr.status === 200 && sr.body && Array.isArray(sr.body.cdnurl) ? sr.body.cdnurl : [];
      const cdnUrl = urls.find(u => typeof u === 'string' && u.startsWith('http'));
      if (cdnUrl) {
        const res = await fetch(cdnUrl, { method: 'GET', mode: 'cors', credentials: 'omit', headers: { Range: 'bytes=0-262143' } });
        if (res && res.ok) await res.arrayBuffer();
      }
    } catch (e) { void e; }
  };
})();
"""
}
