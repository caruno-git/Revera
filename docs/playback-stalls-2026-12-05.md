# WIP: playback recovery experiments

These changes are split for independent review on top of origin/main. They address separate failure paths; the complete set has not been validated in long playback sessions on the reporting phones. Passing host tests does not establish that all four user complaints are fixed.

The current diagnostic exporter already preserves all available process Logcat lines (114dda1). DiagnosticDigest.digest() is not called by that exporter.

## Frozen Web Player

Two consecutive failed media reads and bridge pings request a fresh WebView. Pending bridge calls end immediately; the view wakes for recovery. Missing-DRM recovery and frozen-page recovery share the existing limit of two replacements per ten minutes. Five virtual-time tests cover transient silence, replacement, resume, user pause and ordinary reload. Android renderer recovery still needs device testing.

## Playback ownership after reload

Do not capture or automatically restore the old page track when native playback already owns the session. Recheck ownership if native starts during the reload. Two tests cover both timings; association with the reported one-second cutoffs remains unproven.

## Cancelling native close

Move socket closure and background-job cancellation to finally, including cancellation before the state mutex is acquired. Two regression tests block network reporting or the state mutex. The application-level three-second close policy is introduced separately below.

## Media3 release

Release on the player looper independently of the loading queue. Cancel pending queue work and make repeated release requests harmless. A Robolectric test blocks the service-certificate request and verifies cancellation and release. Real Widevine/decoder teardown needs device validation.

## Native session lifetime

Tie now/events collectors to their engine instance and dispose them on stop, dealer loss and failed start. Ignore stale-instance events. Local player release precedes a network close bounded at three seconds. This application-level lifecycle and timeout policy has compile coverage; it needs separate device testing and depends on the preceding native close and Media3 changes.

## Native skip policy

Apply the existing eight-second step budget to batched Next and Previous, watch batched Next for a missing transition, and stop draining after native is disabled or set aside. A 50-command acknowledgement regression does not reproduce long real-account sessions. Slow responses and repeated-track queues still need device review before enabling this policy in a release.

This stack starts from the published origin/main. The separate local command-cancellation fix a1a7067 is absent from that base and is not included here. Review and integrate cancellation-safe command bookkeeping before considering the added timeout policy for release; the acknowledgement test does not cover that missing cancellation regression.

## Legacy diagnostic digest (inactive in exports)

Parse Logcat threadtime headers before classifying messages and retain the newest events per kind. This helper is currently used only by tests: it does not change diagnostic exports or remove any current export limits. Keep or drop it independently.

## Validation

The complete WIP stack passed 61 engine JVM tests, 13 Android-player tests and 294 Spotify API tests in this clean worktree, with no failures or skips. These are stack-level checks, not a separate test run for each intermediate commit. Builds use Java 21, in-process Kotlin compilation, no Gradle/Kotlin daemon and two physical CPU cores; launcher and test-worker affinity were checked. No APK installation or phone playback test is part of this split.
