# Android Java API compatibility

The December 4 report from Samsung SM-A705FN / Android 11 contains two distinct failures:

- The saved crash from the previous process calls `URLEncoder.encode(String, Charset)`, introduced in Android API 33. The catalogue fix uses the charset-name overload, available since API 1. It is included separately from the packaging change below.
- Music-video lookup reports a missing `Collectors.toUnmodifiableList()`, also introduced in API 33. Nine NewPipe extraction methods call it, including YouTube thumbnail parsing, suggestions, channel tags and mix thumbnails, plus SoundCloud, Bandcamp and PeerTube image parsing.

## Packaging change

Enable core library desugaring in the Android app and package `com.android.tools:desugar_jdk_libs:2.1.5`. D8 retargets unsupported Java library calls in the application and its dependencies to compatible implementations shipped inside the APK. The NewPipe sources and immutable-list behavior stay unchanged. TV uses the same app module.

The source/bytecode audit also found `List.of`, `Map.of`, `Set.of`, `Objects.requireNonNullElse`, `Optional.or` and `Optional.stream` in NewPipe. Some already have D8 backports without core library desugaring; source references alone do not prove a runtime failure. The collector call was still a direct platform reference in the existing debug APK. Cronet's `QuicOptions.Builder.setIdleConnectionTimeout(Duration)` also referenced API 31's `Duration.toSeconds()`; the desugaring configuration provides its API 26–30 replacement.

`ClassValue` references in coroutines/serialization are guarded by Android/platform detection or `Class.forName` with a fallback. They are not treated as confirmed compatibility bugs. API metadata can also report newly declared overrides of previously inherited methods; those require inspection before classifying them as failures.

## Validation

The audit compares method references with the installed Android SDK API metadata. It covers compiled app/module code and packaged DEX; it does not prove compatibility of reflection, dynamically loaded extensions, native code or every Android framework call.

The instrumented `NewPipeJavaApiCompatibilityTest` invokes the actual NewPipe suggestion extractor with an offline response fixture, checks its immutable result and checks `Description`'s null fallback. Run it on API 29 and 30; a host JVM uses its own Java library and cannot expose these Android linkage failures.

Build validation succeeded: `:catalog:test`, `:app:assembleDebug` and `:app:assembleDebugAndroidTest`. The catalogue result contains 79 tests (75 passed, four pre-existing skips); both URL-encoding regressions pass. The instrumented tests compile but have not been executed on API 29/30.

Inspection of the resulting debug APK verifies all nine NewPipe collector callers target `j$/util/stream/DesugarCollectors.toUnmodifiableList()`, whose implementation is packaged in the APK. No direct platform `Collectors.toUnmodifiable*`, `Duration.toSeconds()` or `URLEncoder.encode(String, Charset)` method reference remains. The Duration call targets `j$/time/DesugarDuration`. Remaining newer-API method references include the guarded ClassValue path and desugaring's Flow conversion wrappers, not additional confirmed app failures.

`aapt` verifies `app.revera.dev`, the explicit local test version `1.1.0-beta.2-java-compat` (100102) and debuggable=true; `apksigner verify` passes with the local Android Debug key. Gradle ran on Java 21 without a daemon, Kotlin compilation was in-process, and the launcher inherited affinity to CPU 0/1 (different physical cores). Build log: `/mnt/secssd/revera-java-compat-checks-20261205.log`.

No application is installed or published as part of this change.
