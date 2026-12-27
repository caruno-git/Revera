/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.extensions.TrackInfo
import app.revera.desktop.audio.DesktopSoundCloudAudioFallback
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.RecordingDesktopLogger
import app.revera.desktop.host.createTestHttpClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class DesktopAutoplayFusionAndSessionTest {

    private fun spTrack(
        id: String,
        title: String,
        artist: String,
        album: String = "Album $id",
        durationMs: Long = 180_000L,
        isrc: String? = null,
    ): DesktopAudioTrack = DesktopAudioTrack(
        id = id,
        uri = "spotify:track:$id",
        title = title,
        artist = artist,
        artists = artist.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        album = album,
        durationMs = durationMs,
        source = DesktopTrackSource.SPOTIFY_WEB,
        isrc = isrc,
    )

    @Test
    fun slidingSeedWindowBalancesOriginalAnchorsAndCompletedListensAndExcludesFastSkips() {
        var now = 1_000L
        val session = DesktopAutoplaySessionState(clockMs = { now })

        val a1 = spTrack("a111111111111111111111", "Anchor One", "Artist A1")
        val a2 = spTrack("a222222222222222222222", "Anchor Two", "Artist A2")
        val a3 = spTrack("a333333333333333333333", "Anchor Three", "Artist A3")
        val a4 = spTrack("a444444444444444444444", "Anchor Four", "Artist A4")
        val anchors = listOf(a1, a2, a3, a4)
        session.resetForContext("spotify:playlist:test1", anchors, currentIndex = 0)

        // Before any completed listens, all 4 slots come from original anchors.
        val initialSeeds = session.selectSlidingSeeds(a1, anchors, maxSeeds = 4)
        assertEquals(4, initialSeeds.size)
        assertEquals(anchors.map { it.id }.toSet(), initialSeeds.map { it.id }.toSet())

        // Fast-skipped track (< 20s active listen, with a fake seek jump to 120s) must NEVER enter recent completed.
        val skipped = spTrack("s111111111111111111111", "Skipped Song", "Skip Artist")
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = skipped, isPlaying = true, positionMs = 0L, durationMs = 180_000L))
        now += 4_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = skipped, isPlaying = true, positionMs = 4_000L, durationMs = 180_000L))
        // Seek jump of +110s in 200ms wall time must be ignored.
        now += 200L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = skipped, isPlaying = true, positionMs = 114_000L, durationMs = 180_000L))
        session.onManualSkip(DesktopPlaybackState(currentTrack = skipped, isPlaying = true, positionMs = 114_000L, durationMs = 180_000L))
        assertTrue(session.artistSkipPenalty("Skip Artist") >= 2.0)

        // Completed listen #1 via real active playback >= 25s (excluding 60s pause gap).
        val c1 = spTrack("c111111111111111111111", "Completed One", "Recent Artist 1")
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = c1, isPlaying = true, positionMs = 0L, durationMs = 180_000L))
        now += 15_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = c1, isPlaying = true, positionMs = 15_000L, durationMs = 180_000L))
        // Pause for 60s -> must NOT count toward active listen time.
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = c1, isPlaying = false, positionMs = 15_000L, durationMs = 180_000L))
        now += 60_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = c1, isPlaying = true, positionMs = 15_000L, durationMs = 180_000L))
        now += 12_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = c1, isPlaying = true, positionMs = 27_000L, durationMs = 180_000L))

        // Completed listen #2: short 40s track completed at 20s (>= 50%).
        val c2 = spTrack("c222222222222222222222", "Short Interlude", "Recent Artist 2", durationMs = 40_000L)
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = c2, isPlaying = true, positionMs = 0L, durationMs = 40_000L))
        now += 20_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = c2, isPlaying = true, positionMs = 20_000L, durationMs = 40_000L))

        val sliding = session.selectSlidingSeeds(c2, anchors + listOf(skipped, c1, c2), maxSeeds = 4)
        assertEquals(4, sliding.size)
        val anchorIds = anchors.map { it.id }.toSet()
        val pickedAnchorCount = sliding.count { it.id in anchorIds }
        assertEquals(2, pickedAnchorCount, "Must balance 50% original anchors (2 of 4)")
        assertTrue(sliding.any { it.id == c1.id }, "Must include completed listen 1")
        assertTrue(sliding.any { it.id == c2.id }, "Must include short completed listen 2")
        assertFalse(sliding.any { it.id == skipped.id }, "Fast-skipped track must never enter sliding seeds")
    }

    @Test
    fun singleTrackAnchorIsPreservedAlongsideRecentCompletedListens() {
        val session = DesktopAutoplaySessionState()
        val solo = spTrack("solo111111111111111111", "Solo Seed", "Solo Artist")
        val r1 = spTrack("rec1111111111111111111", "Rec One", "Rec Artist 1")
        val r2 = spTrack("rec2222222222222222222", "Rec Two", "Rec Artist 2")

        session.resetForContext("spotify:track:solo111111111111111111", listOf(solo), currentIndex = 0)
        session.recordCompletedListen(r1)
        session.recordCompletedListen(r2)

        val seeds = session.selectSlidingSeeds(r2, listOf(solo, r1, r2), maxSeeds = 4)
        assertTrue(seeds.any { it.id == solo.id }, "Single-track original anchor must be preserved")
        assertTrue(seeds.any { it.id == r1.id })
        assertTrue(seeds.any { it.id == r2.id })
    }

    @Test
    fun unboundedSessionDedupRetainsOver200TracksAcrossAllFourKeyTypes() {
        val session = DesktopAutoplaySessionState()
        val tracks = (1..220).map { idx ->
            val spId = "track%017d".format(idx)
            spTrack(
                id = spId,
                title = "Track Title $idx",
                artist = "Artist $idx",
                isrc = "US-XX1-26-%05d".format(idx),
            )
        }
        session.registerPlayedOrQueued(tracks)

        val keys = session.excludeKeysSnapshot()
        val firstId = "track%017d".format(1)
        assertTrue("u:spotify:track:$firstId" in keys, "Track #1 URI must not be evicted after 220 tracks")
        assertTrue("i:$firstId" in keys, "Track #1 bare Spotify ID must be indexed")
        assertTrue("isrc:USXX12600001" in keys, "Track #1 normalized ISRC must be indexed")
        assertTrue("t:artist 1|track title 1" in keys, "Track #1 normalized artist|title must be indexed")

        // Verify bare ID collision between spotify:track:<id> and bare <id>.
        val bareCopy = DesktopAudioTrack(id = firstId, uri = "", title = "Different Name", artist = "Other")
        assertTrue(DesktopAutoplaySessionState.trackKeys(bareCopy).any { it in keys })

        val recentIds = session.recentSpotifyTrackIds(40)
        assertEquals(40, recentIds.size)
        assertEquals("track%017d".format(181), recentIds.first())
        assertEquals("track%017d".format(220), recentIds.last())
    }

    @Test
    fun skipFeedbackPenalizesArtistAndSeedTemporarilyBlocksAfterTwoConsecutiveSkipsAndDecays() {
        val session = DesktopAutoplaySessionState()
        val seedKey = "spotify:track:seed111111111111111111"
        val bad1 = spTrack("bad1111111111111111111", "Bad One", "Annoying Artist")
        val bad2 = spTrack("bad2222222222222222222", "Bad Two", "Annoying Artist")
        val adTrack = DesktopAudioTrack(id = "ad1", uri = "spotify:ad:123", title = "Ad", artist = "Sponsor")

        session.recordProvenance(bad1, seedKey)
        session.recordFastSkip(bad1, activeListenMs = 3_000L) // < 8s -> +2.0 artist, +1.0 seed
        assertEquals(2.0, session.artistSkipPenalty("Annoying Artist"), 0.001)
        assertEquals(1.0, session.seedSkipPenalty(seedKey), 0.001)
        assertFalse(session.isArtistTemporarilyBlocked("Annoying Artist"))

        session.recordFastSkip(bad2, activeListenMs = 12_000L) // 8..20s -> +1.2 artist, 2nd consecutive -> temp blocked
        assertEquals(3.2, session.artistSkipPenalty("Annoying Artist"), 0.001)
        assertTrue(session.isArtistTemporarilyBlocked("Annoying Artist"))

        // Ads must never affect telemetry or penalties.
        session.recordFastSkip(adTrack, activeListenMs = 1_000L)
        assertEquals(0.0, session.artistSkipPenalty("Sponsor"), 0.001)

        // Completed listens decay penalties (* 0.85) and expire the 20-track temp block.
        val penaltyBefore = session.artistSkipPenalty("Annoying Artist")
        repeat(19) { idx ->
            session.recordCompletedListen(spTrack("ok%020d".format(idx), "Good $idx", "Good Artist $idx"))
        }
        assertTrue(session.artistSkipPenalty("Annoying Artist") < penaltyBefore)
        assertTrue(session.isArtistTemporarilyBlocked("Annoying Artist"))

        session.recordCompletedListen(spTrack("ok%020d".format(20), "Good 20", "Good Artist 20"))
        assertFalse(session.isArtistTemporarilyBlocked("Annoying Artist"))
    }

    @Test
    fun fusionRankerBoostsMultiSeedCrossSourceAndRelatedArtistConsensus() {
        val ranker = DesktopAutoplayFusionRanker()
        val seed1 = spTrack("seed111111111111111111", "Seed One", "overtonight")
        val seed2 = spTrack("seed222222222222222222", "Seed Two", "twentythree")
        val sk1 = DesktopAutoplaySessionState.canonicalSeedKey(seed1)
        val sk2 = DesktopAutoplaySessionState.canonicalSeedKey(seed2)

        // Candidate A appears on Spotify Radio Apollo (seed1) + YTM ATV (seed2) + SoundCloud (seed1, with ISRC)
        val consensusSp = spTrack("cons111111111111111111", "Shared Gem", "Related Gem Artist", durationMs = 0L)
        val consensusYtm = DesktopAudioTrack(
            id = "ytmGem11111",
            uri = "ytmusic:track:ytmGem11111",
            title = "Shared Gem",
            artist = "Related Gem Artist",
            durationMs = 192_000L,
            source = DesktopTrackSource.YTMUSIC,
        )
        val consensusSc = DesktopAudioTrack(
            id = "sc_999",
            uri = "soundcloud:track:999",
            title = "Shared Gem",
            artist = "Related Gem Artist",
            durationMs = 192_000L,
            isrc = "USGEM2600001",
            source = DesktopTrackSource.EXTENSION,
        )
        val singleSource = spTrack("sing111111111111111111", "Lonely Track", "Unrelated Artist")

        val ranked = ranker.rank(
            candidates = listOf(
                RawAutoplayCandidate(singleSource, AutoplayRecSource.SPOTIFY_PLAYLIST_EXTENDER, sk1, rankInSource = 0),
                RawAutoplayCandidate(consensusSp, AutoplayRecSource.SPOTIFY_RADIO_APOLLO, sk1, rankInSource = 2),
                RawAutoplayCandidate(consensusYtm, AutoplayRecSource.YTM_WATCH_NEXT_ATV, sk2, rankInSource = 1, musicVideoType = "MUSIC_VIDEO_TYPE_ATV"),
                RawAutoplayCandidate(consensusSc, AutoplayRecSource.SOUNDCLOUD_RELATED, sk1, rankInSource = 3),
            ),
            seeds = listOf(seed1, seed2),
            relatedArtistsBySeed = mapOf(
                sk1 to setOf("related gem artist"),
                sk2 to setOf("related gem artist"),
            ),
            limit = 5,
        )

        assertEquals(2, ranked.size)
        val winner = ranked.first()
        assertEquals("spotify:track:cons111111111111111111", winner.track.uri, "Should merge preferring Spotify URI")
        assertEquals("USGEM2600001", winner.track.isrc, "Should merge ISRC from SoundCloud")
        assertEquals(192_000L, winner.track.durationMs, "Should merge duration from YTM/SC when Apollo had 0")
        assertEquals(3, winner.sources.size, "Should fuse all 3 cross-platform sources")
        assertTrue(winner.score > ranked[1].score)
    }

    @Test
    fun antiClumpingEnforcesArtistSpacingMaxPerArtistAndSeedArtistCapAgainstFloodingSource() {
        val ranker = DesktopAutoplayFusionRanker()
        val seed = spTrack("seedkrollo111111111111", "Lethal Swag", "16:9 krollo")
        val seedKey = DesktopAutoplaySessionState.canonicalSeedKey(seed)

        val candidates = ArrayList<RawAutoplayCandidate>()
        // Source dumps 15 tracks by the same seed artist "16:9 krollo".
        for (i in 1..15) {
            candidates += RawAutoplayCandidate(
                track = spTrack("krollo%016d".format(i), "Krollo Song $i", "16:9 krollo", album = "Krollo Album $i"),
                source = AutoplayRecSource.SPOTIFY_RADIO_APOLLO,
                seedKey = seedKey,
                rankInSource = i - 1,
            )
        }
        // Plus 12 diverse tracks by distinct artists with comparable scores.
        for (i in 1..12) {
            candidates += RawAutoplayCandidate(
                track = spTrack("div%019d".format(i), "Diverse Track $i", "Diverse Artist $i", album = "Div Album $i"),
                source = AutoplayRecSource.SPOTIFY_RADIO_APOLLO,
                seedKey = seedKey,
                rankInSource = i - 1,
            )
        }

        val queueTail = listOf(
            spTrack("tail111111111111111111", "Tail 1", "16:9 krollo"),
            spTrack("tail222222222222222222", "Tail 2", "Tail Artist B"),
            spTrack("tail333333333333333333", "Tail 3", "Tail Artist C"),
            spTrack("tail444444444444444444", "Tail 4", "Tail Artist D"),
        )

        val picked = ranker.rank(
            candidates = candidates,
            seeds = listOf(seed),
            queueTail = queueTail,
            limit = 12,
        )
        assertEquals(12, picked.size)

        val krolloPositions = picked.mapIndexedNotNull { idx, p ->
            if (DesktopAutoplaySessionState.primaryArtistKey(p.track.artist) == "16 9 krollo") idx else null
        }
        assertTrue(krolloPositions.size <= 2, "Max 2 tracks per artist per batch (got ${krolloPositions.size})")
        // Tail[0] is 16:9 krollo within trailing 4 tracks of queueTail, so index 0 cannot be 16:9 krollo!
        assertFalse(krolloPositions.contains(0), "Must respect trailing 4 tracks of queueTail")
        if (krolloPositions.size >= 2) {
            assertTrue(krolloPositions[1] - krolloPositions[0] >= 5, "Must maintain >= 4 tracks distance between same artist")
        }
    }

    @Test
    fun contextAwareJunkFilterUsesWordBoundariesAndAdaptsToSeedModifiers() {
        val normalSeed = spTrack("norm111111111111111111", "Queen St", "twentythree")
        val slowedSeed = spTrack("slow111111111111111111", "Queen St (Slowed + Reverb)", "twentythree")
        val normalCtx = DesktopAutoplayFusionRanker.buildJunkContext(listOf(normalSeed))
        val slowedCtx = DesktopAutoplayFusionRanker.buildJunkContext(listOf(slowedSeed))

        val slowedCand = spTrack("c111111111111111111111", "Lethal Swag (Slowed)", "16:9 krollo")
        val nightcoreCand = spTrack("c222222222222222222222", "Lethal Swag (Nightcore)", "16:9 krollo")
        val ytpmvCand = spTrack("c333333333333333333333", "Kwik Flip | YTPMV", "Meme Channel")
        val shortstoryCand = spTrack("c444444444444444444444", "Shortstory", "Indie Band")
        val discoveryCand = spTrack("c555555555555555555555", "Discovery", "Daft Punk")
        val creditsCand = spTrack("c666666666666666666666", "End Credits", "Eden")
        val realShortsCand = spTrack("c777777777777777777777", "Funny Clip #shorts", "Uploader")

        assertTrue(DesktopAutoplayFusionRanker.isAutoplayJunk(slowedCand, normalCtx))
        assertFalse(DesktopAutoplayFusionRanker.isAutoplayJunk(slowedCand, slowedCtx), "Slowed allowed when seed is slowed")
        assertTrue(DesktopAutoplayFusionRanker.isAutoplayJunk(nightcoreCand, slowedCtx), "Unrelated nightcore still rejected")
        assertTrue(DesktopAutoplayFusionRanker.isAutoplayJunk(ytpmvCand, slowedCtx), "Always-junk YTPMV still rejected")
        assertFalse(DesktopAutoplayFusionRanker.isAutoplayJunk(shortstoryCand, normalCtx), "Word boundary must not match 'shorts' inside 'Shortstory'")
        assertFalse(DesktopAutoplayFusionRanker.isAutoplayJunk(discoveryCand, normalCtx), "Word boundary must not match 'cover' inside 'Discovery'")
        assertFalse(DesktopAutoplayFusionRanker.isAutoplayJunk(creditsCand, normalCtx), "Word boundary must not match 'edit' inside 'Credits'")
        assertTrue(DesktopAutoplayFusionRanker.isAutoplayJunk(realShortsCand, normalCtx))
        assertTrue(
            DesktopAutoplayFusionRanker.isAutoplayJunk(
                discoveryCand,
                normalCtx,
                musicVideoType = DesktopAutoplayFusionRanker.MUSIC_VIDEO_TYPE_UGC,
            ),
            "MUSIC_VIDEO_TYPE_UGC must be hard-rejected",
        )
    }

    @Test
    fun parsesRadioApolloInternalRecommenderYtmVideoTypesAndSoundCloudPublisherMetadata() {
        val apolloJson = """
            {
              "tracks": [
                {
                  "uri": "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
                  "uid": "u1",
                  "metadata": {
                    "title": "Peroxide",
                    "artist_name": "Ecco2k",
                    "artist_name:1": "Gud",
                    "artist_uri": "spotify:artist:6hG0uk6v1s2w1234567890",
                    "album_title": "E",
                    "album_uri": "spotify:album:1234567890123456789012",
                    "image_url": "spotify:image:ab67616d0000b273deadbeef"
                  }
                }
              ],
              "related_artists": [
                {"artistName": "Bladee", "imageUri": "", "artistUri": "spotify:artist:2xvtxDNInKDV4AvGmjw6d1"},
                {"name": "Yung Lean", "uri": "spotify:artist:67lytN32YpUxiSeWlKfHJ8"},
                {"artist_name": "Thaiboy Digital"}
              ]
            }
        """.trimIndent()
        val apollo = DesktopAutoplaySpotifySources.parseRadioApolloJson(Json.parseToJsonElement(apolloJson))
        assertEquals(1, apollo.tracks.size)
        assertEquals("Peroxide", apollo.tracks[0].title)
        assertEquals(listOf("Ecco2k", "Gud"), apollo.tracks[0].artists)
        assertEquals("https://i.scdn.co/image/ab67616d0000b273deadbeef", apollo.tracks[0].coverUrl)
        assertEquals(setOf("bladee", "yung lean", "thaiboy digital"), apollo.relatedArtistNames)
        assertEquals(
            "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M",
            DesktopAutoplaySpotifySources.stationUriToSeedUri("spotify:station:playlist:37i9dQZF1DXcBWIGoYBM5M"),
        )

        val internalRecJson = """
            {
              "data": {
                "seoRecommendedTrack": {
                  "items": [
                    {
                      "data": {
                        "uri": "spotify:track:1111111111111111111111",
                        "id": "1111111111111111111111",
                        "name": "Playable Rec",
                        "duration": {"totalMilliseconds": 201000},
                        "playability": {"playable": true},
                        "artists": {"items": [{"uri": "spotify:artist:a1", "profile": {"name": "Artist One"}}]},
                        "albumOfTrack": {"uri": "spotify:album:al1", "name": "Album One", "coverArt": {"sources": [{"url": "https://i.scdn.co/image/c1", "width": 640, "height": 640}]}}
                      }
                    },
                    {
                      "data": {
                        "uri": "spotify:track:2222222222222222222222",
                        "id": "2222222222222222222222",
                        "name": "Unplayable Track",
                        "duration": {"totalMilliseconds": 180000},
                        "playability": {"playable": false},
                        "artists": {"items": [{"uri": "spotify:artist:a2", "profile": {"name": "Artist Two"}}]}
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val internalTracks = DesktopAutoplaySpotifySources.parseInternalRecommenderJson(Json.parseToJsonElement(internalRecJson))
        assertEquals(1, internalTracks.size)
        assertEquals("Playable Rec", internalTracks[0].title)
        assertEquals(201_000L, internalTracks[0].durationMs)

        val ytmJson = """
            {
              "contents": {
                "playlistPanelRenderer": {
                  "contents": [
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "atvvideo111",
                        "title": {"runs": [{"text": "Official Song"}]},
                        "longBylineText": {"runs": [{"text": "Artist ATV"}]},
                        "lengthText": {"runs": [{"text": "3:10"}]},
                        "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_ATV"}}}}
                      }
                    },
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "omvvideo222",
                        "title": {"runs": [{"text": "Official MV"}]},
                        "longBylineText": {"runs": [{"text": "Artist OMV"}]},
                        "lengthText": {"runs": [{"text": "3:20"}]},
                        "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_OMV"}}}}
                      }
                    },
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "ugcvideo333",
                        "title": {"runs": [{"text": "Random Upload"}]},
                        "longBylineText": {"runs": [{"text": "Random User"}]},
                        "lengthText": {"runs": [{"text": "3:00"}]},
                        "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {"musicVideoType": "MUSIC_VIDEO_TYPE_UGC"}}}}
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val ytmCands = DesktopAutoplayRecommender.parseYtmWatchNextCandidates(Json.parseToJsonElement(ytmJson).jsonObject, "seedA")
        assertEquals(3, ytmCands.size)
        assertEquals(AutoplayRecSource.YTM_WATCH_NEXT_ATV, ytmCands[0].source)
        assertEquals(AutoplayRecSource.YTM_WATCH_NEXT_OMV, ytmCands[1].source)
        assertEquals("MUSIC_VIDEO_TYPE_UGC", ytmCands[2].musicVideoType)

        val rankedYtm = DesktopAutoplayFusionRanker().rank(ytmCands, seeds = emptyList(), limit = 5)
        assertEquals(listOf("atvvideo111", "omvvideo222"), rankedYtm.map { it.track.id })

        val scPubMetaJson = """
            {
              "id": 987654,
              "title": "Peroxide",
              "duration": 214000,
              "full_duration": 214000,
              "policy": "ALLOW",
              "user": {"username": "-"},
              "publisher_metadata": {
                "artist": "Ecco2k",
                "isrc": "SE-5R9-19-00105",
                "album_title": "E"
              },
              "media": {"transcodings": []}
            }
        """.trimIndent()
        val parsedSc = DesktopSoundCloudAudioFallback.parseTrackObject(Json.parseToJsonElement(scPubMetaJson).jsonObject)
        assertNotNull(parsedSc)
        assertEquals("Ecco2k", parsedSc?.artist)
        assertEquals("SE5R91900105", parsedSc?.isrc)
        assertEquals("E", parsedSc?.album)

        val scFanArchiveJson = """
            {
              "id": 987655,
              "title": "Sixroons - Agony",
              "duration": 140000,
              "full_duration": 140000,
              "policy": "ALLOW",
              "user": {"username": "archived_uploads"},
              "media": {"transcodings": []}
            }
        """.trimIndent()
        val parsedFan = DesktopSoundCloudAudioFallback.parseTrackObject(Json.parseToJsonElement(scFanArchiveJson).jsonObject)
        assertNotNull(parsedFan)
        assertEquals("Sixroons", parsedFan?.artist)
        assertEquals("Agony", parsedFan?.title)

        val decorateJson = """{"data":{"tracks":[{"uri":"spotify:track:4cOdK2wGLETKBW3PvgPWqT","duration":{"totalMilliseconds":214000},"albumOfTrack":{"uri":"spotify:album:alE","name":"E","coverArt":{"sources":[{"url":"https://i.scdn.co/image/e1","width":640,"height":640}]}},"artists":{"items":[{"uri":"spotify:artist:arE"}]}}]}}"""
        val hydrated = DesktopAutoplaySpotifySources.parseDecorateContextTracksJson(Json.parseToJsonElement(decorateJson))
        val meta = hydrated["spotify:track:4cOdK2wGLETKBW3PvgPWqT"]
        assertNotNull(meta)
        assertEquals(214_000L, meta?.durationMs)
        assertEquals("E", meta?.album)
        assertEquals("https://i.scdn.co/image/e1", meta?.coverUrl)
    }

    @Test
    fun implicitTrackSwitchRecordsFastSkipOrNearEndCompletionAndSoundCloudDirectIdSkipsSearch() = runBlocking {
        var now = 10_000L
        val session = DesktopAutoplaySessionState(clockMs = { now })
        val tFastSkip = spTrack("imp1111111111111111111", "Implicit Skip", "Skip Band", durationMs = 180_000L)
        val tNearEnd = spTrack("imp2222222222222222222", "Implicit Finish", "Finish Band", durationMs = 180_000L)
        val tNext = spTrack("imp3333333333333333333", "Next Track", "Next Band", durationMs = 180_000L)

        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = tFastSkip, isPlaying = true, positionMs = 0L, durationMs = 180_000L))
        now += 5_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = tFastSkip, isPlaying = true, positionMs = 5_000L, durationMs = 180_000L))
        // Switch track without calling onManualSkip -> implicit fast skip!
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = tNearEnd, isPlaying = true, positionMs = 170_000L, durationMs = 180_000L))
        assertTrue(session.artistSkipPenalty("Skip Band") >= 2.0)

        now += 5_000L
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = tNearEnd, isPlaying = true, positionMs = 175_000L, durationMs = 180_000L))
        // Switch track near end (>= durationMs - 8s) -> implicit completed listen!
        session.onPlaybackObserved(DesktopPlaybackState(currentTrack = tNext, isPlaying = true, positionMs = 0L, durationMs = 180_000L))
        val seeds = session.selectSlidingSeeds(tNext, listOf(tFastSkip, tNearEnd, tNext), maxSeeds = 4)
        assertTrue(seeds.any { it.id == tNearEnd.id }, "Near-end implicit switch should enter recentCompleted")
        assertFalse(seeds.any { it.id == tFastSkip.id }, "Implicit fast skip must never enter seeds")

        val searchHits = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/sc/search/tracks") { ex ->
            searchHits.incrementAndGet()
            val body = """{"collection":[]}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        server.createContext("/sc/tracks/445566/related") { ex ->
            val body = """{"collection":[{"id":778899,"title":"Related Underground","duration":165000,"full_duration":165000,"policy":"ALLOW","user":{"username":"-"},"publisher_metadata":{"artist":"Bladee","isrc":"SE5R92000001","album_title":"333"},"media":{"transcodings":[{"url":"https://sc.invalid/t","snipped":false,"preset":"mp3_0_0","format":{"protocol":"progressive","mime_type":"audio/mpeg"}}]}}]}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = HttpUrl.Builder().scheme("http").host(InetAddress.getLoopbackAddress().hostAddress)
                .port(server.address.port).addPathSegment("sc").build().toString()
            val sc = DesktopSoundCloudAudioFallback(createTestHttpClient(), RecordingDesktopLogger(), clientIdOverride = "testClientId1234567890", apiBaseUrl = base)
            val related = sc.findRelatedTracks(TrackInfo("sc_445566", "soundcloud:track:445566", "Seed", "Ecco2k", listOf("Ecco2k"), "", 180_000L), limit = 5)
            assertEquals(0, searchHits.get(), "Direct soundcloud:track:<id> seed must skip /search/tracks")
            assertEquals(1, related.size)
            assertEquals("Bladee", related[0].artist)
            assertEquals("SE5R92000001", related[0].isrc)
            assertEquals("333", related[0].album)
        } finally {
            server.stop(0)
        }
    }
}
