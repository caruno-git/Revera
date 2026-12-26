/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import app.revera.desktop.contracts.DesktopLyricsTranslationNotice
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.lyrics.DesktopLyricTranslate
import app.revera.desktop.lyrics.DesktopLyricsTranslateConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.Locale

/**
 * Owns lyrics resolution state, explicit provider selection persistence, and automatic/on-demand
 * line translation synced to `DesktopSettings`.
 */
internal class DesktopLyricsStateController(
    private val settingsStore: DesktopSettingsStore,
    private val lyricsResolver: DesktopLyricsResolver,
    private val logger: DesktopLogger,
    private val scope: CoroutineScope,
    private val translationDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val translateLines: ((List<String>, String) -> DesktopLyricTranslate.Result?)? = null,
    private val translateLinesWithConfig: (List<String>, String, DesktopLyricsTranslateConfig) -> DesktopLyricTranslate.Result? =
        DesktopLyricTranslate::translateLines,
    private val systemLocaleProvider: () -> Locale = Locale::getDefault,
) : Closeable {

    private data class TranslationSettingsKey(
        val enabled: Boolean,
        val translateLang: String,
        val appLang: String,
        val provider: DesktopLyricsTranslateProvider,
        val aiBaseUrl: String,
        val aiModel: String,
        val aiApiKey: String,
        val uncensoredSlang: Boolean,
    )

    private val _lyrics = MutableStateFlow<DesktopLyricsState>(DesktopLyricsState.Idle)
    val lyrics: StateFlow<DesktopLyricsState> = _lyrics.asStateFlow()

    private var lyricsJob: Job? = null
    private var translateJob: Job? = null
    private var settingsJob: Job? = null
    private var lastLyricsTrackKey: String? = null
    private var lastTrackTitle: String = ""
    private var lastTrackArtist: String = ""
    private var lastTranslationSignature: String? = null

    init {
        observeTranslationSettings()
    }

    fun onTrackChanged(track: DesktopAudioTrack?) {
        if (track == null || track.isLive || track.source == DesktopTrackSource.LIVE_RADIO) {
            clearToIdle()
            return
        }
        val key = trackStateKey(track)
        if (key == lastLyricsTrackKey) return
        lastLyricsTrackKey = key
        loadFor(track, preferredProvider = null, forceRefresh = false)
    }

    fun refresh(track: DesktopAudioTrack?, preferredProvider: String?, force: Boolean) {
        if (track == null || track.isLive || track.source == DesktopTrackSource.LIVE_RADIO) {
            clearToIdle()
            return
        }
        lastLyricsTrackKey = trackStateKey(track)
        loadFor(track, preferredProvider = preferredProvider, forceRefresh = force)
    }

    fun clearToIdle() {
        lyricsJob?.cancel()
        translateJob?.cancel()
        lastLyricsTrackKey = null
        lastTrackTitle = ""
        lastTrackArtist = ""
        lastTranslationSignature = null
        _lyrics.value = DesktopLyricsState.Idle
    }

    override fun close() {
        lyricsJob?.cancel()
        translateJob?.cancel()
        settingsJob?.cancel()
    }

    private fun observeTranslationSettings() {
        settingsJob = scope.launch {
            settingsStore.settings
                .map {
                    TranslationSettingsKey(
                        enabled = it.showLyricsTranslation,
                        translateLang = it.lyricsTranslateLanguage,
                        appLang = it.language,
                        provider = it.lyricsTranslateProvider,
                        aiBaseUrl = it.lyricsAiBaseUrl,
                        aiModel = it.lyricsAiModel,
                        aiApiKey = it.lyricsAiApiKey,
                        uncensoredSlang = it.lyricsAllowUncensoredSlang,
                    )
                }
                .distinctUntilChanged()
                .collect { key ->
                    val current = _lyrics.value as? DesktopLyricsState.Loaded ?: return@collect
                    if (!key.enabled) {
                        translateJob?.cancel()
                        if (current.translating || current.translationNotice != null) {
                            _lyrics.value = current.copy(translating = false, translationNotice = null)
                        }
                        return@collect
                    }
                    val target = DesktopLyricTranslate.resolveTargetLanguage(
                        lyricsTranslateLanguage = key.translateLang,
                        appLanguage = key.appLang,
                        systemLocale = systemLocaleProvider(),
                    )
                    val config = buildTranslateConfig(settingsStore.current())
                    val targetTag = DesktopLyricTranslate.translatorTag(target)
                    val signature = "$targetTag|${config.cacheSignature()}"
                    if (lastTranslationSignature == signature &&
                        current.translationLanguage != null &&
                        DesktopLyricTranslate.translatorTag(current.translationLanguage) == targetTag &&
                        current.translatedLines != null
                    ) {
                        return@collect
                    }
                    translateCurrent(current, target, config)
                }
        }
    }

    private fun loadFor(track: DesktopAudioTrack, preferredProvider: String?, forceRefresh: Boolean) {
        lyricsJob?.cancel()
        translateJob?.cancel()
        val key = trackStateKey(track)
        val pinned = normalizePreferredProvider(preferredProvider)
        lastTrackTitle = track.title
        lastTrackArtist = track.artist
        lastTranslationSignature = null
        _lyrics.value = DesktopLyricsState.Loading(trackKey = key, selectedProvider = pinned)
        lyricsJob = scope.launch {
            try {
                val found = lyricsResolver.resolve(track, pinned, forceRefresh)
                if (found != null) {
                    val loaded = DesktopLyricsState.Loaded(
                        lyrics = found,
                        availableProviders = lyricsResolver.availableProviders(),
                        selectedProvider = pinned,
                    )
                    _lyrics.value = loaded
                    val settings = settingsStore.current()
                    if (settings.showLyricsTranslation) {
                        val target = DesktopLyricTranslate.resolveTargetLanguage(
                            lyricsTranslateLanguage = settings.lyricsTranslateLanguage,
                            appLanguage = settings.language,
                            systemLocale = systemLocaleProvider(),
                        )
                        translateCurrent(loaded, target, buildTranslateConfig(settings))
                    }
                } else {
                    val reason = if (pinned != null) {
                        "No lyrics found on $pinned"
                    } else {
                        "No lyrics found across enabled providers"
                    }
                    _lyrics.value = DesktopLyricsState.Unavailable(
                        trackKey = key,
                        reason = reason,
                        selectedProvider = pinned,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _lyrics.value = DesktopLyricsState.Unavailable(
                    trackKey = key,
                    reason = e.message ?: "Lyrics lookup failed",
                    selectedProvider = pinned,
                )
            }
        }
    }

    private fun translateCurrent(
        state: DesktopLyricsState.Loaded,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ) {
        val lyrics = state.lyrics
        if (lyrics.lines.none { DesktopLyricTranslate.isTranslatableLine(it.text) }) return

        val cacheKey = DesktopLyricTranslate.cacheKey(lyrics, targetLang, config)
        val signature = "${DesktopLyricTranslate.translatorTag(targetLang)}|${config.cacheSignature()}"
        DesktopLyricTranslate.cached(cacheKey)?.let { hit ->
            lastTranslationSignature = signature
            val changed = DesktopLyricTranslate.hasChanges(lyrics.lines.map { it.text }, hit.lines)
            _lyrics.value = state.copy(
                translating = false,
                translatedLines = hit.lines.takeIf { changed },
                translationLanguage = targetLang.takeIf { changed },
                translationNotice = if (changed) null else DesktopLyricsTranslationNotice.UNCHANGED,
            )
            return
        }

        translateJob?.cancel()
        _lyrics.value = state.copy(translating = true, translationNotice = null)
        translateJob = scope.launch {
            try {
                val lines = lyrics.lines.map { it.text }
                val translated = withContext(translationDispatcher) {
                    resolveTranslations(lyrics, lines, targetLang, config)
                }
                val latest = _lyrics.value as? DesktopLyricsState.Loaded ?: return@launch
                if (latest.lyrics != lyrics) return@launch
                if (translated == null) {
                    _lyrics.value = latest.copy(
                        translating = false,
                        translatedLines = null,
                        translationLanguage = null,
                        translationNotice = DesktopLyricsTranslationNotice.UNAVAILABLE,
                    )
                    return@launch
                }
                DesktopLyricTranslate.putCached(cacheKey, translated)
                lastTranslationSignature = signature
                val changed = DesktopLyricTranslate.hasChanges(lines, translated.lines)
                _lyrics.value = latest.copy(
                    translating = false,
                    translatedLines = translated.lines.takeIf { changed },
                    translationLanguage = targetLang.takeIf { changed },
                    translationNotice = if (changed) null else DesktopLyricsTranslationNotice.UNCHANGED,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Lyrics translation failed: ${e.message ?: e.javaClass.simpleName}")
                val latest = _lyrics.value as? DesktopLyricsState.Loaded ?: return@launch
                if (latest.lyrics != lyrics) return@launch
                _lyrics.value = latest.copy(
                    translating = false,
                    translationNotice = DesktopLyricsTranslationNotice.UNAVAILABLE,
                )
            }
        }
    }

    private fun resolveTranslations(
        lyrics: DesktopLyrics,
        lines: List<String>,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ): DesktopLyricTranslate.Result? {
        val own = DesktopLyricTranslate.sourceTranslationsFor(lyrics, targetLang)
        if (own != null) {
            val missing = lines.indices.filter { own[it] == null && DesktopLyricTranslate.isTranslatableLine(lines[it]) }
            val filled = if (missing.isEmpty()) {
                emptyMap()
            } else {
                invokeTranslate(missing.map { lines[it] }, targetLang, config)?.lines?.let { out ->
                    val map = HashMap<Int, String>(out.size)
                    val count = minOf(missing.size, out.size)
                    for (i in 0 until count) map[missing[i]] = out[i]
                    map
                } ?: emptyMap()
            }
            val combined = List(lines.size) { idx -> own[idx] ?: filled[idx].orEmpty() }
            return DesktopLyricTranslate.Result(combined, lyrics.language)
        }
        return invokeTranslate(lines, targetLang, config)
    }

    private fun invokeTranslate(
        lines: List<String>,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ): DesktopLyricTranslate.Result? =
        translateLines?.invoke(lines, targetLang) ?: translateLinesWithConfig(lines, targetLang, config)

    private fun buildTranslateConfig(settings: DesktopSettings): DesktopLyricsTranslateConfig =
        DesktopLyricsTranslateConfig(
            provider = settings.lyricsTranslateProvider,
            aiBaseUrl = settings.lyricsAiBaseUrl,
            aiModel = settings.lyricsAiModel,
            aiApiKey = settings.lyricsAiApiKey,
            uncensoredSlang = settings.lyricsAllowUncensoredSlang,
            trackTitle = lastTrackTitle,
            trackArtist = lastTrackArtist,
        )

    private fun normalizePreferredProvider(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.equals("auto", ignoreCase = true)) null else trimmed
    }

    private fun trackStateKey(track: DesktopAudioTrack): String =
        "${track.id}:${track.title}:${track.artist}"

    companion object {
        private const val TAG = "DesktopLyricsState"
    }
}
