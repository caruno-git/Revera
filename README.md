# Revera

Revera is an independent community fork of Orpheon / Myspoti. Original credits and GPL-3.0 licensing are preserved.

This is the **caruno-git fork** of [kota-zo/Orpheon](https://github.com/kota-zo/Orpheon), formerly Myspoti. Original authorship and GPL-3.0 notices are retained.

Download this fork from [our releases](https://revera.caruno.wtf/carunodev/Revera/releases/latest). Report fork-specific bugs in [our issues](https://github.com/caruno-git/Revera/issues).

[![Download latest](https://img.shields.io/badge/Revera-download_latest-blue)](https://revera.caruno.wtf/carunodev/Revera/releases/latest)
[![License: GPL-3.0](https://img.shields.io/github/license/caruno-git/Revera)](LICENSE)
[![Discord](https://img.shields.io/badge/Discord-join-5865F2?logo=discord&logoColor=white)](https://discord.gg/BkXrRARCMf)

**A music player for Android, Android TV and Wear OS.** Use Spotify, or choose YouTube Music in the Android app for its Home, library and web playback. Offline downloads come from extensions you install; service-specific features depend on the selected account.

<p align="center">
  <img src="docs/screenshots/banner.jpg" alt="Revera in its two looks: the Immersive home and player, the Classic player and an artist page" width="100%">
</p>

<p align="center">
  <a href="https://revera.caruno.wtf/carunodev/Revera/releases/latest"><b>⬇ Download this fork — ARM64 (ARMv8) &amp; 32-bit (ARMv7) APKs</b></a>
</p>

<p align="center"><sub>The Immersive look comes from <a href="https://github.com/kushagrasinghx/BitChord">BitChord</a>: see <a href="#bitchord">Credits</a>.</sub></p>


## Why Revera

### ⬇️ Offline downloads, through extensions
Revera has no download source of its own. Install a **download-source extension** (Settings, Extensions) and you can download a song, an album, a playlist or all your Liked Songs, and listen with no connection: on the plane, in the metro, with no data. The extension decides where the files come from and in which formats (FLAC, M4A or MP3); Revera keeps them encrypted on your phone, refuses a file that is not the song's length, and keeps downloaded playlists in step: songs you add on Spotify download by themselves.

### ✨ And everything you expect from Spotify, and more
Your home, search, library, playlists, podcasts, Spotify Connect and Android Auto, plus **word-by-word lyrics** and **song meanings from Genius**.

## What is it?

Revera is an Android music app that you install yourself. Spotify accounts sign in on Spotify's own login page; YouTube Music uses Google's own page. The sections below describe Spotify features unless YouTube Music is named explicitly. A free Spotify account is enough.

For Spotify account playback, the official Spotify Web Player plays the music, hidden inside the app, with your phone's DRM. Revera draws its own screens on top and drives it. Your plays are reported to Spotify exactly as in a browser: they count for the artists, in your history and in your Wrapped.

## YouTube Music

Choose **Settings → Accounts → Music account → YouTube Music** and sign in on Google's own page. Home and Your Library then use that account: compact shelves, speed dial and pins, liked music, albums and playlists. Likes, dislikes and playlist changes are sent to YouTube Music. Switching the music account does not copy likes or playlists between services.

Tracks stream through YouTube Music's web player inside Revera. The native queue, transport controls and lyrics follow its playback; the page stays active while music plays in the background. To keep music playing after removing Revera from recent apps, enable **Continue playing after closing the app** in Playback settings.

With **Autoplay** on, single tracks and downloaded YTM songs can load similar tracks when online. **Continue after playlist** is a separate Playback switch, off by default. Recommendations stay outside the playlist itself; the playlist ends at its own last entry. YTM queue filters use the service's own recommendations.

A download-source extension can also download YTM tracks, albums and playlists. Existing sources may find a matching recording on Spotify before looking for a file; availability depends on the extension and the recording. The download keeps the original YTM identity and plays locally, including after a restart. Similar tracks after a download need an internet connection. Streaming does not automatically save a complete offline copy of every track.

## Get started

1. Download the APK matching your device (`ARMv8` for 64-bit, `ARMv7` for 32-bit, or `universal` / `TV`) from [this fork’s latest release](https://revera.caruno.wtf/carunodev/Revera/releases/latest) and open it (Android 10 or later). Android asks once to allow installs from your browser or file manager.
2. Choose your music account and sign in: Spotify, or YouTube Music for its Android Home, library and playback.
3. Pick the sound quality, allow what you want (notifications, Bluetooth, local files…), and you are in.

For this fork, download updates from [our releases](https://revera.caruno.wtf/carunodev/Revera/releases/latest) or check for updates directly inside Settings.

This fork publishes **ARM64 (`ARMv8`)**, **32-bit (`ARMv7`)**, **universal**, and **Android TV (`TV`)** APKs.

For Obtainium, open **Add app** and enter `https://revera.caruno.wtf/carunodev/Revera`. Under **Override source**, select **Forgejo (Codeberg)**, then pick `ARMv8` (64-bit) or `ARMv7` (32-bit). If you previously added Revera from GitHub, replace that source in Obtainium; you do not need to uninstall Revera.

## What you get

**Listening**
- Spotify Home, search, Browse, New releases, Your Library with folders, artist, album, playlist and profile pages; or YouTube Music Home, library, search, albums and playlists when it is selected.
- Pick any song: shuffle (Spotify's, or Revera's own that plays every song once before any repeats), Smart Shuffle, the queue (drag to reorder), repeat (all, the song for good, the song once), crossfade, sleep timer.
- For extension, downloaded and device songs: a 10-band **equalizer** with presets, playback speed and skip silence; **Stats for nerds** shows the codec, sample rate, bit depth, bitrate and output of what plays.
- Podcasts and audiobooks, with their own player (speed, ±15 s, mark as played).
- Spotify Connect, Jam, Bluetooth with your headphones' name, lock screen, notification, widget and Android Auto.

**Lyrics**
- Synced lyrics, word by word when a source has the timing (or line by line, your choice in Settings), with translation.
- **Song meanings from Genius**: a light bulb for the story of the song, and a long press on an underlined line for its explanation, translated into your language.

**Your playlists**
- Create, edit (name, description, cover), sort, make public, private or collaborative.
- **Add songs** from a Spotify search inside the playlist, with suggestions.
- **Collaborative playlists**: invite friends with a link, see who is in, and who added each song.
- Share any song, album, artist or playlist as a **Spotify Code** (scannable in the Spotify app) or a link.

**Offline**
- With a download-source extension installed: download songs, albums, playlists and Liked Songs, in the formats the extension offers (or re-encoded to small AAC on the phone).
- Private downloads are encrypted and stay in Revera; the visible-files setting saves files in Download/Revera. Downloaded lists can stay in step with the selected service, including YTM playlists.
- Your local audio files too.

**Extensions**
- Scripts written by other people, in a sandbox: lyrics from other sources, where a song's audio or download comes from, Home sections, menu entries, tools that use your Spotify account.
- Installing shows what an extension will do (each action with its author's reason, the critical ones marked) and asks for one tick: you install it on your own responsibility. An extension gets every action it lists, or is not installed; an update that asks for more waits for your OK and shows only what changes.
- For Spotify tracks, an audio-source extension can play a recording in the local player, falling back to Spotify when it has nothing. YTM account streams use its web player; downloaded YTM files use the local player.
- An extension can bring its own settings to Settings, Playback or Downloads (its quality, per network if it likes): the first source of the order shows its own, and an extension above Spotify replaces Spotify's quality settings there.
- New to extensions? [The user guide](docs/extensions/GUIDE.md): the kinds, installing one, the order of the sources, and what to do when one does not work (Android Auto and Android TV too).
- For authors: [the extensions API](docs/extensions/API.md), and a desktop runner to test without a phone.

**And also**
- Your recap: your top songs, artists and albums, kept on your phone.
- **Live Radio**, off until you turn it on (Settings, Playback): internet radio from the free [Radio Browser](https://www.radio-browser.info) directory, https streams only, favorites kept on your phone. Searches go to Radio Browser, and each station's logo and stream come from that station's own server.
- 69 languages and regional variants, following the phone or picked by hand.
- Data saver, battery saver, AMOLED black, accent colour.
- Immersive cover sizing: a slider for the regular cover size, followed by a separate **Full-screen cover art** switch. The regular slider stops at 45% of the former square-to-full-screen range and keeps its value when full screen is turned on.

## New since 1.1

Version 2.0 is a new app, rebuilt from the ground up.

- 🚀 **A new engine**: faster screens, quicker skips, and playback that recovers by itself when Spotify's player stumbles.
- 🎧 **Downloads through extensions** instead of built-in YouTube audio, encrypted on your phone.
- 🎤 **Word-by-word lyrics**, from more sources, with **Genius song meanings**.
- 👥 **Collaborative playlists**, an **Add songs** screen, and full playlist editing.
- 🔀 **Smart Shuffle**, a draggable queue, crossfade.
- 🎙️ **Podcasts and audiobooks** are back, with their own player and downloads.
- 📷 **Spotify Codes** to share, and profiles, Recents, Browse and New releases.
- 🌍 **Four new languages**, in-app updates and a diagnostic report you can send in one tap.

Every change is in the [changelog](CHANGELOG.md).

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

## Questions

**Is it safe for my account?** Revera uses the services' own sign-in pages and web players. Spotify Connect ad muting and a YTM player-response ad filter are included; the YTM filter's sources and licenses are listed in THIRD_PARTY_NOTICES.md. Ad filtering may conflict with service terms; see the disclaimer below.

**"Spotify refused to play this"?** Some new or free accounts get refused by Spotify. Settings → **Export a diagnostic report** and attach it to an [issue](https://github.com/caruno-git/Revera/issues): it holds the app's recent log (what Spotify answered) and your phone's model, never your password or your login tokens.

**Do downloads count in my Wrapped?** They always count in Revera's own recap. A downloaded song plays only from the phone: it is not played on Spotify and nothing is reported. Streamed songs count as usual.

**What leaves my phone?** Account streams and account actions go to the selected service (Spotify or YouTube Music); matching a YTM download to Spotify may also query its catalogue. Lyrics are looked up on lyrics sites, song meanings on Genius, translations on Google Translate, and downloads on the hosts your download-source extension names (shown before you install it). Live Radio, once turned on, searches [Radio Browser](https://www.radio-browser.info) and loads each station's logo and stream from that station's own server. Nothing is sent to the developer.

## Not included

- No DRM circumvention, and no Spotify audio download: offline songs come from the download-source extension you install, and a song it has no file for is marked unavailable. Revera ships no download source of its own.
- No ad is ever marked as heard.

## Disclaimer

Blocking ads goes against Spotify's Terms of Use, and Spotify may suspend accounts that do it. Use this app at your own risk. If you can, support artists with Premium or by buying their music.

Not affiliated with or endorsed by Spotify. Spotify is a trademark of Spotify AB.

## Support

Join the [Revera Discord](https://discord.gg/BkXrRARCMf). Bugs and requests: [Revera issues](https://github.com/caruno-git/Revera/issues).

## For developers

The Android project is in `base/`. Its main account and UI modules include:

- **`:api`** is the contract the UI talks to: plain Kotlin models and interfaces (player, search, catalog, library, playlists, home, podcasts, users, lyrics, devices, Jam).
- **`:api-spotify`** implements it on Spotify's Web Player. Playback stays in the official player, in a hidden WebView (`:host-android`), driven by a small bridge script. Catalog, search and library calls go straight to Spotify's servers. When Spotify ships a new Web Player, the app reads its new operation list by itself.
- **`:api-web`** supplies the shared page bridge and playback state. **`:api-ytmusic`** implements YTM account reads, mutations, Home and recommendations, plus the bundled web-player bridge and document-start ad filter.
- **`:host-android`** hosts the account WebViews, plus the playback service (media session, notification, Android Auto browsing) and the app's Android-only pieces (logbook, covers).
- **`:host-cdp`** runs the same API on desktop Chrome, so the whole API is tested against the real Web Player without a phone.
- **`:extensions`** is the sandbox third-party scripts run in (manifest, permissions, catalogue), plain JVM: an extension runs the same on a desktop. **`:extensions-cli`** is that desktop runner.
- **`:app`** is the Compose UI, in its Classic and Immersive looks.

More: [`base/api-spotify/README.md`](base/api-spotify/README.md) and [`docs/api`](docs/api).

Requirements: JDK 17+ and the Android SDK (compileSdk 37).

```bash
cd base
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

To collect the ARMv8, ARMv7, universal and TV debug APKs, run `./gradlew :app:collectDebugApks`
without `-Pabis`. Outputs are in `base/app/build/debug-apks/`. Debug versions append the current
Git commit automatically (`1.1.0-beta.2+<hash>`); `-PappVersionName` and `-PappVersionCode`
override the base version and code. With the canonical keys and `lineage.bin` in `base/keystore/`,
the app's debug assembly applies the same Android Debug → Caruno rotation as release assembly.

Live API tests (desktop Chrome with a signed-in Web Player):

```bash
google-chrome --user-data-dir="$HOME/.myspoti-chrome" --remote-debugging-port=9222
./gradlew :host-cdp:test -Pcdp=http://localhost:9222
```

Every push builds and tests on GitHub Actions. A `vX.Y.Z` tag publishes a stable APK in Releases and a `vX.Y.Z-beta.N` tag a beta one (a prerelease, `tools/check_tag.py` checks the number).

## Credits

### Contributors

- **carunodev** ([@caruno-git](https://github.com/caruno-git))
- **Not-a-dude** ([@Not-a-dude](https://github.com/Not-a-dude))
- **DgM** ([@doggywatty](https://github.com/doggywatty))

### BitChord

Orpheon owes a lot to [BitChord](https://github.com/kushagrasinghx/BitChord) by kushagrasinghx and its contributors (GPL-3.0-or-later), in code:
- **The Immersive look** is ported from it: the player and its mesh backdrop, the swept word-by-word lyrics, the queue panel, the glass tab bar, the top bars, the sheets, the motion and the Home, Search, Library, artist, album, playlist, profile and podcast pages.
- **The equalizer** of the songs the app plays itself: its filters and the way a change glides.

Every file taken from BitChord keeps its GPL-3.0-or-later header and names the BitChord file it comes from; the full list is in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md#bitchord--gpl-30-or-later). Thank you, BitChord.

### Others

- UI derived from [Spotui](https://github.com/Spotui/Spotui) / [Metrolist](https://github.com/MetrolistGroup/Metrolist) (GPL-3.0); Spotui also gave the DASH-to-FLAC remux.
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0): music videos.
- [Reorderable](https://github.com/Calvin-LL/Reorderable) (Apache-2.0): dragging the rows of the queue.
- Lyrics: [LRCLIB](https://lrclib.net), LyricsPlus, lrc.red, Kugou and NetEase; song meanings: [Genius](https://genius.com).
- [Material Icons](https://github.com/google/material-design-icons) (Apache 2.0) and the [Manrope](https://github.com/googlefonts/manrope) font (SIL OFL 1.1, see `base/licenses/`).

Full notices: [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## License

GPL-3.0. If you reuse this code, you must credit Myspoti (https://github.com/kota-zo/myspoti), Orpheon and Revera, keep the license notices and
publish your complete source under GPL-3.0. Closed-source or uncredited copies are
violations and will be reported to the hosting platform (DMCA takedown). See also
[`AGENTS.md`](AGENTS.md).
