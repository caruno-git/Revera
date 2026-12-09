# Offline playback, lyrics and screen loading

## Problems found

- `OfflineStore.isOnline` treated Android's `INTERNET` capability as proof of connectivity. A Wi-Fi router without an uplink still has that capability. Screen reads then waited for the Web Player's 30-second readiness deadline.
- `LyricsApi.fetch` tried downloaded lyrics early only when that connectivity check said offline. If no local result existed it still entered the network resolver offline. Plain lyrics and usable results obtained while an extension was slow were not persisted in the ordinary disk cache.
- YTM downloads use `ytm-<video-id>` filenames, but the currently playing YTM track has no Spotify id. Its lyric request could not find the downloaded lyric file by that blank id.
- `LocalPlayPlan` deliberately kept a partly downloaded list on streaming playback when online, to preserve its unsaved entries. Starting a saved row in such a list could therefore stream it again.
- A local playback start could also adopt old Spotify queue entries, including unsaved streams, even offline.

## Changes

`NetworkStatus` tracks the default network. No route or a captive portal is offline immediately. An Android-validated network is accepted immediately. For an unvalidated route, two concurrent credential-free HTTPS HEAD requests check whether either music service can answer, with a three-second bound. This preserves usable VPNs that block Android's own validation endpoint. Failed checks retry every 15 seconds; network/capability changes update the state directly. Readiness waits and the guarded reads stop waiting on a known offline state. Cached home/library data is shown before refreshing, including separate YTM caches. Connection recovery retries failed screens.

The lyrics resolver reads disk and download sidecars before contacting providers. A known offline miss starts no provider lookup and creates no permanent negative result. Complete plain and synced results can survive a restart, including usable results returned while extensions were still pending. The download filename identity is now separate from the Spotify lookup id, including YTM download and playback paths.

Downloaded playback goes to the existing local player. A wholly local list keeps its whole queue there, including its existing shuffle, repeat and crossfade behavior. A partly downloaded online list uses the existing mixed-queue controller, with local files as boundaries between stream requests. Unsaved recordings still use their usual source selection. A download-priority mixed queue requests only the current stream so that a backend cannot preload a saved recording behind Revera's queue. Offline progression skips unsaved rows while preserving local order. A remote Spotify Connect device continues to receive remote playback commands.

Mixed queue edits now use stable row identities and remain in the queue controller across file, native and web-source handoffs. Repeat-all belongs to that controller when a backend holds only one item. Fully local queues retain Media3's existing repeat behavior. A local start offline, or inside a mixed queue, no longer adopts unrelated remote queue items.

## Validation and limits

Android debug application compilation and the focused JVM run passed: **198 tests, zero failures, zero errors, zero skipped**. A final source check also passed. Builds used Java 21, CPU affinity 0,1, at most two workers, in-process Kotlin, a 768 MiB Gradle heap and no Gradle daemon.

Focused Android/JVM tests cover network absence, an unvalidated working VPN, a failed/stalled probe, recovery, loss during a request, YTM lyric sidecar identity, mixed queue boundaries, duplicates and edits, order, and repeat behavior. Existing lyric parsing/translation, audio routing, offline index and YTM screen tests are included in the verification run.

A device run with airplane mode and Wi-Fi without an uplink is still required. Unit tests do not establish audible handoff timing or eliminate every possible network timeout after an already-running blocking HTTP request. This change does not invent lyrics that were never obtained while online. The ARMv8 debug APK `1.1.0-beta.2-offline-wip+9caa84b` was signature-verified and installed with `adb install -r` on Xiaomi 23117RA68G; the package and first-install timestamp were preserved. The user subsequently confirmed that offline lyrics now work. Audible handoff behavior and Wi-Fi without an uplink have not been independently validated on the device.
