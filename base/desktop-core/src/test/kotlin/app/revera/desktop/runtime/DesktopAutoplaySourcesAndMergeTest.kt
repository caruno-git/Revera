/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.MediaKind
import app.myspoti.api.Uri
import app.myspoti.spotify.SpotifyApi
import app.myspoti.ytmusic.YtmAccount
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopSoundCloudAudioFallback
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopBrowserInfo
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.contracts.DesktopHomeShelf
import app.revera.desktop.contracts.DesktopLibraryStore
import app.revera.desktop.contracts.DesktopListenSyncSnapshot
import app.revera.desktop.contracts.DesktopLocalLibrarySnapshot
import app.revera.desktop.contracts.DesktopLocalTrack
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopPlaylistSummary
import app.revera.desktop.contracts.DesktopSearchSnapshot
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.FakePageHost
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.createTestHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopAutoplaySourcesAndMergeTest {

    private class StubAuthSession(
        spotify: SpotifyApi? = null,
        ytm: YtmAccount? = null,
    ) : DesktopAuthSession {
        override val state: StateFlow<DesktopAuthState> = MutableStateFlow(DesktopAuthState.SignedOut)
        override val accountMode: StateFlow<DesktopAccountMode> = MutableStateFlow(DesktopAccountMode.NONE)
        override val spotifyApi: StateFlow<SpotifyApi?> = MutableStateFlow(spotify)
        override val ytmAccount: StateFlow<YtmAccount?> = MutableStateFlow(ytm)
        override val listenSyncStatus: StateFlow<DesktopListenSyncSnapshot> = MutableStateFlow(DesktopListenSyncSnapshot())
        override val detectedBrowsers: StateFlow<List<DesktopBrowserInfo>> = MutableStateFlow(emptyList())
        override suspend fun discoverBrowsers(): List<DesktopBrowserInfo> = emptyList()
        override suspend fun signInSpotify(interactive: Boolean, freshLogin: Boolean): DesktopAuthState = DesktopAuthState.SignedOut
        override suspend fun signInYouTubeMusic(interactive: Boolean, freshLogin: Boolean): DesktopAuthState = DesktopAuthState.SignedOut
        override suspend fun useNoAccountMode(): DesktopAuthState = DesktopAuthState.SignedOut
        override suspend fun startPassQrReceive(deviceName: String): String = ""
        override suspend fun cancelPassQrReceive() = Unit
        override suspend fun reconnect(): DesktopAuthState = DesktopAuthState.SignedOut
        override suspend fun signOut() = Unit
        override fun close() = Unit
    }

    private class StubLibraryStore(
        localTracks: List<DesktopLocalTrack> = emptyList(),
    ) : DesktopLibraryStore {
        override val homeShelves: StateFlow<List<DesktopHomeShelf>> = MutableStateFlow(emptyList())
        override val homeLoading: StateFlow<Boolean> = MutableStateFlow(false)
        override val homeError: StateFlow<String?> = MutableStateFlow(null)
        override val playlists: StateFlow<List<DesktopPlaylistSummary>> = MutableStateFlow(emptyList())
        override val likedTracks: StateFlow<List<DesktopAudioTrack>> = MutableStateFlow(emptyList())
        override val savedAlbums: StateFlow<List<DesktopMediaItem>> = MutableStateFlow(emptyList())
        override val savedArtists: StateFlow<List<DesktopMediaItem>> = MutableStateFlow(emptyList())
        override val savedPodcasts: StateFlow<List<DesktopMediaItem>> = MutableStateFlow(emptyList())
        override val libraryLoading: StateFlow<Boolean> = MutableStateFlow(false)
        override val searchState: StateFlow<DesktopSearchSnapshot> = MutableStateFlow(DesktopSearchSnapshot())
        override val localLibrary: StateFlow<DesktopLocalLibrarySnapshot> =
            MutableStateFlow(DesktopLocalLibrarySnapshot(tracks = localTracks))
        override suspend fun refreshHome(force: Boolean) = Unit
        override suspend fun refreshLibrary(force: Boolean) = Unit
        override suspend fun search(query: String) = Unit
        override suspend fun loadContext(uri: Uri): DesktopContextPage = DesktopContextPage(uri, MediaKind.UNKNOWN, uri)
        override suspend fun toggleLike(track: DesktopAudioTrack): Boolean = false
        override suspend fun isLiked(uri: Uri): Boolean = false
        override suspend fun togglePinPlaylist(uri: Uri) = Unit
        override suspend fun scanLocalFolders() = Unit
        override suspend fun addLocalFolder(path: String) = Unit
        override suspend fun removeLocalFolder(path: String) = Unit
    }

    private fun spTrack(id: String, title: String, artist: String, durationMs: Long = 180_000L): DesktopAudioTrack =
        DesktopAudioTrack(
            id = id, uri = "spotify:track:$id", title = title, artist = artist,
            artists = listOf(artist), album = "Album $id", durationMs = durationMs,
            source = DesktopTrackSource.SPOTIFY_WEB,
        )

    @Test
    fun parseRadioApolloJsonReadsLiveCamelCaseRelatedArtistNames() {
        val livePayload = """
            {
              "tracks": [
                {
                  "uri": "spotify:track:7ouMYWpwJ422jRcDASZB7P",
                  "metadata": {
                    "title": "Knights of Cydonia",
                    "artist_name": "Muse",
                    "image_url": "spotify:image:ab67616d0000b273a1b2c3d4"
                  }
                }
              ],
              "related_artists": [
                {"artistName": "Radiohead", "imageUri": "", "artistUri": "spotify:artist:4Z8W4fKeB5YxbusRsdQVPb"},
                {"artistName": "Royal Blood", "imageUri": "", "artistUri": "spotify:artist:2S5hlvw4CMtMGswFtfdK15"}
              ]
            }
        """.trimIndent()
        val parsed = DesktopAutoplaySpotifySources.parseRadioApolloJson(Json.parseToJsonElement(livePayload))
        assertEquals(1, parsed.tracks.size)
        assertEquals(setOf("radiohead", "royal blood"), parsed.relatedArtistNames)
    }

    @Test
    fun signedInYtmWatchNextRawJsonRejectsUgcAndDemotesOmvBelowAtv() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = createTestHttpClient()
        val logger = RecordingDesktopLogger()
        val pageHost = FakePageHost("SAPISID=test_sapisid_cookie")
        val ytmAccount = YtmAccount(pageHost, pageHost, http, scope)
        assertTrue(ytmAccount.refreshSignIn())

        val rawNextAnswer = Json.parseToJsonElement(
            """
            {
              "contents": {
                "playlistPanelRenderer": {
                  "contents": [
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "seedvid1111",
                        "title": {"runs": [{"text": "Seed Song"}]},
                        "longBylineText": {"runs": [{"text": "Seed Artist"}]},
                        "lengthText": {"runs": [{"text": "3:00"}]},
                        "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_ATV"}}}}
                      }
                    },
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "ugcvid22222",
                        "title": {"runs": [{"text": "Fan Reupload"}]},
                        "longBylineText": {"runs": [{"text": "Random Uploader"}]},
                        "lengthText": {"runs": [{"text": "3:10"}]},
                        "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_UGC"}}}}
                      }
                    },
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "omvvid33333",
                        "title": {"runs": [{"text": "Music Video Track"}]},
                        "longBylineText": {"runs": [{"text": "Artist OMV"}]},
                        "lengthText": {"runs": [{"text": "3:15"}]},
                        "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_OMV"}}}}
                      }
                    },
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "atvvid44444",
                        "title": {"runs": [{"text": "Official Art Track"}]},
                        "longBylineText": {"runs": [{"text": "Artist ATV"}]},
                        "lengthText": {"runs": [{"text": "3:20"}]},
                        "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_ATV"}}}}
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        try {
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = http,
                logger = logger,
                losslessResolver = null,
                soundCloudFallback = DesktopSoundCloudAudioFallback(http, logger, clientIdOverride = "testClientId1234567890", apiBaseUrl = "https://invalid.local"),
            )
            val recommender = DesktopAutoplayRecommender(
                auth = StubAuthSession(spotify = null, ytm = ytmAccount),
                library = StubLibraryStore(),
                builtinAudioResolver = resolver,
                httpClient = http,
                logger = logger,
                signedInYtmNextFetcher = { _, _ -> rawNextAnswer },
            )
            val seed = DesktopAudioTrack(
                id = "seedvid1111", uri = "ytmusic:track:seedvid1111",
                title = "Seed Song", artist = "Seed Artist", durationMs = 180_000L,
                source = DesktopTrackSource.YTMUSIC,
            )

            val recs = recommender.recommendBatch(seedTrack = seed, limit = 5, requireSpotifyUris = false)
            assertEquals(listOf("atvvid44444", "omvvid33333"), recs.map { it.id })
            assertFalse(recs.any { it.id == "ugcvid22222" }, "Signed-in YTM must hard-reject MUSIC_VIDEO_TYPE_UGC")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun recommendBatchWithRequireSpotifyUrisNeverLeaksNonSpotifyWhenSpotifyIsNull() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = createTestHttpClient()
        val logger = RecordingDesktopLogger()
        val pageHost = FakePageHost("SAPISID=test_sapisid_cookie")
        val ytmAccount = YtmAccount(pageHost, pageHost, http, scope)
        assertTrue(ytmAccount.refreshSignIn())

        val rawNextAnswer = Json.parseToJsonElement(
            """
            {
              "contents": {
                "playlistPanelRenderer": {
                  "contents": [
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "atvvid99999",
                        "title": {"runs": [{"text": "YTM Only Track"}]},
                        "longBylineText": {"runs": [{"text": "Artist YTM"}]},
                        "lengthText": {"runs": [{"text": "3:20"}]},
                        "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_ATV"}}}}
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        try {
            val resolver = DesktopBuiltinAudioResolver(
                httpClient = http,
                logger = logger,
                losslessResolver = null,
                soundCloudFallback = DesktopSoundCloudAudioFallback(http, logger, clientIdOverride = "testClientId1234567890", apiBaseUrl = "https://invalid.local"),
            )
            val localTrack = DesktopLocalTrack("loc1", "/tmp/a.mp3", "Local Track", "Local Artist", "Local Album", durationMs = 190_000L)
            val recommender = DesktopAutoplayRecommender(
                auth = StubAuthSession(spotify = null, ytm = ytmAccount),
                library = StubLibraryStore(localTracks = listOf(localTrack)),
                builtinAudioResolver = resolver,
                httpClient = http,
                logger = logger,
                signedInYtmNextFetcher = { _, _ -> rawNextAnswer },
            )
            val seed = DesktopAudioTrack(
                id = "seedvid1111", uri = "ytmusic:track:seedvid1111",
                title = "Seed Song", artist = "Seed Artist", durationMs = 180_000L,
                source = DesktopTrackSource.YTMUSIC,
            )

            val tvRecs = recommender.recommendBatch(seedTrack = seed, limit = 5, requireSpotifyUris = true)
            assertTrue(tvRecs.all { it.uri.startsWith("spotify:track:") }, "Must never leak YTM/local URIs when requireSpotifyUris=true")
            assertTrue(tvRecs.isEmpty(), "When spotify==null and only YTM/local candidates exist, must return empty list")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun mergeContextAnchorsIfActiveEnrichesAnchorsWithoutWipingTelemetryOrPenalties() {
        var now = 1_000L
        val session = DesktopAutoplaySessionState(clockMs = { now })
        val t1 = spTrack("a111111111111111111111", "Track One", "Artist One")
        val t2 = spTrack("a222222222222222222222", "Track Two", "Artist Two")
        val t3 = spTrack("a333333333333333333333", "Track Three", "Artist Three")
        val t4 = spTrack("a444444444444444444444", "Track Four", "Artist Four")
        val skipped = spTrack("s111111111111111111111", "Bad Track", "Skip Artist")

        session.resetForContext("spotify:playlist:pl123", listOf(t1), currentIndex = 0)
        session.recordFastSkip(skipped, activeListenMs = 3_000L)
        assertEquals(2.0, session.artistSkipPenalty("Skip Artist"), 0.001)

        // Accumulate 15s of active listen time on t1 before full playlist finishes hydrating.
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = t1, isPlaying = true, positionMs = 0L, durationMs = 180_000L))
        now += 15_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = t1, isPlaying = true, positionMs = 15_000L, durationMs = 180_000L))

        // Non-destructive anchor merge for the same active context (also tests legacy spotify:user:*:playlist:* canonicalization).
        session.mergeContextAnchorsIfActive("spotify:user:tester:playlist:pl123", listOf(t1, t2, t3, t4), currentIndex = 0)

        // Penalty and previous exclusions must remain intact.
        assertEquals(2.0, session.artistSkipPenalty("Skip Artist"), 0.001)
        val keysAfterMerge = session.excludeKeysSnapshot()
        assertTrue("u:spotify:track:${skipped.id}" in keysAfterMerge, "Prior skipped track must remain excluded")
        assertTrue("u:spotify:track:${t4.id}" in keysAfterMerge, "Newly merged playlist tracks must be excluded")

        // Continuing active playback for 11s (15s + 11s = 26s >= 25s) must complete t1 cleanly without losing prior 15s!
        now += 11_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = t1, isPlaying = true, positionMs = 26_000L, durationMs = 180_000L))
        assertTrue(session.artistSkipPenalty("Skip Artist") < 2.0, "Completed listen after 15s+11s must trigger 0.85x penalty decay")

        val seeds = session.selectSlidingSeeds(t1, listOf(t1, t2, t3, t4), maxSeeds = 4)
        assertEquals(4, seeds.size)
        assertTrue(seeds.any { it.id == t2.id || it.id == t3.id || it.id == t4.id }, "Enriched anchors must participate in sliding seeds")

        // Switching to a different context resets cleanly.
        session.mergeContextAnchorsIfActive("spotify:playlist:other999", listOf(t4), currentIndex = 0)
        assertEquals("spotify:playlist:other999", session.activeContextUri())
        assertEquals(0.0, session.artistSkipPenalty("Skip Artist"), 0.001)
    }
}
