/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.myspoti.catalog.HttpFetch
import app.myspoti.catalog.LrcLib
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.Romanize
import app.myspoti.extensions.SafeNet
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.extensions.DesktopBuiltinExtensions
import app.revera.desktop.extensions.DesktopExtensionHostImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Desktop lyrics resolver implementing:
 * 1. Local `.lrc` sidecar next to local/downloaded audio files
 * 2. Memory + disk JSON cache (`paths.lyricsCacheDir`)
 * 3. Enabled lyrics extensions in `settings.lyricsOrder` (word-synced first when enabled)
 * 4. `:catalog` [LrcLib] fallback
 * Plus optional romanization via `Hook.LYRICS_ROMANIZE` extensions.
 */
class DesktopLyricsResolverImpl(
    paths: DesktopPaths,
    private val settingsStore: DesktopSettingsStore,
    private val extensions: DesktopExtensionHost,
    private val logger: DesktopLogger? = null,
    private val lrcLib: LrcLib = LrcLib(HttpFetch(SafeNet.client, USER_AGENT, paceMs = 250L)),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    clock: () -> Long = System::currentTimeMillis,
) : DesktopLyricsResolver {

    private val cache = DesktopLyricsCache(paths, logger, clock)
    private val health = DesktopLyricsHealth(clock)

    override suspend fun resolve(
        track: DesktopAudioTrack,
        preferredProvider: String?,
        forceRefresh: Boolean,
    ): DesktopLyrics? = withContext(dispatcher) {
        val trackKey = trackKeyOf(track)
        val pinned = preferredProvider?.trim()?.takeIf { it.isNotEmpty() }

        if (pinned == null || pinned == LOCAL_PROVIDER_ID) {
            loadLocalSidecar(track, trackKey)?.let { sidecar ->
                val enriched = maybeRomanize(track, sidecar)
                cache.putMemory(trackKey, enriched)
                return@withContext enriched
            }
            if (pinned == LOCAL_PROVIDER_ID) return@withContext null
        }

        if (pinned == null && !forceRefresh) {
            cached(trackKey)?.let { hit ->
                val enriched = maybeRomanize(track, hit)
                if (enriched !== hit) {
                    cache.put(trackKey, enriched)
                }
                return@withContext enriched
            }
        }

        val resolved = if (pinned != null) {
            resolveFromSpecificProvider(track, trackKey, pinned)
        } else {
            resolveAcrossProviders(track, trackKey, forceRefresh)
        } ?: return@withContext null

        val enriched = maybeRomanize(track, resolved)
        cache.put(trackKey, enriched)
        enriched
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
    }

    private suspend fun resolveFromSpecificProvider(
        track: DesktopAudioTrack,
        trackKey: String,
        providerId: String,
    ): DesktopLyrics? {
        val normalized = toProviderId(providerId)
        val extId = toExtensionId(normalized)
        val fromExt = queryExtension(track, trackKey, normalized, extId, mode = null, bypassHealth = true)
        if (fromExt != null) return fromExt
        if (normalized == "lrclib" || normalized == CATALOG_LRCLIB_ID) {
            return queryCatalogLrcLib(track, trackKey)
        }
        return null
    }

    private suspend fun resolveAcrossProviders(
        track: DesktopAudioTrack,
        trackKey: String,
        bypassHealth: Boolean,
    ): DesktopLyrics? {
        val settings = settingsStore.current()
        val order = settings.lyricsOrder
        val enabledProviderIds = extensions.lyricsSourceIds().map(::toProviderId).distinct()
        val ordered = DesktopLyricsOrder.sortByOrder(enabledProviderIds, order) { it }
        val filtered = ordered.filter { id ->
            if (id in OPT_IN_PROVIDERS) {
                DesktopLyricsOrder.shouldQueryOptIn(id, settings.lyricsExtraSources, order)
            } else {
                true
            }
        }

        val fromExtensions = if (settings.wordSyncedLyrics) {
            resolveWordSyncedFirst(track, trackKey, filtered, order, bypassHealth)
        } else {
            resolveInOrder(track, trackKey, filtered, bypassHealth)
        }
        if (fromExtensions != null) return fromExtensions

        if ("genius" in enabledProviderIds && "genius" !in filtered) {
            val lastResort = queryExtension(
                track,
                trackKey,
                "genius",
                DesktopBuiltinExtensions.id("genius"),
                mode = null,
                bypassHealth = bypassHealth,
            )
            if (lastResort != null) return lastResort
        }

        return queryCatalogLrcLib(track, trackKey)
    }

    private suspend fun resolveWordSyncedFirst(
        track: DesktopAudioTrack,
        trackKey: String,
        providers: List<String>,
        order: List<String>,
        bypassHealth: Boolean,
    ): DesktopLyrics? {
        val spotify = if ("spotify" in providers && track.id.isNotBlank()) {
            queryExtension(track, trackKey, "spotify", DesktopBuiltinExtensions.id("spotify"), null, bypassHealth)
        } else {
            null
        }
        if (spotify != null && spotify.wordSynced && DesktopLyricsOrder.spotifyWinsWordEarly(order)) {
            return spotify
        }

        val amll = if ("amll" in providers && track.id.isNotBlank()) {
            queryExtension(track, trackKey, "amll", DesktopBuiltinExtensions.id("amll"), "spotify-lyrics", bypassHealth)
        } else {
            null
        }
        if (amll != null && amll.wordSynced && DesktopLyricsOrder.amllWinsWordEarly(order, spotify?.wordSynced == true)) {
            val aligned = DesktopLyricsMatch.alignToReference(amll, spotify) ?: amll
            return aligned.copy(colors = spotify?.colors ?: aligned.colors)
        }

        val wordCandidates = ArrayList<Pair<String, DesktopLyrics?>>()
        wordCandidates.add("spotify" to spotify?.takeIf { it.wordSynced })
        wordCandidates.add("amll" to amll?.takeIf { it.wordSynced })

        val lineCandidates = ArrayList<Pair<String, DesktopLyrics?>>()
        if (spotify != null) lineCandidates.add("spotify" to spotify)

        for (providerId in providers) {
            if (providerId == "spotify" || providerId == "amll") continue
            val extId = toExtensionId(providerId)
            val mode = if (providerId == "netease") "word" else null
            val found = queryExtension(track, trackKey, providerId, extId, mode, bypassHealth) ?: continue
            if (found.wordSynced) {
                wordCandidates.add(providerId to found)
                if (DesktopLyricsOrder.rank(providerId, order) == 0) break
            } else {
                lineCandidates.add(providerId to found)
            }
        }

        val bestWord = DesktopLyricsOrder.pickPreferred(wordCandidates, order)
        if (bestWord != null) {
            val base = if (bestWord.first == "spotify") {
                bestWord.second
            } else {
                (DesktopLyricsMatch.alignToReference(bestWord.second, spotify) ?: bestWord.second)
                    .copy(colors = spotify?.colors ?: bestWord.second.colors)
            }
            val secondary = lineCandidates.firstOrNull { it.first != bestWord.first }?.second
            return DesktopLyricsMatch.carryExtras(base, secondary)
        }

        if (spotify != null && DesktopLyricsOrder.preferSpotifyOverLrclib(order)) {
            val other = lineCandidates.firstOrNull { it.first != "spotify" }?.second
            return DesktopLyricsMatch.carryExtras(spotify, other)
        }

        val syncedLines = lineCandidates.filter { it.second?.synced == true }
        DesktopLyricsOrder.pickPreferred(syncedLines, order)?.let { return it.second }
        return DesktopLyricsOrder.pickPreferred(lineCandidates, order)?.second ?: spotify
    }

    private suspend fun resolveInOrder(
        track: DesktopAudioTrack,
        trackKey: String,
        providers: List<String>,
        bypassHealth: Boolean,
    ): DesktopLyrics? {
        var plainFallback: DesktopLyrics? = null
        for (providerId in providers) {
            val extId = toExtensionId(providerId)
            val mode = if (providerId == "netease") "line" else null
            val found = queryExtension(track, trackKey, providerId, extId, mode, bypassHealth) ?: continue
            if (found.synced) return found
            if (plainFallback == null) plainFallback = found
        }
        return plainFallback
    }

    private suspend fun queryExtension(
        track: DesktopAudioTrack,
        trackKey: String,
        providerId: String,
        extensionId: String,
        mode: String?,
        bypassHealth: Boolean,
    ): DesktopLyrics? {
        if (!bypassHealth) {
            if (health.cooldownReason(providerId) != null) return null
            if (health.isMissing(trackKey, providerId)) return null
        }
        val trackInfo = toTrackInfo(track)
        return try {
            val result = if (extensions is DesktopExtensionHostImpl && mode != null) {
                extensions.resolveLyricsWithMode(trackInfo, extensionId, mode)
            } else {
                extensions.resolveLyrics(trackInfo, extensionId)
            }
            if (result != null && result.lines.any { it.text.isNotBlank() }) {
                health.recordAnswered(providerId)
                fromLyricsResult(trackKey, result, trustedColors = providerId == "spotify")
            } else {
                val hostOutcome = (extensions as? DesktopExtensionHostImpl)?.lastOutcome(extensionId)
                when (hostOutcome) {
                    is Outcome.Network, is Outcome.ServerDown, is Outcome.RateLimited -> {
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
            health.recordFailed(providerId, network = true)
            logger?.debug(LOG_TAG, "Lyrics provider $providerId failed: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private suspend fun queryCatalogLrcLib(track: DesktopAudioTrack, trackKey: String): DesktopLyrics? {
        if (track.title.isBlank() || track.artist.isBlank()) return null
        if (health.cooldownReason(CATALOG_LRCLIB_ID) != null) return null
        return try {
            val cleanTitle = DesktopLyricsMatch.cleanTitle(track.title)
            val primaryArtist = track.artist.substringBefore(',').trim()
            val found = lrcLib.lyrics(cleanTitle, primaryArtist, track.album.ifBlank { null }, track.durationMs)
            health.recordAnswered(CATALOG_LRCLIB_ID)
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
            host.romanizeLyrics(toTrackInfo(track), lyrics.language, wanted)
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
            if (candidate == null) {
                line
            } else {
                changed = true
                line.copy(romanization = candidate)
            }
        }
        return if (changed) lyrics.copy(lines = updatedLines) else lyrics
    }

    private fun loadLocalSidecar(track: DesktopAudioTrack, trackKey: String): DesktopLyrics? {
        val localPath = track.localPath?.takeIf { it.isNotBlank() } ?: return null
        val audioFile = File(localPath)
        val parent = audioFile.parentFile ?: return null
        val baseName = audioFile.nameWithoutExtension
        val direct = File(parent, "$baseName.lrc")
        val sidecar = if (direct.isFile) {
            direct
        } else {
            parent.listFiles { f ->
                f.isFile && f.extension.equals("lrc", ignoreCase = true) &&
                    f.nameWithoutExtension.equals(baseName, ignoreCase = true)
            }?.firstOrNull()
        } ?: return null

        val content = runCatching { sidecar.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val syncedLines = DesktopLyricsParsers.parseLrc(content)
        if (syncedLines.isNotEmpty()) {
            return DesktopLyrics(
                trackKey = trackKey,
                provider = "Local LRC",
                synced = true,
                wordSynced = syncedLines.any { it.words.isNotEmpty() },
                lines = syncedLines,
            )
        }
        val plainLines = content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { DesktopLyricLine(0L, text = it) }
            .toList()
        if (plainLines.isEmpty()) return null
        return DesktopLyrics(
            trackKey = trackKey,
            provider = "Local LRC",
            synced = false,
            wordSynced = false,
            lines = plainLines,
        )
    }

    private fun toProviderId(extensionId: String): String =
        DesktopBuiltinExtensions.shortName(extensionId) ?: extensionId.removePrefix("ext:")

    private fun toExtensionId(providerId: String): String =
        if (providerId in DesktopBuiltinExtensions.SOURCES) {
            DesktopBuiltinExtensions.id(providerId)
        } else {
            providerId.removePrefix("ext:")
        }

    private fun fromLyricsResult(
        trackKey: String,
        result: LyricsResult,
        trustedColors: Boolean,
    ): DesktopLyrics {
        val lines = result.lines.map { line ->
            DesktopLyricLine(
                startMs = if (result.synced) line.startMs else 0L,
                endMs = if (result.synced) line.endMs else null,
                text = line.text,
                words = if (result.synced) {
                    line.words.orEmpty().map { w -> DesktopLyricWord(w.startMs, w.endMs, w.text) }
                } else {
                    emptyList()
                },
                translation = line.translation,
                romanization = line.romanization,
                voice = line.voice,
                background = line.background,
            )
        }
        return DesktopLyrics(
            trackKey = trackKey,
            provider = result.provider,
            synced = result.synced,
            wordSynced = result.synced && lines.any { it.words.isNotEmpty() },
            lines = lines,
            language = result.language,
            translationLanguage = result.translationLanguage,
            colors = result.colors?.takeIf { trustedColors && it.size == 3 },
        )
    }

    private fun toTrackInfo(track: DesktopAudioTrack): TrackInfo = TrackInfo(
        id = track.id,
        uri = track.uri,
        title = track.title,
        artist = track.artist,
        artists = track.artists.ifEmpty { if (track.artist.isBlank()) emptyList() else listOf(track.artist) },
        album = track.album,
        durationMs = track.durationMs,
        isrc = track.isrc,
        cover = track.coverUrl,
    )

    companion object {
        private const val LOG_TAG = "DesktopLyrics"
        private const val LOCAL_PROVIDER_ID = "local"
        private const val CATALOG_LRCLIB_ID = "catalog:lrclib"
        private const val USER_AGENT = "Revera-Desktop/1.0 (https://revera.caruno.wtf/carunodev/Revera)"
        private val OPT_IN_PROVIDERS = setOf("netease", "genius")

        fun trackKeyOf(track: DesktopAudioTrack): String =
            track.id.ifBlank {
                track.uri.ifBlank {
                    "meta:${DesktopLyricsMatch.key(track.artist)}:${DesktopLyricsMatch.key(track.title)}:${track.durationMs}"
                }
            }
    }
}
