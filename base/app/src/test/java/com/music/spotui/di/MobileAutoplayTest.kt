/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import com.music.spotui.data.entity.SongsModel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileAutoplayTest {

    private fun track(
        idNum: Int,
        title: String = "Track $idNum",
        artist: String = "Artist $idNum",
        album: String = "Album $idNum",
        durationMs: Int = 210_000,
        artistIds: List<String> = emptyList(),
    ): SongsModel {
        val spId = "TRK" + idNum.toString().padStart(19, '0')
        return SongsModel(
            id = idNum,
            title = title,
            album = album,
            singer = artist,
            coverUri = "https://i.scdn.co/image/cover$idNum",
            url = "spotify:track:$spId",
            spotifyTrackId = spId,
            durationMs = durationMs,
            albumId = "ALB$idNum",
            playable = true,
            artistIds = artistIds,
        )
    }

    @Test
    fun slidingSeedsBalanceAnchorsAndRecentListensAndExcludeFastSkipped() {
        var now = 1_000L
        val session = MobileAutoplaySessionState { now }
        val anchors = (1..6).map { track(it, artist = "AnchorArtist$it") }
        session.resetForContext("spotify:playlist:abc", anchors, currentIndex = 0)

        val listened1 = track(101, artist = "RecentArtist1")
        val listened2 = track(102, artist = "RecentArtist2")
        val skipped = track(103, artist = "SkippedArtist")

        // Observe completed listen (>25s active playback)
        session.onPlaybackObserved(listened1, isPlaying = true, isBuffering = false, positionMs = 0L, durationMs = 200_000L)
        now += 30_000L
        session.onPlaybackObserved(listened1, isPlaying = true, isBuffering = false, positionMs = 30_000L, durationMs = 200_000L)

        // Observe second completed listen
        now += 1_000L
        session.onPlaybackObserved(listened2, isPlaying = true, isBuffering = false, positionMs = 0L, durationMs = 200_000L)
        now += 30_000L
        session.onPlaybackObserved(listened2, isPlaying = true, isBuffering = false, positionMs = 30_000L, durationMs = 200_000L)

        // Observe fast skip (<20s)
        now += 1_000L
        session.onPlaybackObserved(skipped, isPlaying = true, isBuffering = false, positionMs = 0L, durationMs = 200_000L)
        now += 5_000L
        session.onManualSkip(skipped, positionMs = 5_000L, durationMs = 200_000L)

        val seeds = session.selectSlidingSeeds(currentTrack = skipped, queue = anchors, maxSeeds = 4)
        assertEquals(4, seeds.size)
        val seedIds = seeds.map { it.spotifyTrackId }
        assertTrue("Expected recent completed listens in sliding seeds: $seedIds", listened2.spotifyTrackId in seedIds)
        assertTrue("Expected at least one original anchor in sliding seeds: $seedIds", anchors.any { it.spotifyTrackId in seedIds })
        assertFalse("Fast-skipped track must not become a seed", skipped.spotifyTrackId in seedIds)
    }

    @Test
    fun fastSkipNegativeFeedbackBlocksArtistAfterTwoSkipsAndDecays() {
        val session = MobileAutoplaySessionState()
        val seedA = track(1, artist = "SeedA")
        val bad1 = track(10, artist = "AnnoyingArtist")
        val bad2 = track(11, artist = "AnnoyingArtist")
        val good = track(20, artist = "GreatArtist")

        session.recordProvenance(bad1, MobileAutoplayKeys.canonicalSeedKey(seedA))
        session.recordFastSkip(bad1, activeListenMs = 4_000L)
        assertFalse(session.isArtistTemporarilyBlocked(MobileAutoplayKeys.primaryArtistKey("AnnoyingArtist")))
        assertTrue(session.artistSkipPenalty(MobileAutoplayKeys.primaryArtistKey("AnnoyingArtist")) > 0.0)
        assertTrue(session.seedSkipPenalty(MobileAutoplayKeys.canonicalSeedKey(seedA)) > 0.0)

        session.recordFastSkip(bad2, activeListenMs = 3_000L)
        assertTrue(session.isArtistTemporarilyBlocked(MobileAutoplayKeys.primaryArtistKey("AnnoyingArtist")))

        // Completed listens decay temporary block (TEMP_ARTIST_BLOCK_TTL = 15)
        repeat(15) { session.recordCompletedListen(track(30 + it, artist = "Good$it")) }
        assertFalse(session.isArtistTemporarilyBlocked(MobileAutoplayKeys.primaryArtistKey("AnnoyingArtist")))
        assertEquals(0.0, session.artistSkipPenalty(MobileAutoplayKeys.primaryArtistKey(good.singer)), 0.001)
    }

    @Test
    fun likedSongsFloodProtectionRanksFreshTracksFirstAndCapsLikedShare() {
        val ranker = MobileAutoplayFusionRanker()
        val seed = track(1, title = "Vibe Track", artist = "SeedBand")
        val seedKey = MobileAutoplayKeys.canonicalSeedKey(seed)

        // Simulate Spotify inspiredby-mix stuffing 10 user-liked tracks + Apollo returning 10 fresh tracks
        val likedTracks = (100..109).map { track(it, title = "Liked $it", artist = "LikedArtist $it") }
        val freshTracks = (200..209).map { track(it, title = "Fresh $it", artist = "FreshArtist $it") }

        val candidates = buildList {
            likedTracks.forEachIndexed { idx, t ->
                add(MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_INSPIRED_MIX, seedKey, idx))
            }
            freshTracks.forEachIndexed { idx, t ->
                add(MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, idx))
            }
        }
        val likedIds = likedTracks.map { it.spotifyTrackId }.toSet()

        val picksNonLikedCtx = ranker.rank(
            candidates = candidates,
            seeds = listOf(seed),
            likedTrackIds = likedIds,
            penalizeLikedFlood = true,
            limit = 10,
        )
        assertEquals(10, picksNonLikedCtx.size)
        val likedCount = picksNonLikedCtx.count { it.track.spotifyTrackId in likedIds }
        assertTrue("Expected liked tracks capped at <= 20% (<=2/10), got $likedCount", likedCount <= 2)
        // Top picks must be fresh discoveries, not Liked Songs dump
        assertTrue(picksNonLikedCtx.take(6).all { it.track.spotifyTrackId !in likedIds })

        // Even when Apollo + Mix both include liked tracks, cap still protects non-liked playback
        val mixedApollo = buildList {
            likedTracks.forEachIndexed { idx, t ->
                add(MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, idx))
            }
            freshTracks.forEachIndexed { idx, t ->
                add(MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, idx + 10))
            }
        }
        val capped = ranker.rank(
            candidates = mixedApollo,
            seeds = listOf(seed),
            likedTrackIds = likedIds,
            penalizeLikedFlood = true,
            limit = 10,
        )
        assertTrue(
            "Expected liked tracks capped at <= 2 even when Apollo returns them first, got ${capped.count { it.track.spotifyTrackId in likedIds }}",
            capped.count { it.track.spotifyTrackId in likedIds } <= 2,
        )
    }

    @Test
    fun fusionConsensusAndAntiClumpingDiversitySpacing() {
        val ranker = MobileAutoplayFusionRanker()
        val seed = track(1, title = "Midnight City", artist = "M83")
        val seedKey = MobileAutoplayKeys.canonicalSeedKey(seed)

        val consensusTrack = track(50, title = "Sunset", artist = "The Midnight")
        val sameArtistTracks = (60..64).map { track(it, title = "Clone $it", artist = "RepeatedArtist", album = "Album$it") }
        val diverseTracks = (70..78).map { track(it, title = "Indie $it", artist = "Artist $it", album = "UniqueAlbum$it") }

        val candidates = buildList {
            // Consensus track appears in BOTH Apollo & Internal Recommender + matches related artists
            add(MobileRawAutoplayCandidate(consensusTrack, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, 3))
            add(MobileRawAutoplayCandidate(consensusTrack, MobileAutoplaySource.SPOTIFY_INTERNAL_RECOMMENDER, seedKey, 2))
            sameArtistTracks.forEachIndexed { i, t ->
                add(MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, i))
            }
            diverseTracks.forEachIndexed { i, t ->
                add(MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, i + 5))
            }
        }

        val picks = ranker.rank(
            candidates = candidates,
            seeds = listOf(seed),
            relatedArtistsBySeed = mapOf(seedKey to setOf(MobileAutoplayKeys.primaryArtistKey("The Midnight"))),
            limit = 10,
        )
        assertEquals(consensusTrack.spotifyTrackId, picks.first().track.spotifyTrackId)
        val repeatedIndices = picks.mapIndexedNotNull { i, p ->
            if (p.track.singer == "RepeatedArtist") i else null
        }
        assertTrue("Max 2 tracks per artist in batch, got ${repeatedIndices.size}", repeatedIndices.size <= 2)
        if (repeatedIndices.size == 2) {
            assertTrue(
                "Artist spacing must be >= 4 slots, got $repeatedIndices",
                repeatedIndices[1] - repeatedIndices[0] >= 4,
            )
        }
    }

    @Test
    fun sessionDedupPreventsRepeatsAcrossMultipleBatches() {
        val session = MobileAutoplaySessionState()
        val ranker = MobileAutoplayFusionRanker()
        val seed = track(1, artist = "Seed")
        val seedKey = MobileAutoplayKeys.canonicalSeedKey(seed)
        val pool = (10..39).map { track(it, artist = "PoolArtist$it") }
        val candidates = pool.mapIndexed { idx, t ->
            MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, idx)
        }

        val seenAcrossBatches = HashSet<String>()
        repeat(3) {
            val batch = ranker.rank(
                candidates = candidates,
                seeds = listOf(seed),
                excludeKeys = session.excludeKeysSnapshot(listOf(seed)),
                sessionState = session,
                limit = 10,
            ).map { it.track }
            assertEquals(10, batch.size)
            batch.forEach { t ->
                assertTrue("Duplicate track across batches: ${t.spotifyTrackId}", seenAcrossBatches.add(t.spotifyTrackId))
            }
            session.registerPlayedOrQueued(batch)
        }
        assertEquals(30, seenAcrossBatches.size)
    }

    @Test
    fun contextAwareJunkFilterRemovesNoveltiesUnlessSeedHasModifier() {
        val ranker = MobileAutoplayFusionRanker()
        val normalSeed = track(1, title = "Regular Song", artist = "Band")
        val slowedSeed = track(2, title = "Dream (Slowed + Reverb)", artist = "Band")
        val seedKey = MobileAutoplayKeys.canonicalSeedKey(normalSeed)

        val clean = track(10, title = "Good Track", artist = "A1", durationMs = 200_000)
        val karaoke = track(11, title = "Good Track (Karaoke Version)", artist = "A2", durationMs = 200_000)
        val slowed = track(12, title = "Night Drive (Slowed)", artist = "A3", durationMs = 200_000)
        val oneHour = track(13, title = "Rain Sounds 1 Hour Loop", artist = "A4", durationMs = 200_000)
        val tooShort = track(14, title = "Intro Skit", artist = "A5", durationMs = 15_000)

        val candidates = listOf(clean, karaoke, slowed, oneHour, tooShort).mapIndexed { i, t ->
            MobileRawAutoplayCandidate(t, MobileAutoplaySource.SPOTIFY_RADIO_APOLLO, seedKey, i)
        }

        val normalPicks = ranker.rank(candidates = candidates, seeds = listOf(normalSeed), limit = 10).map { it.track.spotifyTrackId }
        assertEquals(listOf(clean.spotifyTrackId), normalPicks)

        val slowedPicks = ranker.rank(candidates = candidates, seeds = listOf(slowedSeed), limit = 10).map { it.track.spotifyTrackId }
        assertTrue("Slowed track should be allowed when seed is slowed", slowed.spotifyTrackId in slowedPicks)
        assertFalse("Karaoke must still be filtered", karaoke.spotifyTrackId in slowedPicks)
    }

    @Test
    fun spotifySourcesParsersHandleApolloInternalAndHydrationPayloads() {
        val apolloJson = Json.parseToJsonElement(
            """
            {
              "tracks": [
                {
                  "uri": "spotify:track:4uLU6hMCjMI75M1A2tKUQC",
                  "metadata": {
                    "title": "Never Gonna Give You Up",
                    "artist_name": "Rick Astley",
                    "artist_name:1": "Guest",
                    "artist_uri": "spotify:artist:0gxyHStUsqpMadRV0Di1Qt",
                    "album_title": "Whenever You Need Somebody",
                    "album_uri": "spotify:album:6N9PS4QXF1D0OWPk0Sxtb4",
                    "image_large_url": "spotify:image:ab67616d0000b2731234567890abcdef",
                    "duration": "213573"
                  }
                }
              ],
              "related_artists": [{"artistName": "A-ha"}, {"name": "Tears For Fears"}]
            }
            """.trimIndent(),
        )
        val apollo = MobileAutoplaySpotifySources.parseRadioApolloJson(apolloJson)
        assertEquals(1, apollo.tracks.size)
        val t = apollo.tracks.first()
        assertEquals("4uLU6hMCjMI75M1A2tKUQC", t.spotifyTrackId)
        assertEquals("Rick Astley, Guest", t.singer)
        assertEquals("https://i.scdn.co/image/ab67616d0000b2731234567890abcdef", t.coverUri)
        assertEquals(213_573, t.durationMs)
        assertEquals(listOf("0gxyHStUsqpMadRV0Di1Qt"), t.artistIds)
        assertTrue("a ha" in apollo.relatedArtistNames)
        assertTrue("tears for fears" in apollo.relatedArtistNames)

        val internalJson = Json.parseToJsonElement(
            """
            {
              "data": {
                "seoRecommendedTrack": {
                  "items": [
                    {
                      "data": {
                        "uri": "spotify:track:7GhIk7Il098yCjg4BQjzvb",
                        "name": "Take on Me",
                        "playability": {"playable": true},
                        "duration": {"totalMilliseconds": 225280},
                        "artists": {"items": [{"uri": "spotify:artist:2jzc5TC5TVFLXQlBNiIUzE", "profile": {"name": "a-ha"}}]},
                        "albumOfTrack": {
                          "uri": "spotify:album:1ERWSm81z08lP26mS68p2R",
                          "name": "Hunting High and Low",
                          "coverArt": {"sources": [{"url": "https://i.scdn.co/image/abc", "width": 640}]}
                        }
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        val internal = MobileAutoplaySpotifySources.parseInternalRecommenderJson(internalJson)
        assertEquals(1, internal.size)
        assertEquals("7GhIk7Il098yCjg4BQjzvb", internal.first().spotifyTrackId)
        assertEquals("Take on Me", internal.first().title)
        assertEquals(225_280, internal.first().durationMs)

        val hydrateJson = Json.parseToJsonElement(
            """
            {
              "data": {
                "tracks": [
                  {
                    "uri": "spotify:track:4uLU6hMCjMI75M1A2tKUQC",
                    "duration": {"totalMilliseconds": 213573},
                    "artists": {"items": [{"uri": "spotify:artist:0gxyHStUsqpMadRV0Di1Qt"}]},
                    "albumOfTrack": {
                      "uri": "spotify:album:6N9PS4QXF1D0OWPk0Sxtb4",
                      "name": "Whenever You Need Somebody",
                      "coverArt": {"sources": [{"url": "https://i.scdn.co/image/xyz", "width": 640}]}
                    }
                  }
                ]
              }
            }
            """.trimIndent(),
        )
        val hydrated = MobileAutoplaySpotifySources.parseDecorateContextTracksJson(hydrateJson)
        assertEquals(213_573, hydrated["spotify:track:4uLU6hMCjMI75M1A2tKUQC"]?.durationMs)
    }
}
