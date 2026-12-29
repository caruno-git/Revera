/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.catalog.HttpFetch
import app.myspoti.catalog.LrcLib
import app.myspoti.extensions.Romanize
import app.myspoti.extensions.SafeNet
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.extensions.DesktopExtensionHostImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    lrcLib: LrcLib = LrcLib(HttpFetch(SafeNet.client, USER_AGENT, paceMs = 250L)),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    clock: () -> Long = System::currentTimeMillis,
    private val providerTimeoutMs: Long = DEFAULT_PROVIDER_TIMEOUT_MS,
    pinnedProviderTimeoutMs: Long = PINNED_PROVIDER_TIMEOUT_MS,
) : DesktopLyricsResolver {

    private val cache = DesktopLyricsCache(paths, logger, clock)
    private val health = DesktopLyricsHealth(clock)
    private val singleFlight = DesktopLyricsSingleFlight(dispatcher)
    private val runner = DesktopLyricsProviderRunner(
        settingsStore = settingsStore,
        extensions = extensions,
        health = health,
        lrcLib = lrcLib,
        logger = logger,
        dispatcher = dispatcher,
        pinnedProviderTimeoutMs = pinnedProviderTimeoutMs,
    )
    private val waveStrategy = DesktopLyricsWaveStrategy(
        settingsStore = settingsStore,
        extensions = extensions,
        health = health,
        runner = runner,
    )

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
            val resolved = runner.resolveFromSpecificProvider(track, trackKey, pinned) ?: return@withContext null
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
        val mapped = extensions.lyricsSourceIds().map(runner::toProviderId).distinct()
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
        val resolved = waveStrategy.resolveAcrossProviders(track, trackKey, bypassHealth, providerTimeoutMs, ctx)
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

    companion object {
        const val DEFAULT_PROVIDER_TIMEOUT_MS = 3_800L
        const val PINNED_PROVIDER_TIMEOUT_MS = 10_000L
        private const val LOG_TAG = "DesktopLyrics"
        private const val LOCAL_PROVIDER_ID = "local"
        private const val USER_AGENT = "Revera-Desktop/1.0 (https://revera.caruno.wtf/carunodev/Revera)"

        fun trackKeyOf(track: DesktopAudioTrack): String =
            track.id.ifBlank {
                track.uri.ifBlank {
                    "meta:${DesktopLyricsMatch.key(track.artist)}:${DesktopLyricsMatch.key(track.title)}:${track.durationMs}"
                }
            }
    }
}
