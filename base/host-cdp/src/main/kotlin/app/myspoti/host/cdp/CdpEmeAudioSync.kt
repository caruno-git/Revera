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
  const silence = window.__mspSilence || (el => {
    if (el.__mspGuard) return;
    el.__mspGuard = () => {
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
      if (el.__mspKeyHold && !el.__mspUserPaused) {
        el.__mspKeyHold = false;
        try {
          if (el.currentTime > 0.05 && el.currentTime < 1.5) el.currentTime = 0;
        } catch (e) { void e; }
        Promise.resolve(origPlay.call(el)).catch(() => {});
      }
    });
  };

  const markKeyDone = session => {
    if (pendingKeys.delete(session)) {
      if (session.__mspTimer) {
        clearTimeout(session.__mspTimer);
        session.__mspTimer = 0;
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
      this.__mspTimer = setTimeout(() => markKeyDone(this), 4000);
      media.forEach(el => {
        if (!el.paused && el.mediaKeys && el.currentTime < 1.5 && !el.__mspUserPaused) {
          el.__mspKeyHold = true;
          origPause.call(el);
        }
      });
      const p = origGen.apply(this, arguments);
      if (p && typeof p.catch === 'function') p.catch(() => markKeyDone(this));
      return p;
    };

    MediaKeySession.prototype.update = function () {
      const p = origUpd.apply(this, arguments);
      if (p && typeof p.finally === 'function') p.finally(() => markKeyDone(this));
      else markKeyDone(this);
      return p;
    };

    MediaKeySession.prototype.close = function () {
      markKeyDone(this);
      return origCls.apply(this, arguments);
    };
  }

  HTMLMediaElement.prototype.play = function () {
    media.add(this);
    silence(this);
    this.__mspUserPaused = false;
    if (!this.__mspWaitingKeyGuard) {
      this.__mspWaitingKeyGuard = true;
      this.addEventListener('waitingforkey', () => {
        if (!this.__mspUserPaused && this.currentTime < 1.5) {
          this.__mspKeyHold = true;
          try { origPause.call(this); } catch (e) { void e; }
        }
      });
    }
    if (window.__mspQuiet) {
      this.muted = false;
      this.volume = SILENT;
    }
    if (pendingKeys.size > 0 && this.mediaKeys && this.currentTime < 1.5) {
      this.__mspKeyHold = true;
      const self = this;
      const args = arguments;
      return new Promise((resolve, reject) => {
        keyWaiters.push(() => {
          if (self.__mspUserPaused) {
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
}
