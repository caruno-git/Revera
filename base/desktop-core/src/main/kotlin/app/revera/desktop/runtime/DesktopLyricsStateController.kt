/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopLyrics
import app.revera.desktop.contracts.DesktopLyricsResolver
import app.revera.desktop.contracts.DesktopLyricsState
import app.revera.desktop.contracts.DesktopLyricsTranslateProvider
import app.revera.desktop.contracts.DesktopLyricsTranslationNotice
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.lyrics.DesktopLyricTranslate
import app.revera.desktop.lyrics.DesktopLyricsTranslateConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns lyrics resolution state, explicit provider selection persistence, automatic/on-demand
 * line translation synced to `DesktopSettings`, and background queue prefetch/pre-translation.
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
    private val queuePrefetchDebounceMs: Long = DEFAULT_QUEUE_PREFETCH_DEBOUNCE_MS,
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

    private data class TranslationOutcome(
        val result: DesktopLyricTranslate.Result?,
        val error: Exception? = null,
    )

    private val _lyrics = MutableStateFlow<DesktopLyricsState>(DesktopLyricsState.Idle)
    val lyrics: StateFlow<DesktopLyricsState> = _lyrics.asStateFlow()

    @Volatile private var lyricsJob: Job? = null
    @Volatile private var translateJob: Job? = null
    private var settingsJob: Job? = null
    private var queuePrefetchJob: Job? = null
    private var lastLyricsTrackKey: String? = null
    @Volatile private var lastTrackTitle: String = ""
    @Volatile private var lastTrackArtist: String = ""
    private var lastTranslationSignature: String? = null
    @Volatile private var latestUpcomingTracks: List<DesktopAudioTrack> = emptyList()
    private var lastQueuePrefetchSignature: String? = null
    private val prefetchLock = Any()

    // Decoupled from queuePrefetchJob so a track skip can join an in-flight background translation.
    private val inFlightJob = SupervisorJob(scope.coroutineContext[Job])
    private val inFlightScope = CoroutineScope(inFlightJob + translationDispatcher)
    private val inFlightTranslations = ConcurrentHashMap<String, Deferred<TranslationOutcome>>()

    init {
        observeTranslationSettings()
    }

    fun onTrackChanged(track: DesktopAudioTrack?) {
        if (track == null || isLiveTrack(track)) {
            clearToIdle()
            return
        }
        val key = trackStateKey(track)
        if (key == lastLyricsTrackKey) return
        lastLyricsTrackKey = key
        loadFor(track, preferredProvider = null, forceRefresh = false)
    }

    fun onPlaybackStateChanged(state: DesktopPlaybackState) {
        onTrackChanged(state.currentTrack)
        val current = state.currentTrack
        if (current == null || isLiveTrack(current)) return
        if (state.isBuffering) {
            cancelQueuePrefetch()
            return
        }
        updateUpcomingQueue(state)
    }

    fun refresh(track: DesktopAudioTrack?, preferredProvider: String?, force: Boolean) {
        if (track == null || isLiveTrack(track)) {
            clearToIdle()
            return
        }
        lastLyricsTrackKey = trackStateKey(track)
        loadFor(track, preferredProvider = preferredProvider, forceRefresh = force)
    }

    fun clearToIdle() {
        lyricsJob?.cancel()
        translateJob?.cancel()
        cancelQueuePrefetch()
        lastLyricsTrackKey = null
        lastTrackTitle = ""
        lastTrackArtist = ""
        lastTranslationSignature = null
        _lyrics.value = DesktopLyricsState.Idle
    }

    override fun close() {
        lyricsJob?.cancel()
        translateJob?.cancel()
        cancelQueuePrefetch()
        settingsJob?.cancel()
        inFlightJob.cancel()
        inFlightTranslations.clear()
    }

    private fun observeTranslationSettings() {
        settingsJob = scope.launch {
            settingsStore.settings
                .map(::translationSettingsKey)
                .distinctUntilChanged()
                .collect { key ->
                    val current = _lyrics.value as? DesktopLyricsState.Loaded
                    if (!key.enabled) {
                        translateJob?.cancel()
                        if (current != null && (current.translating || current.translationNotice != null)) {
                            _lyrics.value = current.copy(translating = false, translationNotice = null)
                        }
                        cancelQueueTranslationPrefetchIfEnabled(key)
                        return@collect
                    }
                    val target = resolveTargetLanguage(key)
                    val config = buildTranslateConfig(key, lastTrackTitle, lastTrackArtist)
                    val targetTag = DesktopLyricTranslate.translatorTag(target)
                    val signature = translationSignature(target, config)
                    if (current != null && !(
                            lastTranslationSignature == signature &&
                                current.translationLanguage != null &&
                                DesktopLyricTranslate.translatorTag(current.translationLanguage) == targetTag &&
                                current.translatedLines != null
                            )
                    ) {
                        translateCurrent(current, target, config)
                    }
                    rescheduleQueuePrefetchForSettings(key)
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
                    val settingsKey = translationSettingsKey(settingsStore.current())
                    if (settingsKey.enabled) {
                        val target = resolveTargetLanguage(settingsKey)
                        val config = buildTranslateConfig(settingsKey, track.title, track.artist)
                        val cachedState = tryApplyCachedTranslation(loaded, target, config)
                        if (cachedState != null) {
                            _lyrics.value = cachedState
                            return@launch
                        }
                        _lyrics.value = loaded
                        translateCurrent(loaded, target, config)
                    } else {
                        _lyrics.value = loaded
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

        tryApplyCachedTranslation(state, targetLang, config)?.let { cachedState ->
            _lyrics.value = cachedState
            return
        }

        val cacheKey = DesktopLyricTranslate.cacheKey(lyrics, targetLang, config)
        val signature = translationSignature(targetLang, config)
        translateJob?.cancel()
        _lyrics.value = state.copy(translating = true, translationNotice = null)
        translateJob = scope.launch {
            try {
                val lines = lyrics.lines.map { it.text }
                val outcome = getOrStartTranslation(cacheKey, lyrics, lines, targetLang, config).await()
                val latest = _lyrics.value as? DesktopLyricsState.Loaded ?: return@launch
                if (latest.lyrics != lyrics) return@launch
                outcome.error?.let { err ->
                    markTranslationError(latest, err)
                    return@launch
                }
                val translated = outcome.result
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
                _lyrics.value = applyCachedTranslation(latest, translated, targetLang)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val latest = _lyrics.value as? DesktopLyricsState.Loaded ?: return@launch
                if (latest.lyrics != lyrics) return@launch
                markTranslationError(latest, e)
            }
        }
    }

    private fun markTranslationError(latest: DesktopLyricsState.Loaded, error: Exception) {
        logger.debug(TAG, "Lyrics translation failed: ${error.message ?: error.javaClass.simpleName}")
        _lyrics.value = latest.copy(
            translating = false,
            translationNotice = DesktopLyricsTranslationNotice.UNAVAILABLE,
        )
    }

    private fun updateUpcomingQueue(state: DesktopPlaybackState) {
        val upcoming = selectUpcomingTracks(state)
        if (upcoming.isEmpty()) {
            cancelQueuePrefetch()
            return
        }
        val key = translationSettingsKey(settingsStore.current())
        val signature = queuePrefetchSignature(upcoming, key)
        val transition = synchronized(prefetchLock) {
            latestUpcomingTracks = upcoming
            replacePrefetchJobLocked(upcoming, signature)
        } ?: return
        transition.first?.cancel()
        transition.second.start()
    }

    private fun rescheduleQueuePrefetchForSettings(key: TranslationSettingsKey) {
        val transition = synchronized(prefetchLock) {
            val upcoming = latestUpcomingTracks
            if (upcoming.isEmpty()) return
            replacePrefetchJobLocked(upcoming, queuePrefetchSignature(upcoming, key))
        } ?: return
        transition.first?.cancel()
        transition.second.start()
    }

    private fun replacePrefetchJobLocked(
        upcoming: List<DesktopAudioTrack>,
        signature: String,
    ): Pair<Job?, Job>? {
        if (signature == lastQueuePrefetchSignature) return null
        lastQueuePrefetchSignature = signature
        val prev = queuePrefetchJob
        val created = scope.launch(start = CoroutineStart.LAZY) { prefetchUpcoming(upcoming) }
        queuePrefetchJob = created
        return prev to created
    }

    private fun selectUpcomingTracks(state: DesktopPlaybackState): List<DesktopAudioTrack> {
        val queue = state.queue
        if (queue.isEmpty()) return emptyList()
        val startIndex = if (state.queueIndex >= 0) state.queueIndex + 1 else 0
        if (startIndex >= queue.size) return emptyList()

        val seenKeys = HashSet<String>(MAX_PREFETCH_UPCOMING_TRACKS + 1)
        state.currentTrack?.let { seenKeys.add(trackStateKey(it)) }

        val upcoming = ArrayList<DesktopAudioTrack>(MAX_PREFETCH_UPCOMING_TRACKS)
        for (idx in startIndex until queue.size) {
            val candidate = queue[idx]
            if (isLiveTrack(candidate) || candidate.title.isBlank()) continue
            if (!seenKeys.add(trackStateKey(candidate))) continue
            upcoming.add(candidate)
            if (upcoming.size >= MAX_PREFETCH_UPCOMING_TRACKS) break
        }
        return upcoming
    }

    private fun cancelQueuePrefetch() {
        val toCancel = synchronized(prefetchLock) {
            latestUpcomingTracks = emptyList()
            lastQueuePrefetchSignature = null
            val job = queuePrefetchJob
            queuePrefetchJob = null
            job
        }
        toCancel?.cancel()
    }

    private fun cancelQueueTranslationPrefetchIfEnabled(disabledKey: TranslationSettingsKey) {
        val toCancel = synchronized(prefetchLock) {
            val upcoming = latestUpcomingTracks
            if (upcoming.isEmpty()) return
            val offSignature = queuePrefetchSignature(upcoming, disabledKey)
            if (lastQueuePrefetchSignature == offSignature) {
                null
            } else {
                lastQueuePrefetchSignature = offSignature
                val job = queuePrefetchJob
                queuePrefetchJob = null
                job
            }
        }
        toCancel?.cancel()
    }

    private suspend fun prefetchUpcoming(tracks: List<DesktopAudioTrack>) {
        if (queuePrefetchDebounceMs > 0L) delay(queuePrefetchDebounceMs)
        withTimeoutOrNull(CURRENT_TRACK_PRIORITY_WAIT_MS) {
            lyricsJob?.join()
            translateJob?.join()
        }
        withContext(translationDispatcher) {
            for (nextTrack in tracks) {
                currentCoroutineContext().ensureActive()
                prefetchSingleTrack(nextTrack)
            }
        }
    }

    private suspend fun prefetchSingleTrack(nextTrack: DesktopAudioTrack) {
        try {
            val found = lyricsResolver.resolve(nextTrack, preferredProvider = null, forceRefresh = false) ?: return
            val settingsKey = translationSettingsKey(settingsStore.current())
            if (!settingsKey.enabled) return
            if (found.lines.none { DesktopLyricTranslate.isTranslatableLine(it.text) }) return

            val targetLang = resolveTargetLanguage(settingsKey)
            val config = buildTranslateConfig(settingsKey, nextTrack.title, nextTrack.artist)
            val cacheKey = DesktopLyricTranslate.cacheKey(found, targetLang, config)
            if (DesktopLyricTranslate.cached(cacheKey) != null) return

            val lines = found.lines.map { it.text }
            val outcome = getOrStartTranslation(cacheKey, found, lines, targetLang, config).await()
            outcome.error?.let { err ->
                logger.debug(
                    TAG,
                    "Queue pre-translation failed for '${nextTrack.title}': ${err.message ?: err.javaClass.simpleName}",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(
                TAG,
                "Queue lyrics prefetch failed for '${nextTrack.title}': ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    private fun getOrStartTranslation(
        cacheKey: String,
        lyrics: DesktopLyrics,
        lines: List<String>,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ): Deferred<TranslationOutcome> {
        if (!inFlightJob.isActive) throw CancellationException("Lyrics controller closed")
        while (inFlightJob.isActive) {
            inFlightTranslations[cacheKey]?.let { existing ->
                if (!existing.isCancelled) return existing
                inFlightTranslations.remove(cacheKey, existing)
            }
            val created = inFlightScope.async(translationDispatcher, CoroutineStart.LAZY) {
                try {
                    val translated = resolveTranslations(lyrics, lines, targetLang, config)
                    if (translated != null) DesktopLyricTranslate.putCached(cacheKey, translated)
                    TranslationOutcome(result = translated)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    TranslationOutcome(result = null, error = e)
                }
            }
            val raced = inFlightTranslations.putIfAbsent(cacheKey, created)
            if (raced == null) {
                created.invokeOnCompletion { inFlightTranslations.remove(cacheKey, created) }
                created.start()
                return created
            }
            created.cancel()
            if (!raced.isCancelled) return raced
        }
        throw CancellationException("Lyrics controller closed")
    }

    private fun tryApplyCachedTranslation(
        state: DesktopLyricsState.Loaded,
        targetLang: String,
        config: DesktopLyricsTranslateConfig,
    ): DesktopLyricsState.Loaded? {
        if (state.lyrics.lines.none { DesktopLyricTranslate.isTranslatableLine(it.text) }) return null
        val cacheKey = DesktopLyricTranslate.cacheKey(state.lyrics, targetLang, config)
        val hit = DesktopLyricTranslate.cached(cacheKey) ?: return null
        lastTranslationSignature = translationSignature(targetLang, config)
        return applyCachedTranslation(state, hit, targetLang)
    }

    private fun applyCachedTranslation(
        state: DesktopLyricsState.Loaded,
        translated: DesktopLyricTranslate.Result,
        targetLang: String,
    ): DesktopLyricsState.Loaded {
        val changed = DesktopLyricTranslate.hasChanges(state.lyrics.lines.map { it.text }, translated.lines)
        return state.copy(
            translating = false,
            translatedLines = translated.lines.takeIf { changed },
            translationLanguage = targetLang.takeIf { changed },
            translationNotice = if (changed) null else DesktopLyricsTranslationNotice.UNCHANGED,
        )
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

    private fun translationSettingsKey(settings: DesktopSettings): TranslationSettingsKey =
        TranslationSettingsKey(
            enabled = settings.showLyricsTranslation,
            translateLang = settings.lyricsTranslateLanguage,
            appLang = settings.language,
            provider = settings.lyricsTranslateProvider,
            aiBaseUrl = settings.lyricsAiBaseUrl,
            aiModel = settings.lyricsAiModel,
            aiApiKey = settings.lyricsAiApiKey,
            uncensoredSlang = settings.lyricsAllowUncensoredSlang,
        )

    private fun resolveTargetLanguage(key: TranslationSettingsKey): String =
        DesktopLyricTranslate.resolveTargetLanguage(
            lyricsTranslateLanguage = key.translateLang,
            appLanguage = key.appLang,
            systemLocale = systemLocaleProvider(),
        )

    private fun buildTranslateConfig(
        key: TranslationSettingsKey,
        trackTitle: String,
        trackArtist: String,
    ): DesktopLyricsTranslateConfig =
        DesktopLyricsTranslateConfig(
            provider = key.provider,
            aiBaseUrl = key.aiBaseUrl,
            aiModel = key.aiModel,
            aiApiKey = key.aiApiKey,
            uncensoredSlang = key.uncensoredSlang,
            trackTitle = trackTitle,
            trackArtist = trackArtist,
        )

    private fun translationSignature(targetLang: String, config: DesktopLyricsTranslateConfig): String =
        "${DesktopLyricTranslate.translatorTag(targetLang)}|${config.cacheSignature()}"

    private fun queuePrefetchSignature(
        upcoming: List<DesktopAudioTrack>,
        key: TranslationSettingsKey,
    ): String {
        val tracksPart = upcoming.joinToString(",") { trackStateKey(it) }
        if (!key.enabled) return "$tracksPart|off"
        val target = resolveTargetLanguage(key)
        val config = buildTranslateConfig(key, trackTitle = "", trackArtist = "")
        val aiKeyHash = if (config.hasAiConfigured) key.aiApiKey.trim().hashCode() else 0
        return "$tracksPart|on|${translationSignature(target, config)}|$aiKeyHash"
    }

    private fun isLiveTrack(track: DesktopAudioTrack): Boolean =
        track.isLive || track.source == DesktopTrackSource.LIVE_RADIO

    private fun normalizePreferredProvider(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.equals("auto", ignoreCase = true)) null else trimmed
    }

    private fun trackStateKey(track: DesktopAudioTrack): String =
        "${track.id}:${track.title}:${track.artist}"

    companion object {
        private const val TAG = "DesktopLyricsState"
        const val MAX_PREFETCH_UPCOMING_TRACKS = 2
        const val DEFAULT_QUEUE_PREFETCH_DEBOUNCE_MS = 1_000L
        private const val CURRENT_TRACK_PRIORITY_WAIT_MS = 1_500L
    }
}
