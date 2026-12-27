/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.catalog.LrcLib
import app.myspoti.extensions.Outcome
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.extensions.DesktopBuiltinExtensions
import app.revera.desktop.extensions.DesktopExtensionHostImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Executes individual lyrics provider queries, 2-wide concurrent waves with early exit,
 * pinned single-provider lookups, and `:catalog` [LrcLib] fallback requests.
 */
internal class DesktopLyricsProviderRunner(
    private val settingsStore: DesktopSettingsStore,
    private val extensions: DesktopExtensionHost,
    private val health: DesktopLyricsHealth,
    private val lrcLib: LrcLib,
    private val logger: DesktopLogger?,
    private val dispatcher: CoroutineDispatcher,
    private val pinnedProviderTimeoutMs: Long,
) {
    private class TimedValue<out T>(val value: T)

    fun toProviderId(extensionId: String): String =
        DesktopBuiltinExtensions.shortName(extensionId) ?: extensionId.removePrefix("ext:")

    fun toExtensionId(providerId: String): String =
        if (providerId in DesktopBuiltinExtensions.SOURCES) DesktopBuiltinExtensions.id(providerId)
        else providerId.removePrefix("ext:")

    suspend fun resolveFromSpecificProvider(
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

    suspend fun queryWave(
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

    suspend fun queryExtension(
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

    suspend fun queryCatalogLrcLib(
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

    companion object {
        private const val LOG_TAG = "DesktopLyrics"
        private const val CATALOG_LRCLIB_ID = "catalog:lrclib"
    }
}
