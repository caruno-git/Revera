# Revera

Revera is an independent, GPL-3.0 music client for **Windows, Linux, Android, Android TV, and Wear OS** (originally forked from Orpheon; all original credits and GPL-3.0 notices are preserved).

Download releases from [revera.caruno.wtf](https://revera.caruno.wtf/carunodev/Revera/releases/latest) or report bugs in [Issues](https://github.com/caruno-git/Revera/issues).

[![Download latest](https://img.shields.io/badge/Revera-download_latest-blue)](https://revera.caruno.wtf/carunodev/Revera/releases/latest)
[![License: GPL-3.0](https://img.shields.io/github/license/caruno-git/Revera)](LICENSE)
[![Discord](https://img.shields.io/badge/Discord-join-5865F2?logo=discord&logoColor=white)](https://discord.gg/BkXrRARCMf)
[![Support](https://img.shields.io/badge/Support-Donate-F57507)](https://dalink.to/revera_spotify)

**A modular, multi-platform music player built with Kotlin, Jetpack Compose / Compose Multiplatform, and a Rust native audio core.** Supports Classic and Immersive Liquid Glass layouts, native local and streaming playback, synced word-by-word lyrics, AutoMix, Desktop Jam, internet radio, and sandboxed extensions.

<p align="center">
  <img src="docs/screenshots/banner.jpg" alt="Revera in its two looks: the Immersive home and player, the Classic player and an artist page" width="100%">
</p>

<p align="center">
  <a href="https://revera.caruno.wtf/carunodev/Revera/releases/latest"><b>Download Revera (Windows Setup / Linux Portable / Android ARM64, ARMv7 &amp; TV APKs)</b></a>
</p>

## Platforms and features

### Desktop (Windows & Linux)

- **Compose Multiplatform + Skiko UI**: Classic and Immersive Liquid Glass themes, optional Snowfall backdrop, responsive layouts, custom artwork LRU cache, and 70 languages.
- **Native Rust audio & decoding**: `audio-transport-rust` (`orpheon_audio.dll` / `liborpheon_audio.so`) provides native audio decoding, Librespot integration, DSP processing, and JNI accelerators with automatic pure-Kotlin fallback.
- **Playback sources**: Spotify (Direct / Librespot / Web CDP), YouTube Music, local audio files, Live Radio ([Radio Browser](https://www.radio-browser.info)), built-in extensions, and sandboxed third-party extensions.
- **Desktop Jam & Autoplay Fusion**: synchronized group playback via local WebSocket server and Spotify Social Connect / Cluster Observer (`DesktopJamCard`), plus multi-source Autoplay Fusion ranking and Spotify TV autoplay driver.
- **DSP & playback tools**: 10-band equalizer with AutoEQ presets, playback speed, crossfade, volume normalization, synced word-by-word lyrics with translation/romanization, Canvas playback, downloads/offline library, and Recap/Stats.
- **Native OS integration**: Windows SMTC (System Media Transport Controls), Linux MPRIS, system tray, native window chrome, and focus-aware keyboard shortcuts.

### Android, Android TV & Wear OS

- **Two visual layouts**: switch between Classic and Immersive (mesh backdrop, Liquid Glass / Haze sheets, adaptive cover sizing) in Settings -> Display.
- **Local library & offline playback**: play device audio files and manage offline libraries in `Download/Revera` (with backwards-compatible reading of legacy `Download/Orpheon` and `Music/Orpheon`), with embedded cover art and lyrics (FLAC, MP3 ID3, M4A, `.lrc` sidecars).
- **Audio & AutoMix**: dual-deck playback, beat-aligned AutoMix transitions (`:automix` + ONNX Beat This), 10-band equalizer with AutoEQ presets, pitch/reverb/spatial processors, playback speed (0.5x to 2x), skip silence, A-B loop, crossfade, sleep timer, and Stats for nerds.
- **Synced lyrics, video & podcasts**: word-by-word and line-by-line lyrics (TTML/LRC/YRC/KRC) with translation and romanization, Genius meanings, audio-aligned music videos (`AudioAlign`), SponsorBlock skipping, and Live Radio.
- **Multi-device & casting**: Android Auto, Android TV (with Night Blackout and remote shortcuts), Wear OS companion (`:wear`), Chromecast (CastV2), Spotify Connect / Sonos UPnP, and local QR setup transfer (`:pass`).
- **Sandboxed extensions**: 10 built-in extensions plus third-party JS scripts running in a sandboxed Rhino runtime with `SafeNet` SSRF protection and explicit per-action permission prompts.

## Get started

### Desktop (Windows & Linux)

1. Download `Revera-Setup-*-windows-x64.exe` (Windows) or `Revera-*-linux-x64-portable.tar.gz` (Linux) from [latest releases](https://revera.caruno.wtf/carunodev/Revera/releases/latest).
2. Run the Windows installer (per-user install, optional desktop shortcut, autostart, and audio file associations) or extract and launch the Linux portable bundle.
3. Sign in to Spotify or YouTube Music, or browse local audio files and Live Radio immediately.

### Android

1. Download the APK matching your device (`ARMv8` for 64-bit, `ARMv7` for 32-bit, `universal`, or `TV`) from [latest releases](https://revera.caruno.wtf/carunodev/Revera/releases/latest).
2. Configure your preferred audio sources, local folders, or extensions in Settings.
3. For Obtainium, add `https://revera.caruno.wtf/carunodev/Revera` with override source **Forgejo (Codeberg)**.

#### Android 8 builds

Android 8.0 (API 26) and later are supported on ARMv7 and ARM64 (`:wear` retains its own minimum SDK). On Android 8, AutoMix uses the device equalizer whose available bands and gain range depend on the device. On Android 8 and 9, saving visible downloads requires storage permission; private downloads work without it.

## Architecture

Revera is organized into 17 Gradle modules under `base/`, a Rust native library, and runtime-agnostic cloud backend packages under `tools/`:

| Module / Directory | Responsibility |
|---|---|
| `:app` | Android phone, tablet, Android Auto & Android TV application (`app.revera.dev`) |
| `:wear` | Wear OS standalone/companion application |
| `:desktop` | Compose Multiplatform Desktop UI (Windows & Linux), 70 locales, Skiko Liquid Glass |
| `:desktop-core` | Desktop audio engine, Librespot/CDP host, Desktop Jam, Autoplay Fusion, SMTC/MPRIS, downloads, lyrics, extensions |
| `:api`, `:api-web`, `:api-spotify`, `:api-ytmusic` | Account, catalog, listen-sync, Spotify bridge/GQL, and YouTube Music InnerTube clients |
| `:catalog` | Metadata provider chain + shared pure-JVM TTML/LRC lyrics parser, Radio Browser core, and `TimedLruCache` |
| `:automix` | Pure-Kotlin + Rust JNI (`RustDsp`) audio analysis, beat grids, and segue planning |
| `:engine`, `:engine-android` | Native streaming engine, Media3 DRM playback, and `RustAudioTransport` JNI bridge |
| `:host-android`, `:host-cdp` | Android WebView playback/session host and Desktop Chromium DevTools Protocol host |
| `:extensions`, `:extensions-cli` | Sandboxed JS extension runtime, `SafeNet` SSRF guard, shared hook dispatcher, and CLI runner |
| `:pass` | Local-network encrypted QR setup transfer |
| `base/audio-transport-rust` | Rust native core: HTTP audio transport, desktop decoder, Librespot, DSP/AutoMix, `AudioAlign`, `DashFlacRemux`, `SafeNet`, Windows chrome (22 JNI exports) |
| `tools/badge-core` + `badge-server` / `badge-firebase` / `yoto-worker` | Shared pure-ESM WebCrypto ECDSA P-256 (`v1` & `yoto-key-v1`), validation, and cloud backends |

## Screenshots

Two looks, switched in Settings -> Display.

**Immersive**

| Home | Player |
|:---:|:---:|
| <img src="docs/screenshots/immersive-home.jpg" width="200" alt="Immersive home"> | <img src="docs/screenshots/immersive-player.jpg" width="200" alt="Immersive player"> |

**Classic**

| Home | Player | Artist | Album |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/home.jpg" width="200" alt="Classic home"> | <img src="docs/screenshots/player.jpg" width="200" alt="Classic player"> | <img src="docs/screenshots/artist.jpg" width="200" alt="Artist"> | <img src="docs/screenshots/album.jpg" width="200" alt="Album"> |

## Building from source

Requirements: **JDK 17+** (JDK 21 toolchain for Compose Desktop / Android build tooling), **Android SDK** (`compileSdk 37`) for Android/Wear builds, **Rust** (optional, for rebuilding `audio-transport-rust`), and **Inno Setup 6** (`ISCC.exe`, optional, for Windows `.exe` installer packaging).

### Desktop (Windows & Linux)

```bash
cd base

# Run desktop app in development
./gradlew :desktop:run

# Run desktop unit & UI tests
./gradlew :desktop-core:test :desktop:test

# Build desktop app image (standard)
./gradlew :desktop:createDistributable

# Build keyless desktop app image (no access key gate)
./gradlew :desktop:createDistributable -PreveraKeyRequired=false -PreveraPandaService= -PappVersionName=2.0-beta.1-keyless
```

Package Windows installer with Inno Setup 6 (from `base/desktop/packaging`):

```powershell
iscc /DMyAppVersion=2.0-beta.1-keyless /DMyAppNumericVersion=2.0.0.0 /DDistDir=..\build\compose\binaries\main\app\Revera revera-setup.iss
```

Package Linux portable tarball:

```bash
python3 base/desktop/packaging/build-linux-portable.py
```

### Android & Wear OS

```bash
cd base
./gradlew :app:assembleDebug :wear:assembleDebug
./gradlew :app:testDebugUnitTest :wear:testDebugUnitTest
```

### Native Rust core & full verification

```bash
# Rebuild desktop or Android native libraries (base/audio-transport-rust)
python3 base/audio-transport-rust/build_desktop.py
python3 base/audio-transport-rust/build_android.py

# Compile-time SlopGuard + invariant gates + full library test suite (from base/)
./gradlew slopGuardAll :api:test :api-web:test :api-spotify:test :api-ytmusic:test :catalog:test :automix:test :engine:jvmTest :engine-android:testDebugUnitTest :host-android:testDebugUnitTest :host-cdp:test :extensions:test :extensions-cli:test :pass:test :desktop-core:test :desktop:test

# Cloud backend tests
node tools/badge-core/test.mjs
node tools/badge-server/test.mjs
```

## Support

Join the [Revera Discord](https://discord.gg/BkXrRARCMf). Bugs and requests: [Revera issues](https://github.com/caruno-git/Revera/issues).

If you want to support development and hosting costs, you can donate via [DALink](https://dalink.to/revera_spotify).

## Credits

### Contributors

- **carunodev** ([@caruno-git](https://github.com/caruno-git))
- **Komarov** ([@itkomarov](https://github.com/itkomarov))
- **Not-a-dude** ([@Not-a-dude](https://github.com/Not-a-dude))
- **DgM** ([@doggywatty](https://github.com/doggywatty))

### Third-party projects

- [BitChord](https://github.com/kushagrasinghx/BitChord) (GPL-3.0-or-later): Immersive look and equalizer.
- [Spotishit](https://github.com/obeliskbots/spotishit) (AGPL-3.0, architectural inspiration): clean-room GPL-3.0 implementations of Smart Cache (lock-free cache mirror, 4-tier intro prefetch, signal-based eviction, thermal guard, background budget, deferred streams, feed snapshots), standby player preloading, lossless FLAC/ALAC spectral verification, bit-perfect/offload policies, beat-reactive spectrum visualizer, STFT karaoke vocal suppression, encrypted LAN TV sync, LibriVox audiobook matching, play-count rules and vibe accents.
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0): media metadata and extraction.
- [Reorderable](https://github.com/Calvin-LL/Reorderable) (Apache-2.0): draggable queue rows.
- Lyrics: [LRCLIB](https://lrclib.net), LyricsPlus, lrc.red, Kugou, NetEase; song meanings: [Genius](https://genius.com).
- [Material Icons](https://github.com/google/material-design-icons) (Apache 2.0) and [Manrope](https://github.com/googlefonts/manrope) (SIL OFL 1.1).

Full notices: [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## License

GPL-3.0. All derivatives must preserve license notices and publish complete source under GPL-3.0.
