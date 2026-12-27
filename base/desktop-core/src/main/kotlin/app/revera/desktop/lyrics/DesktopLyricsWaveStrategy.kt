/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.extensions.DesktopBuiltinExtensions
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Multi-provider lyrics resolution strategy implementing word-synced-first priority waves,
 * sequential line-synced waves, Spotify timing/palette alignment, and catalog LRCLIB / Genius fallbacks.
 */
internal class DesktopLyricsWaveStrategy(
    private val settingsStore: DesktopSettingsStore,
    private val extensions: DesktopExtensionHost,
    private val health: DesktopLyricsHealth,
    private val runner: DesktopLyricsProviderRunner,
) {
    suspend fun resolveAcrossProviders(
        track: DesktopAudioTrack,
        trackKey: String,
        bypassHealth: Boolean,
        timeoutMs: Long,
        ctx: DesktopLyricsLookupContext,
    ): DesktopLyrics? {
        val settings = settingsStore.current()
        val order = settings.lyricsOrder
        val enabledIds = extensions.lyricsSourceIds().map(runner::toProviderId).distinct()
        val ordered = DesktopLyricsOrder.sortByOrder(enabledIds, order) { it }
        val filtered = ordered.filter { id ->
            if (id in OPT_IN_PROVIDERS) {
                DesktopLyricsOrder.shouldQueryOptIn(id, settings.lyricsExtraSources, order)
            } else {
                true
            }
        }
        val syncedCapable = filtered.filter { it !in PLAIN_ONLY_PROVIDERS }
        val allowGenius = "genius" in filtered

        val fromExtensions = if (settings.wordSyncedLyrics) {
            resolveWordSyncedFirst(track, trackKey, syncedCapable, order, bypassHealth, timeoutMs, ctx)
        } else {
            resolveInOrder(track, trackKey, syncedCapable, bypassHealth, timeoutMs, ctx)
        }
        if (fromExtensions != null && fromExtensions.synced) return fromExtensions

        val catalogResult = if (bypassHealth || !health.isMissing(trackKey, "lrclib")) {
            runner.queryCatalogLrcLib(track, trackKey, timeoutMs, ctx)
        } else {
            null
        }
        if (catalogResult != null && catalogResult.synced) return catalogResult

        val plainCandidate = fromExtensions ?: catalogResult
        if (plainCandidate == null && allowGenius) {
            return runner.queryExtension(
                track = track,
                trackKey = trackKey,
                providerId = "genius",
                extensionId = DesktopBuiltinExtensions.id("genius"),
                mode = null,
                bypassHealth = bypassHealth,
                timeoutMs = timeoutMs,
                ctx = ctx,
            )
        }
        return plainCandidate
    }

    private suspend fun resolveWordSyncedFirst(
        track: DesktopAudioTrack,
        trackKey: String,
        providers: List<String>,
        order: List<String>,
        bypassHealth: Boolean,
        timeoutMs: Long,
        ctx: DesktopLyricsLookupContext,
    ): DesktopLyrics? {
        val wantSpotify = "spotify" in providers && track.id.isNotBlank()
        val wantAmll = "amll" in providers && track.id.isNotBlank()
        var spotify: DesktopLyrics? = null
        var amll: DesktopLyrics? = null

        if (wantSpotify || wantAmll) {
            coroutineScope {
                val amllDeferred = if (wantAmll) {
                    async {
                        runner.queryExtension(
                            track, trackKey, "amll", DesktopBuiltinExtensions.id("amll"),
                            "spotify-lyrics", bypassHealth, timeoutMs, ctx,
                        )
                    }
                } else {
                    null
                }
                val spotifyDeferred = if (wantSpotify) {
                    async {
                        runner.queryExtension(
                            track, trackKey, "spotify", DesktopBuiltinExtensions.id("spotify"),
                            null, bypassHealth, timeoutMs, ctx,
                        )
                    }
                } else {
                    null
                }
                if (spotifyDeferred != null && DesktopLyricsOrder.spotifyWinsWordEarly(order)) {
                    spotify = spotifyDeferred.await()
                    if (spotify?.wordSynced == true) {
                        amllDeferred?.cancel()
                        return@coroutineScope
                    }
                }
                if (spotify == null && spotifyDeferred != null) {
                    spotify = spotifyDeferred.await()
                }
                amll = amllDeferred?.await()
            }
        }

        val resolvedSpotify = spotify
        if (resolvedSpotify != null && resolvedSpotify.wordSynced && DesktopLyricsOrder.spotifyWinsWordEarly(order)) {
            return resolvedSpotify
        }
        val resolvedAmll = amll
        if (resolvedAmll != null &&
            resolvedAmll.wordSynced &&
            DesktopLyricsOrder.amllWinsWordEarly(order, resolvedSpotify?.wordSynced == true)
        ) {
            val aligned = DesktopLyricsMatch.alignToReference(resolvedAmll, resolvedSpotify) ?: resolvedAmll
            return aligned.copy(colors = resolvedSpotify?.colors ?: aligned.colors)
        }

        val wordCandidates = ArrayList<Pair<String, DesktopLyrics?>>()
        wordCandidates.add("spotify" to resolvedSpotify?.takeIf { it.wordSynced })
        wordCandidates.add("amll" to resolvedAmll?.takeIf { it.wordSynced })

        val lineCandidates = ArrayList<Pair<String, DesktopLyrics?>>()
        if (resolvedSpotify != null) lineCandidates.add("spotify" to resolvedSpotify)
        if (resolvedAmll != null && !resolvedAmll.wordSynced) lineCandidates.add("amll" to resolvedAmll)

        val wordProviders = providers.filter { it != "spotify" && it != "amll" && it !in LINE_ONLY_PROVIDERS }
        for (wave in wordProviders.chunked(WAVE_SIZE)) {
            val waveResults = runner.queryWave(
                track = track,
                trackKey = trackKey,
                wave = wave,
                wordMode = true,
                earlyExitOnSynced = false,
                bypassHealth = bypassHealth,
                timeoutMs = timeoutMs,
                ctx = ctx,
            )
            var foundWord = false
            for ((providerId, found) in waveResults) {
                if (found == null) continue
                if (found.wordSynced) {
                    wordCandidates.add(providerId to found)
                    foundWord = true
                } else {
                    lineCandidates.add(providerId to found)
                }
            }
            if (foundWord) break
        }

        val bestWord = DesktopLyricsOrder.pickPreferred(wordCandidates, order)
        if (bestWord != null) {
            val base = if (bestWord.first == "spotify") {
                bestWord.second
            } else {
                (DesktopLyricsMatch.alignToReference(bestWord.second, resolvedSpotify) ?: bestWord.second)
                    .copy(colors = resolvedSpotify?.colors ?: bestWord.second.colors)
            }
            val secondary = lineCandidates.firstOrNull { it.first != bestWord.first }?.second
            return DesktopLyricsMatch.carryExtras(base, secondary)
        }

        if (resolvedSpotify != null && resolvedSpotify.synced && DesktopLyricsOrder.preferSpotifyOverLrclib(order)) {
            val other = lineCandidates.firstOrNull { it.first != "spotify" }?.second
            return DesktopLyricsMatch.carryExtras(resolvedSpotify, other)
        }

        val existingSyncedRank = DesktopLyricsOrder.pickPreferred(
            lineCandidates.filter { it.second?.synced == true },
            order,
        )?.let { DesktopLyricsOrder.rank(it.first, order) } ?: Int.MAX_VALUE

        val remainingLineProviders = providers.filter {
            it in LINE_ONLY_PROVIDERS && DesktopLyricsOrder.rank(it, order) < existingSyncedRank
        }
        for (wave in remainingLineProviders.chunked(WAVE_SIZE)) {
            val waveResults = runner.queryWave(
                track = track,
                trackKey = trackKey,
                wave = wave,
                wordMode = false,
                earlyExitOnSynced = true,
                bypassHealth = bypassHealth,
                timeoutMs = timeoutMs,
                ctx = ctx,
            )
            for ((providerId, found) in waveResults) {
                if (found != null) lineCandidates.add(providerId to found)
            }
            if (waveResults.any { it.second?.synced == true }) break
        }

        val syncedLines = lineCandidates.filter { it.second?.synced == true }
        DesktopLyricsOrder.pickPreferred(syncedLines, order)?.let { return it.second }
        return DesktopLyricsOrder.pickPreferred(lineCandidates, order)?.second ?: resolvedSpotify
    }

    private suspend fun resolveInOrder(
        track: DesktopAudioTrack,
        trackKey: String,
        providers: List<String>,
        bypassHealth: Boolean,
        timeoutMs: Long,
        ctx: DesktopLyricsLookupContext,
    ): DesktopLyrics? {
        var plainFallback: DesktopLyrics? = null
        for (wave in providers.chunked(WAVE_SIZE)) {
            val waveResults = runner.queryWave(
                track = track,
                trackKey = trackKey,
                wave = wave,
                wordMode = false,
                earlyExitOnSynced = true,
                bypassHealth = bypassHealth,
                timeoutMs = timeoutMs,
                ctx = ctx,
            )
            for ((_, found) in waveResults) {
                if (found == null) continue
                if (found.synced) return found
                if (plainFallback == null) plainFallback = found
            }
        }
        return plainFallback
    }

    companion object {
        private const val WAVE_SIZE = 2
        private val OPT_IN_PROVIDERS = setOf("netease", "genius")
        private val LINE_ONLY_PROVIDERS = setOf("lrclib")
        private val PLAIN_ONLY_PROVIDERS = setOf("genius")
    }
}
