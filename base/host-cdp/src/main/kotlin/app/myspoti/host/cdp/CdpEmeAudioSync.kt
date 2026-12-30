/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.host.cdp

/**
 * Document-start EME/Widevine audio synchronization script for desktop Chromium CDP hosts.
 *
 * Ports upstream Revera's `EmeAudioSync` (host-android) so `HTMLMediaElement.play()` waits until
 * pending `MediaKeySession.update()` calls install the Widevine audio key, and resets tiny
 * sub-1.5s startup drift to 0 so the first second of a DRM track is neither cut off nor played
 * silently before decryption begins.
 */
object CdpEmeAudioSync {
    const val DOCUMENT_START_SCRIPT: String = """
(() => {
  if (window.__mspEmeSyncInstalled) return;
  window.__mspEmeSyncInstalled = true;

  const media = window.__mspMedia || (window.__mspMedia = new Set());
  const SILENT = 0.001;
  if (typeof window.__reveraPlaybackRate !== 'number') window.__reveraPlaybackRate = 1.0;
  if (typeof window.__reveraPreservesPitch !== 'boolean') window.__reveraPreservesPitch = true;
  const applyRate = el => {
    if (!el || el.__reveraAdFastForward) return;
    const rate = Math.max(0.5, Math.min(2.0, Number(window.__reveraPlaybackRate) || 1.0));
    const preserves = Boolean(window.__reveraPreservesPitch);
    try {
      if ('preservesPitch' in el && el.preservesPitch !== preserves) el.preservesPitch = preserves;
      if ('webkitPreservesPitch' in el && el.webkitPreservesPitch !== preserves) el.webkitPreservesPitch = preserves;
      if (Math.abs((el.defaultPlaybackRate || 1.0) - rate) > 0.001) el.defaultPlaybackRate = rate;
      if (el.playbackRate > 0 && Math.abs(el.playbackRate - rate) > 0.001) el.playbackRate = rate;
    } catch (e) { void e; }
  };
  const guardRate = el => {
    if (el.__reveraRateGuard) return;
    el.__reveraRateGuard = () => applyRate(el);
    el.addEventListener('playing', el.__reveraRateGuard);
    el.addEventListener('loadedmetadata', el.__reveraRateGuard);
    el.addEventListener('ratechange', el.__reveraRateGuard);
  };
  window.__reveraSetPlaybackRate = function (rate, preservesPitch) {
    const clamped = Math.max(0.5, Math.min(2.0, Number(rate) || 1.0));
    window.__reveraPlaybackRate = clamped;
    window.__reveraPreservesPitch = Boolean(preservesPitch);
    media.forEach(el => { guardRate(el); applyRate(el); });
    try {
      document.querySelectorAll('audio,video').forEach(el => {
        media.add(el);
        guardRate(el);
        applyRate(el);
      });
    } catch (e) { void e; }
  };
  const silence = window.__mspSilence || (el => {
    if (el.__mspGuard) return;
    el.__mspGuard = () => {
      if (window.__reveraMirrorMuted) {
        if (!el.muted) el.muted = true;
        if (el.volume > 0) el.volume = 0;
        return;
      }
      if (window.__mspQuiet && !el.muted && el.volume > SILENT) el.volume = SILENT;
    };
    el.addEventListener('volumechange', el.__mspGuard);
    el.addEventListener('playing', el.__mspGuard);
  });
  window.__mspSilence = silence;

  const origPlay = HTMLMediaElement.prototype.play;
  const origPause = HTMLMediaElement.prototype.pause;
  const pendingKeys = new Set();
  const keyWaiters = [];

  const releaseKeys = () => {
    if (pendingKeys.size > 0) return;
    while (keyWaiters.length) {
      const fn = keyWaiters.shift();
      try { fn(); } catch (e) { void e; }
    }
    media.forEach(el => {
      if (el.__mspKeyHold && !el.__mspUserPaused && !window.__reveraHostPaused) {
        el.__mspKeyHold = false;
        try {
          if (el.currentTime > 0.05 && el.currentTime < 1.5) el.currentTime = 0;
        } catch (e) { void e; }
        Promise.resolve(origPlay.call(el)).catch(() => {});
      }
    });
  };
  window.__mspClearKeyHold = el => {
    if (!el) return;
    el.__mspUserPaused = false;
    if (pendingKeys.size === 0) el.__mspKeyHold = false;
  };

  const markKeyDone = (session, timedOut) => {
    if (pendingKeys.delete(session)) {
      if (session.__mspTimer) {
        clearTimeout(session.__mspTimer);
        session.__mspTimer = 0;
      }
      if (timedOut && typeof window.__reveraOnKeyTimeout === 'function') {
        try { window.__reveraOnKeyTimeout(); } catch (e) { void e; }
      }
      releaseKeys();
    }
  };

  HTMLMediaElement.prototype.pause = function () {
    this.__mspKeyHold = false;
    this.__mspUserPaused = true;
    return origPause.apply(this, arguments);
  };

  if (typeof MediaKeySession !== 'undefined') {
    const origGen = MediaKeySession.prototype.generateRequest;
    const origUpd = MediaKeySession.prototype.update;
    const origCls = MediaKeySession.prototype.close;

    MediaKeySession.prototype.generateRequest = function () {
      pendingKeys.add(this);
      if (this.__mspTimer) clearTimeout(this.__mspTimer);
      this.__mspTimer = setTimeout(() => markKeyDone(this, true), 4000);
      media.forEach(el => {
        if (!el.paused && el.mediaKeys && el.currentTime < 1.5 && !el.__mspUserPaused) {
          el.__mspKeyHold = true;
          origPause.call(el);
        }
      });
      const p = origGen.apply(this, arguments);
      if (p && typeof p.catch === 'function') p.catch(() => markKeyDone(this, false));
      return p;
    };

    MediaKeySession.prototype.update = function () {
      const p = origUpd.apply(this, arguments);
      if (p && typeof p.finally === 'function') p.finally(() => markKeyDone(this, false));
      else markKeyDone(this, false);
      return p;
    };

    MediaKeySession.prototype.close = function () {
      markKeyDone(this, false);
      return origCls.apply(this, arguments);
    };
  }

  HTMLMediaElement.prototype.play = function () {
    media.add(this);
    silence(this);
    guardRate(this);
    applyRate(this);
    this.__mspUserPaused = false;
    if (!this.__mspWaitingKeyGuard) {
      this.__mspWaitingKeyGuard = true;
      this.addEventListener('waitingforkey', () => {
        // Only hold when an EME key session is actually pending; otherwise Chromium resumes
        // decoding automatically once the key attaches and pausing here would stall playback.
        if (pendingKeys.size > 0 && !this.__mspUserPaused && !window.__reveraHostPaused && this.currentTime < 1.5) {
          this.__mspKeyHold = true;
          try { origPause.call(this); } catch (e) { void e; }
        }
      });
    }
    if (window.__reveraMirrorMuted) {
      this.muted = true;
      this.volume = 0;
    } else if (window.__mspQuiet) {
      this.muted = false;
      this.volume = SILENT;
    }
    if (pendingKeys.size > 0 && this.mediaKeys && this.currentTime < 1.5) {
      this.__mspKeyHold = true;
      const self = this;
      const args = arguments;
      return new Promise((resolve, reject) => {
        keyWaiters.push(() => {
          if (self.__mspUserPaused || window.__reveraHostPaused) {
            self.__mspKeyHold = false;
            resolve();
            return;
          }
          self.__mspKeyHold = false;
          try {
            if (self.currentTime > 0.05 && self.currentTime < 1.5) self.currentTime = 0;
          } catch (e) { void e; }
          Promise.resolve(origPlay.apply(self, args)).then(resolve, reject);
        });
      });
    }
    return origPlay.apply(this, arguments);
  };
})();
"""

    /**
     * Reversible low-power mode for hidden background playback tabs: freezes CSS animations,
     * hides visual-only images/SVGs/canvases (never touching audio/video media elements), clears
     * PerformanceResourceTiming buffers, and throttles requestAnimationFrame to 4 FPS so the
     * invisible React UI stops burning CPU and retaining timing entries.
     */
    const val LOW_POWER_SCRIPT: String = """
(() => {
  if (window.__reveraLowPowerInstalled) return;
  window.__reveraLowPowerInstalled = true;
  window.__reveraLowPower = false;

  const STYLE_ID = '__revera_low_power_style';
  const origRaf = window.requestAnimationFrame ? window.requestAnimationFrame.bind(window) : null;
  const origCancelRaf = window.cancelAnimationFrame ? window.cancelAnimationFrame.bind(window) : null;
  const timers = new Map();
  let nextId = 100000;

  if (origRaf && origCancelRaf) {
    window.requestAnimationFrame = function (cb) {
      if (!window.__reveraLowPower) return origRaf(cb);
      const id = ++nextId;
      const t = setTimeout(() => {
        timers.delete(id);
        try { cb(performance.now()); } catch (e) { void e; }
      }, 250);
      timers.set(id, t);
      return id;
    };
    window.cancelAnimationFrame = function (id) {
      const t = timers.get(id);
      if (t !== undefined) {
        clearTimeout(t);
        timers.delete(id);
        return;
      }
      return origCancelRaf(id);
    };
  }

  const trimTransientBuffers = () => {
    try {
      if (typeof performance !== 'undefined') {
        if (typeof performance.clearResourceTimings === 'function') performance.clearResourceTimings();
        if (typeof performance.clearMarks === 'function') performance.clearMarks();
        if (typeof performance.clearMeasures === 'function') performance.clearMeasures();
      }
    } catch (e) { void e; }
  };

  if (typeof performance !== 'undefined' && typeof performance.addEventListener === 'function') {
    performance.addEventListener('resourcetimingbufferfull', trimTransientBuffers);
  }

  const syncStyle = () => {
    const existing = document.getElementById(STYLE_ID);
    if (window.__reveraLowPower) {
      if (!existing && document.head) {
        const style = document.createElement('style');
        style.id = STYLE_ID;
        style.textContent = '*,*::before,*::after{animation:none!important;transition:none!important}img,picture,svg,canvas{display:none!important}';
        document.head.appendChild(style);
      }
    } else if (existing) {
      existing.remove();
    }
  };

  window.__reveraTrimMemory = trimTransientBuffers;

  window.__reveraSetLowPower = function (on) {
    window.__reveraLowPower = Boolean(on);
    syncStyle();
    try {
      if (typeof performance !== 'undefined' && typeof performance.setResourceTimingBufferSize === 'function') {
        performance.setResourceTimingBufferSize(window.__reveraLowPower ? 0 : 150);
      }
    } catch (e) { void e; }
    if (window.__reveraLowPower) trimTransientBuffers();
  };

  document.addEventListener('DOMContentLoaded', syncStyle);
})();
"""
}
