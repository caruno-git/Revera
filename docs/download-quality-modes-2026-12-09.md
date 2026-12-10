# Explicit download quality requirements

The existing FLAC/CD and Hi-Res download choices ranked extension offers but did not enforce a minimum. A lossy M4A/MP3 could be saved after a better offer failed or a slower source missed the first response round. Labels therefore described a preference while appearing to promise the saved format.

Download quality now has two explicit modes, shown in Classic, Immersive and the per-download picker:

- **Require selected quality** (default): CD requires genuine FLAC with at least 16-bit / 44.1 kHz. Hi-Res requires genuine FLAC with at least 24-bit / 44.1 kHz. M4A and MP3 offers are skipped for these choices. Unknown FLAC offer parameters are allowed through to inspection, but the downloaded FLAC STREAMINFO must meet the requirement. A mislabeled or lower-quality file is not saved. Sources that answer later still get a chance through the existing dispatch rounds.
- **Prefer selected quality**: retain the existing best-fit ordering and allow a fallback. The stored offline index records when the final file was below the requested level. Downloads show actual file formats and an explicit fallback note, with a format/count summary for the whole download library.

The global quality choice stays visible even when an extension places its own quality settings in Downloads: the app validates every source's output. A quality failure is shown as a retryable failure with its own explanation, rather than as an unavailable recording. Retrying such a failure uses the current chosen quality and mode.

The Smallest option still permits native lossy files and conversion from FLAC to AAC. Existing downloads are not rewritten or automatically downloaded again. Format labels for existing files come from their stored filenames; the new fallback marker applies to new downloads. Existing audio duration and matching checks remain in place. FLAC header inspection establishes container/sample parameters, not whether an upstream provider transcoded a lossy recording into FLAC.

Checks cover lossy offers with false high-resolution metadata, unknown offer parameters, real measured CD versus Hi-Res headers, 16-bit high-rate audio, low-rate FLAC, small-file mode, and backward-compatible persistence of fallback markers. APK assembly/install and device verification are separate from this source change.

## Validation

All modified production Kotlin files were compiled separately against the project's resolved debug classpath and current Compose/serialization compiler plugins. Four selected JUnit suites passed: **34 tests**, covering the quality policy, real FLAC header measurements, offer ordering, fallback-index compatibility and existing offline-index/extension-setting behavior.

The full Gradle debug test invocation exceeded a 512 MiB Java heap during application compilation; it did not complete. Validation therefore used focused compilation plus JUnit with a cgroup cap of 768 MiB RAM and 128 MiB swap, CPU affinity 0,1. No APK was assembled or installed for this change, and no existing download was changed. The complete debug build and device UI/download scenarios remain unverified.
