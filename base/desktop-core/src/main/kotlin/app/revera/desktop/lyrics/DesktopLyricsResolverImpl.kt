/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.catalog.HttpFetch
import app.myspoti.catalog.LrcLib
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.Romanize
import app.myspoti.extensions.SafeNet
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.extensions.DesktopBuiltinExtensions
import app.revera.desktop.extensions.DesktopExtensionHostImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Desktop lyrics resolver implementing:
 * 1. Local `.lrc` sidecar next to local/downloaded audio files
 * 2. Memory + disk JSON cache (`paths.lyricsCacheDir`) and 10-minute negative cache
 * 3. Bounded-parallel wave queries across enabled lyrics extensions in `settings.lyricsOrder`
 *    with per-provider timeout and immediate early-exit
 * 4. `:catalog` [LrcLib] fallback and optional `Hook.LYRICS_ROMANIZE` enrichment.
 */
class DesktopLyricsResolverImpl(
    paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val extensions: DesktopExtensionHost,
    private val logger: DesktopLogger? = null,
    private val lrcLib: LrcLib = LrcLib(HttpFetch(SafeNet.client, USER_AGENT, paceMs = 250L)),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    clock: () -> Long = System::currentTimeMillis,
    private val providerTimeoutMs: Long = DEFAULT_PROVIDER_TIMEOUT_MS,
    private val pinnedProviderTimeoutMs: Long = PINNED_PROVIDER_TIMEOUT_MS,
) : DesktopLyricsResolver {

    private class TimedValue<out T>(val value: T)

    private val cache = DesktopLyricsCache(paths, logger, clock)
    private val health = DesktopLyricsHealth(clock)
    private val singleFlight = DesktopLyricsSingleFlight(dispatcher)

    override suspend fun resolve(
        track: DesktopAudioTrack,
        preferredProvider: String?,
        forceRefresh: Boolean,
    ): DesktopLyrics? = withContext(dispatcher) {
        val trackKey = trackKeyOf(track)
        val pinned = preferredProvider?.trim()?.takeIf { it.isNotEmpty() }

        if (pinned == null || pinned == LOCAL_PROVIDER_ID) {
            loadLocalSidecarLyrics(track, trackKey)?.let { sidecar ->
                val enriched = maybeRomanize(track, sidecar)
                cache.putMemory(trackKey, enriched)
                return@withContext enriched
            }
            if (pinned == LOCAL_PROVIDER_ID) return@withContext null
        }

        if (pinned != null) {
            val resolved = resolveFromSpecificProvider(track, trackKey, pinned) ?: return@withContext null
            val enriched = maybeRomanize(track, resolved)
            cache.put(trackKey, enriched)
            return@withContext enriched
        }

        if (forceRefresh) {
            return@withContext performFullLookup(track, trackKey, bypassHealth = true)
        }

        cached(trackKey)?.let { hit ->
            val enriched = maybeRomanize(track, hit)
            if (enriched !== hit) cache.put(trackKey, enriched)
            return@withContext enriched
        }
        if (cache.isNegativeCached(trackKey)) return@withContext null

        singleFlight.awaitOrRun(trackKey) {
            cached(trackKey)?.let { hit ->
                val enriched = maybeRomanize(track, hit)
                if (enriched !== hit) cache.put(trackKey, enriched)
                return@awaitOrRun enriched
            }
            if (cache.isNegativeCached(trackKey)) return@awaitOrRun null
            performFullLookup(track, trackKey, bypassHealth = false)
        }
    }

    override fun cached(trackKey: String): DesktopLyrics? = cache.get(trackKey)

    override fun availableProviders(): List<String> {
        val settings = settingsStore.current()
        val mapped = extensions.lyricsSourceIds().map(::toProviderId).distinct()
        val ordered = DesktopLyricsOrder.sortByOrder(mapped, settings.lyricsOrder) { it }
        return if ("lrclib" in ordered) ordered else ordered + "lrclib"
    }

    override suspend fun clearCache() = withContext(dispatcher) {
        cache.clear()
        health.clearAll()
        DesktopLyricTranslate.clearCache()
    }

    private suspend fun performFullLookup(
        track: DesktopAudioTrack,
        trackKey: String,
        bypassHealth: Boolean,
    ): DesktopLyrics? {
        val ctx = DesktopLyricsLookupContext()
        val resolved = resolveAcrossProviders(track, trackKey, bypassHealth, providerTimeoutMs, ctx)
        if (resolved == null) {
            if (ctx.checkedAny.get() && !ctx.hadTransientFailure.get()) {
                cache.putNegative(trackKey)
            }
            return null
        }
        val enriched = maybeRomanize(track, resolved)
        cache.put(trackKey, enriched)
        return enriched
    }

    private suspend fun resolveFromSpecificProvider(
        track: DesktopAudioTrack,
        trackKey: String,
        providerId: String,
    ): DesktopLyrics? {
        val normalized = toProviderId(providerId)
        val ctx = DesktopLyricsLookupContext()
        val extId = toExtensionId(normalized)
        val modesToTry: List<String?> = when (normalized) {
            "amll" -> listOf("spotify-lyrics", null)
            "netease" -> if (settingsStore.current().wordSyncedLyrics) listOf("word", "line") else listOf("line", "word")
            else -> listOf(null)
        }
        for (mode in modesToTry) {
            val fromExt = queryExtension(
                track = track,
                trackKey = trackKey,
                providerId = normalized,
                extensionId = extId,
                mode = mode,
                bypassHealth = true,
                timeoutMs = pinnedProviderTimeoutMs,
                ctx = ctx,
            )
            if (fromExt != null) return fromExt
        }
        if (normalized == "lrclib" || normalized == CATALOG_LRCLIB_ID) {
            return queryCatalogLrcLib(track, trackKey, pinnedProviderTimeoutMs, ctx)
        }
        return null
    }

    private suspend fun resolveAcrossProviders(
        track: DesktopAudioTrack,
        trackKey: String,
        bypassHealth: Boolean,
        timeoutMs: Long,
        ctx: DesktopLyricsLookupContext,
    ): DesktopLyrics? {
        val settings = settingsStore.current()
        val order = settings.lyricsOrder
        val enabledIds = extensions.lyricsSourceIds().map(::toProviderId).distinct()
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
            queryCatalogLrcLib(track, trackKey, timeoutMs, ctx)
        } else {
            null
        }
        if (catalogResult != null && catalogResult.synced) return catalogResult

        val plainCandidate = fromExtensions ?: catalogResult
        if (plainCandidate == null && allowGenius) {
            return queryExtension(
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
                        queryExtension(
                            track, trackKey, "amll", DesktopBuiltinExtensions.id("amll"),
                            "spotify-lyrics", bypassHealth, timeoutMs, ctx,
                        )
                    }
                } else {
                    null
                }
                val spotifyDeferred = if (wantSpotify) {
                    async {
                        queryExtension(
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
            val waveResults = queryWave(track, trackKey, wave, wordMode = true, earlyExitOnSynced = false, bypassHealth, timeoutMs, ctx)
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
            val waveResults = queryWave(track, trackKey, wave, wordMode = false, earlyExitOnSynced = true, bypassHealth, timeoutMs, ctx)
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
            val waveResults = queryWave(track, trackKey, wave, wordMode = false, earlyExitOnSynced = true, bypassHealth, timeoutMs, ctx)
            for ((_, found) in waveResults) {
                if (found == null) continue
                if (found.synced) return found
                if (plainFallback == null) plainFallback = found
            }
        }
        return plainFallback
    }

    private suspend fun queryWave(
        track: DesktopAudioTrack,
        trackKey: String,
        wave: List<String>,
        wordMode: Boolean,
        earlyExitOnSynced: Boolean,
        bypassHealth: Boolean,
        timeoutMs: Long,
        ctx: DesktopLyricsLookupContext,
    ): List<Pair<String, DesktopLyrics?>> {
        if (wave.isEmpty()) return emptyList()
        if (wave.size == 1) {
            val id = wave[0]
            return listOf(id to queryProviderInWave(track, trackKey, id, wordMode, bypassHealth, timeoutMs, ctx))
        }
        return coroutineScope {
            val firstId = wave[0]
            val secondId = wave[1]
            val firstDeferred = async { queryProviderInWave(track, trackKey, firstId, wordMode, bypassHealth, timeoutMs, ctx) }
            val secondDeferred = async { queryProviderInWave(track, trackKey, secondId, wordMode, bypassHealth, timeoutMs, ctx) }
            val first = firstDeferred.await()
            val firstWins = first != null && (if (earlyExitOnSynced) first.synced else first.wordSynced)
            if (firstWins) {
                secondDeferred.cancel()
                listOf(firstId to first)
            } else {
                listOf(firstId to first, secondId to secondDeferred.await())
            }
        }
    }

    private suspend fun queryProviderInWave(
        track: DesktopAudioTrack,
        trackKey: String,
        providerId: String,
        wordMode: Boolean,
        bypassHealth: Boolean,
        timeoutMs: Long,
        ctx: DesktopLyricsLookupContext,
    ): DesktopLyrics? {
        if ((providerId == "spotify" || providerId == "amll") && track.id.isBlank()) return null
        val mode = when {
            providerId == "amll" && wordMode -> "spotify-lyrics"
            providerId == "netease" -> if (wordMode) "word" else "line"
            else -> null
        }
        return queryExtension(track, trackKey, providerId, toExtensionId(providerId), mode, bypassHealth, timeoutMs, ctx)
    }

    private suspend fun queryExtension(
        track: DesktopAudioTrack,
        trackKey: String,
        providerId: String,
        extensionId: String,
        mode: String?,
        bypassHealth: Boolean,
        timeoutMs: Long,
        ctx: DesktopLyricsLookupContext,
    ): DesktopLyrics? {
        if (!bypassHealth) {
            if (health.cooldownReason(providerId) != null) {
                ctx.checkedAny.set(true)
                ctx.hadTransientFailure.set(true)
                return null
            }
            if (health.isMissing(trackKey, providerId)) {
                ctx.checkedAny.set(true)
                return null
            }
        }
        ctx.checkedAny.set(true)
        val trackInfo = toExtensionTrackInfo(track)
        return try {
            val timed = withTimeoutOrNull(timeoutMs) {
                val resolved = if (extensions is DesktopExtensionHostImpl && mode != null) {
                    extensions.resolveLyricsWithMode(trackInfo, extensionId, mode)
                } else {
                    extensions.resolveLyrics(trackInfo, extensionId)
                }
                TimedValue(resolved)
            }
            if (timed == null) {
                ctx.hadTransientFailure.set(true)
                health.recordFailed(providerId, network = true)
                logger?.debug(LOG_TAG, "Lyrics provider $providerId timed out after ${timeoutMs}ms")
                return null
            }
            val result = timed.value
            if (result != null && result.lines.any { it.text.isNotBlank() }) {
                health.recordAnswered(providerId)
                mapExtensionLyricsResult(trackKey, result, trustedColors = providerId == "spotify")
            } else {
                val hostOutcome = (extensions as? DesktopExtensionHostImpl)?.lastOutcome(extensionId)
                when (hostOutcome) {
                    is Outcome.Network, is Outcome.ServerDown, is Outcome.RateLimited -> {
                        ctx.hadTransientFailure.set(true)
                        health.recordFailed(providerId, network = hostOutcome is Outcome.Network)
                    }
                    else -> {
                        health.recordAnswered(providerId)
                        health.recordMissing(trackKey, providerId)
                    }
                }
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ctx.hadTransientFailure.set(true)
            health.recordFailed(providerId, network = true)
            logger?.debug(LOG_TAG, "Lyrics provider $providerId failed: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private suspend fun queryCatalogLrcLib(
        track: DesktopAudioTrack,
        trackKey: String,
        timeoutMs: Long,
        ctx: DesktopLyricsLookupContext,
    ): DesktopLyrics? {
        if (track.title.isBlank() || track.artist.isBlank()) return null
        if (health.cooldownReason(CATALOG_LRCLIB_ID) != null) {
            ctx.checkedAny.set(true)
            ctx.hadTransientFailure.set(true)
            return null
        }
        ctx.checkedAny.set(true)
        return try {
            val cleanTitle = DesktopLyricsMatch.cleanTitle(track.title)
            val primaryArtist = track.artist.substringBefore(',').trim()
            val album = track.album.ifBlank { null }
            val timed = withTimeoutOrNull(timeoutMs) {
                TimedValue(withContext(dispatcher) { lrcLib.lyrics(cleanTitle, primaryArtist, album, track.durationMs) })
            }
            if (timed == null) {
                ctx.hadTransientFailure.set(true)
                health.recordFailed(CATALOG_LRCLIB_ID, network = true)
                logger?.debug(LOG_TAG, "Catalog LRCLIB timed out after ${timeoutMs}ms")
                return null
            }
            health.recordAnswered(CATALOG_LRCLIB_ID)
            val found = timed.value
            if (found == null || found.instrumental) return null
            val synced = found.synced?.takeIf { it.isNotBlank() }
            if (synced != null) {
                val lines = DesktopLyricsParsers.parseLrc(synced)
                if (lines.isNotEmpty()) {
                    return DesktopLyrics(
                        trackKey = trackKey,
                        provider = "LRCLIB",
                        synced = true,
                        wordSynced = lines.any { it.words.isNotEmpty() },
                        lines = lines,
                    )
                }
            }
            val plain = found.plain?.takeIf { it.isNotBlank() } ?: return null
            val lines = plain.lineSequence().map { DesktopLyricLine(0L, text = it) }.toList()
            if (lines.none { it.text.isNotBlank() }) null else DesktopLyrics(
                trackKey = trackKey,
                provider = "LRCLIB",
                synced = false,
                wordSynced = false,
                lines = lines,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ctx.hadTransientFailure.set(true)
            health.recordFailed(CATALOG_LRCLIB_ID, network = true)
            logger?.debug(LOG_TAG, "Catalog LRCLIB fallback failed: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private suspend fun maybeRomanize(track: DesktopAudioTrack, lyrics: DesktopLyrics): DesktopLyrics {
        if (!settingsStore.current().showLyricsRomanization) return lyrics
        val host = extensions as? DesktopExtensionHostImpl ?: return lyrics
        if (!host.hasRomanizer()) return lyrics
        val wanted = Romanize.wanted(lyrics.lines, { it.text }, { !it.romanization.isNullOrBlank() })
        if (wanted.isEmpty()) return lyrics
        val romanized = try {
            host.romanizeLyrics(toExtensionTrackInfo(track), lyrics.language, wanted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.debug(LOG_TAG, "Lyrics romanization failed: ${e.message ?: e.javaClass.simpleName}")
            emptyMap()
        }
        if (romanized.isEmpty()) return lyrics
        var changed = false
        val updatedLines = lyrics.lines.mapIndexed { idx, line ->
            val candidate = romanized[idx]?.takeIf {
                line.romanization.isNullOrBlank() &&
                    Romanize.needs(line.text) &&
                    DesktopLyricsMatch.key(it) != DesktopLyricsMatch.key(line.text)
            }
            if (candidate == null) line else {
                changed = true
                line.copy(romanization = candidate)
            }
        }
        return if (changed) lyrics.copy(lines = updatedLines) else lyrics
    }

    private fun toProviderId(extensionId: String): String =
        DesktopBuiltinExtensions.shortName(extensionId) ?: extensionId.removePrefix("ext:")

    private fun toExtensionId(providerId: String): String =
        if (providerId in DesktopBuiltinExtensions.SOURCES) DesktopBuiltinExtensions.id(providerId)
        else providerId.removePrefix("ext:")

    companion object {
        const val DEFAULT_PROVIDER_TIMEOUT_MS = 3_800L
        const val PINNED_PROVIDER_TIMEOUT_MS = 10_000L
        private const val WAVE_SIZE = 2
        private const val LOG_TAG = "DesktopLyrics"
        private const val LOCAL_PROVIDER_ID = "local"
        private const val CATALOG_LRCLIB_ID = "catalog:lrclib"
        private const val USER_AGENT = "Revera-Desktop/1.0 (https://revera.caruno.wtf/carunodev/Revera)"
        private val OPT_IN_PROVIDERS = setOf("netease", "genius")
        private val LINE_ONLY_PROVIDERS = setOf("lrclib")
        private val PLAIN_ONLY_PROVIDERS = setOf("genius")

        fun trackKeyOf(track: DesktopAudioTrack): String =
            track.id.ifBlank {
                track.uri.ifBlank {
                    "meta:${DesktopLyricsMatch.key(track.artist)}:${DesktopLyricsMatch.key(track.title)}:${track.durationMs}"
                }
            }
    }
}
