# Reset playback when switching music accounts

## Observed failure

On beta 3, Android's media session and the app's saved track stayed on A Stranger I Remain at 145706 ms while the native Spotify engine advanced to Dracula and What I've Done in spotify:collection:tracks. The selected music account was YouTube Music. SongPlayer intentionally ignores Spotify state while YTM is selected, but changing the account did not stop ordinary native Spotify playback.

## Resulting behavior

Changing the music account now stops YTM playback, local audio/Cast and native Spotify, cancels pending app transport/routing work and clears the mixed queue, current song, saved playback session, repeat/shuffle state, notification and car queue. The native-player preference and downloaded files are preserved. Cleanup of the old native engine completes before a new native engine is started; local native audio is released immediately.

Spotify's page playback is paused when it was local, and its displayed state/queue stay empty despite late page or engine events and refreshes. An explicit new play releases this hold. A remote Spotify Connect device is not sent the local page pause. A provider switch to the already-selected provider remains a no-op.

## Validation

All 308 Spotify API tests passed, including three regressions covering reset with late page/native/queue events, refresh after reset, and explicit playback after reset. Android debug Kotlin compilation passed. Device testing and APK verification are recorded separately under /mnt/secssd/revera-account-reset/.

Raw device captures remain outside the repository at /mnt/secssd/revera-beta3-track-transition/.
