# Revera

Revera is an independent GPL-3.0 community fork of Orpheon. Original credits and licensing notices are preserved.

Download releases from [revera.caruno.wtf](https://revera.caruno.wtf/carunodev/Revera/releases/latest) or report bugs in [Issues](https://github.com/caruno-git/Revera/issues).

[![Download latest](https://img.shields.io/badge/Revera-download_latest-blue)](https://revera.caruno.wtf/carunodev/Revera/releases/latest)
[![License: GPL-3.0](https://img.shields.io/github/license/caruno-git/Revera)](LICENSE)
[![Discord](https://img.shields.io/badge/Discord-join-5865F2?logo=discord&logoColor=white)](https://discord.gg/BkXrRARCMf)
[![Support](https://img.shields.io/badge/Support-Donate-F57507)](https://dalink.to/revera_spotify)

**A modular music player for Android, Android TV, and Wear OS.** Features Classic and Immersive UI layouts, local audio playback, synced word-by-word lyrics, internet radio, and sandboxed third-party extensions.

<p align="center">
  <img src="docs/screenshots/banner.jpg" alt="Revera in its two looks: the Immersive home and player, the Classic player and an artist page" width="100%">
</p>

<p align="center">
  <a href="https://revera.caruno.wtf/carunodev/Revera/releases/latest"><b>Download Revera (ARM64 / ARMv7 / TV APKs)</b></a>
</p>

## Features

- **Two visual layouts**: switch between Classic and Immersive (mesh backdrop, glass sheets, adaptive cover sizing) in Settings, Display.
- **Local library and offline playback**: play local device audio files and manage offline libraries stored in `Download/Revera`.
- **Playback tools**: 10-band equalizer with presets, playback speed (0.5x to 2x), skip silence, A-B loop, crossfade, sleep timer, and Stats for nerds.
- **Synced lyrics and meanings**: word-by-word and line-by-line lyrics with translation and romanization, plus song meanings from Genius.
- **Live Radio**: optional internet radio powered by [Radio Browser](https://www.radio-browser.info) (HTTPS streams only, favorites saved locally).
- **Sandboxed extensions**: optional third-party scripts for additional lyrics, metadata, or audio providers with explicit per-action permission prompts.
- **Multi-device support**: Android Auto, Android TV (with Night Blackout and remote shortcuts), Wear OS companion, and 69 languages.

## Android 8 builds

The `main` branch supports Android 8.0 (API 26) and later on ARMv7 and ARM64. From `base/`, run `./gradlew :app:assembleDebug` and install the matching APK from `app/build/outputs/apk/debug/`. The Wear OS companion retains its own minimum SDK.

On Android 8, AutoMix uses the device equalizer. Its available bands and gain range depend on the phone. On Android 8 and 9, saving visible downloads requires storage permission. Private downloads work without it.

## Get started

1. Download the APK matching your device (`ARMv8` for 64-bit, `ARMv7` for 32-bit, or `universal` / `TV`) from [latest releases](https://revera.caruno.wtf/carunodev/Revera/releases/latest) (Android 10 or later).
2. Configure your preferred audio sources, local folders, or extensions in Settings.
3. For Obtainium, add `https://revera.caruno.wtf/carunodev/Revera` with override source **Forgejo (Codeberg)**.

## Screenshots

Two looks, switched in Settings, Display.

**Immersive**

| Home | Player |
|:---:|:---:|
| <img src="docs/screenshots/immersive-home.jpg" width="200" alt="Immersive home"> | <img src="docs/screenshots/immersive-player.jpg" width="200" alt="Immersive player"> |

**Classic**

| Home | Player | Artist | Album |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/home.jpg" width="200" alt="Classic home"> | <img src="docs/screenshots/player.jpg" width="200" alt="Classic player"> | <img src="docs/screenshots/artist.jpg" width="200" alt="Artist"> | <img src="docs/screenshots/album.jpg" width="200" alt="Album"> |

## Building from source

Requirements: JDK 17+ and Android SDK (`compileSdk 37`).

```bash
cd base
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

## Support

Join the [Revera Discord](https://discord.gg/BkXrRARCMf). Bugs and requests: [Revera issues](https://github.com/caruno-git/Revera/issues).

If you want to support development and hosting costs, you can donate via [DALink](https://dalink.to/revera_spotify).

## Credits

### Contributors

- **carunodev** ([@caruno-git](https://github.com/caruno-git))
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
