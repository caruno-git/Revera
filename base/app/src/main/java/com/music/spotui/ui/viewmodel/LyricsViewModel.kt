package com.music.spotui.ui.viewmodel

import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.myspoti.engine.R
import com.music.spotui.data.api.LyricTranslate
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.di.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LyricsViewModel(
    private val translateLines: (List<String>, String) -> LyricTranslate.Result? = LyricTranslate::translateLines,
    private val translationDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val translationNotice: (Int) -> Unit = { message ->
        Toast.makeText(Graph.app, message, Toast.LENGTH_LONG).show()
    },
) : ViewModel() {

    sealed class State {
        object Loading : State()
        data class Loaded(
            val lyrics: Lyrics,
            val showTranslation: Boolean = false,
            val translations: List<String>? = null,
            val translationLanguage: String? = null,
            val sourceLanguage: String? = null,
            val translating: Boolean = false,
            val translationChecked: Boolean = false,
            val translationRequested: Boolean = false,
            /** [translations] are the source's own (human, from the lyrics), not a machine translation. */
            val translationBySource: Boolean = false,
        ) : State()
        object NotFound : State()
    }

    companion object {
        /** How many consecutive lines one share takes (Spotify's own card takes five). */
        const val MAX_SHARED_LINES = 6
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state

    internal fun seedStateForTest(state: State) {
        _state.value = state
    }

    private var loadedKey: String? = null
    private var loadJob: Job? = null
    private var loadFromJob: Job? = null
    private var translateJob: Job? = null

    init {
        // Romanizations an extension gave after the lyrics showed join the lines still shown.
        viewModelScope.launch {
            LyricsApi.romanized.collect { r ->
                if (r == null || r.key != loadedKey) return@collect
                val cur = _state.value as? State.Loaded ?: return@collect
                if (cur.lyrics == r.before) _state.value = cur.copy(lyrics = r.after)
            }
        }
    }

    // Lines picked to share (both looks): a run of consecutive lines, by index in the lyrics' lines.
    // Kept here so the song options sheet of the Immersive look can open the same mode as a long press.
    private val _selecting = MutableStateFlow(false)
    val selecting: StateFlow<Boolean> = _selecting
    private val _picked = MutableStateFlow<IntRange?>(null)
    val picked: StateFlow<IntRange?> = _picked

    /** Enters the selection mode, on [line] when it came from a long press on one. */
    fun startSelecting(line: Int? = null) {
        _picked.value = line?.let { it..it }
        _selecting.value = true
    }

    fun stopSelecting() {
        _selecting.value = false
        _picked.value = null
    }

    /**
     * A tap on [line] while selecting: outside the run it extends it to there, on its first line
     * it drops that one, on any other it cuts the run just before it. False when the run would
     * go past [MAX_SHARED_LINES].
     */
    fun pick(line: Int): Boolean {
        val run = _picked.value
        when {
            run == null -> _picked.value = line..line
            line in run -> _picked.value = when {
                line == run.first -> if (run.first == run.last) null else (run.first + 1)..run.last
                else -> run.first..(line - 1)
            }
            else -> {
                val wider = minOf(run.first, line)..maxOf(run.last, line)
                if (wider.last - wider.first + 1 > MAX_SHARED_LINES) return false
                _picked.value = wider
            }
        }
        return true
    }

    // "Try another source": the provider being asked, and the one that had nothing (until the next try).
    private val _trying = MutableStateFlow<String?>(null)
    val trying: StateFlow<String?> = _trying
    private val _triedNothing = MutableStateFlow<String?>(null)
    val triedNothing: StateFlow<String?> = _triedNothing

    /** The providers that can be asked for [track] by hand ([loadFrom]); [LyricsApi.sourceOf] names the one shown. */
    fun sources(track: LyricsApi.Track): List<LyricsApi.Source> = LyricsApi.sources(track)

    /**
     * Shows the lyrics of [track] from the provider [sourceId] ([LyricsApi.Source.id]). The lyrics
     * shown stay until the new ones arrive; when the provider has none they stay ([triedNothing]).
     */
    fun loadFrom(track: LyricsApi.Track, sourceId: String) {
        if (_trying.value != null) return
        _trying.value = sourceId
        _triedNothing.value = null
        val key = track.key
        loadFromJob?.cancel()
        loadFromJob = viewModelScope.launch {
            try {
                val lyrics = try {
                    LyricsApi.fetchFrom(track, sourceId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                // A skip meanwhile: the answer is for the previous song.
                if (loadedKey == key) {
                    if (lyrics == null) _triedNothing.value = sourceId
                    // The cache holds the latest: romanizations that came while this answer was on its way.
                    else _state.value = loadedState(LyricsApi.cached(track) ?: lyrics)
                }
            } finally {
                if (_trying.value == sourceId) _trying.value = null
            }
        }
    }

    fun load(track: LyricsApi.Track, force: Boolean = false) {
        val key = track.key
        if (!force && loadedKey == key && _state.value !is State.NotFound) return
        loadJob?.cancel()
        loadJob = null
        loadFromJob?.cancel()
        loadFromJob = null
        translateJob?.cancel()
        translateJob = null
        loadedKey = key
        stopSelecting()
        _trying.value = null
        _triedNothing.value = null
        if (force) LyricsApi.forget(track)
        // Already resolved (prefetched while the track started): no loading flash. Found while an
        // extension had not answered: shown, and asked again (its answer replaces them).
        val cached = LyricsApi.cached(track)
        if (cached != null) {
            _state.value = loadedState(cached)
            if (LyricsApi.settled(track)) return
        } else if (!(force && _state.value is State.Loaded)) {
            // Read again (the setting changed): the lyrics shown stay until the new ones replace them.
            _state.value = State.Loading
        }
        // The app's own lines shown as soon as they are there (another, better early answer replaces
        // them too); the final ones replace them. Read by song: the next song's prefetch publishes in between.
        loadJob = viewModelScope.launch {
            val earlyJob = launch {
                var shownEarly: Lyrics? = null
                LyricsApi.early.collect {
                    val e = LyricsApi.earlyFor(track) ?: return@collect
                    val shown = (_state.value as? State.Loaded)?.lyrics
                    if (loadedKey == key && e != shown && (_state.value is State.Loading || (shown != null && shown === shownEarly))) {
                        shownEarly = e
                        _state.value = loadedState(e)
                    }
                }
            }
            try {
                // The cache holds the latest: romanizations that came while this answer was on its way.
                val lyrics = withContext(Dispatchers.IO) {
                    LyricsApi.fetch(track)?.let { LyricsApi.cached(track) ?: it }
                }
                earlyJob.cancel()
                // A skip during the fetch: don't show the previous song's lyrics.
                if (loadedKey != key) return@launch
                val shown = (_state.value as? State.Loaded)?.lyrics
                _state.value = when {
                    lyrics == null || lyrics.isEmpty -> if (shown != null) _state.value else State.NotFound
                    shown == lyrics -> _state.value
                    else -> loadedState(lyrics)
                }
            } finally {
                earlyJob.cancel()
            }
        }
    }

    private fun loadedState(lyrics: Lyrics) = State.Loaded(
        lyrics = lyrics,
        sourceLanguage = lyrics.language,
        translationChecked = lyrics.language != null,
    )

    fun toggleTranslation(targetLang: String) {
        val cur = _state.value as? State.Loaded ?: return
        if (cur.showTranslation) {
            _state.value = cur.copy(showTranslation = false)
            return
        }
        if (cur.translationLanguage == targetLang) {
            _state.value = cur.copy(showTranslation = true)
            return
        }
        if (cur.translating) {
            _state.value = cur.copy(translationRequested = true)
            return
        }
        translate(cur, targetLang, showWhenDone = true)
    }

    private fun translate(cur: State.Loaded, targetLang: String, showWhenDone: Boolean) {
        _state.value = cur.copy(translating = true, translationRequested = showWhenDone)
        translateJob?.cancel()
        translateJob = viewModelScope.launch(translationDispatcher) {
            val lines = cur.lyrics.lines.map { it.text }
            // The lyrics' own translation (from the source, in this language) first; the machine only fills what it lacks.
            val own = cur.lyrics.translationsFor(targetLang)
            if (own != null) {
                val missing = lines.indices.filter { own[it] == null && lines[it].isNotBlank() && lines[it].trim() != "♪" }
                val filled: Map<Int, String> = if (missing.isEmpty()) emptyMap()
                else translateLines(missing.map { lines[it] }, targetLang)?.lines?.let { translated ->
                    HashMap<Int, String>(translated.size).apply {
                        val count = minOf(missing.size, translated.size)
                        for (i in 0 until count) put(missing[i], translated[i])
                    }
                } ?: emptyMap()
                val combined = List(lines.size) { own[it] ?: filled[it].orEmpty() }
                applyTranslationOutcome(cur.lyrics, targetLang, combined, LyricTranslate.hasChanges(lines, combined), bySource = true, detectedSourceLanguage = null)
                return@launch
            }
            // A song's language describes the whole text, not every verse in a mixed-language song.
            // The translator batches foreign fragments when needed, only on an explicit request.
            val result = translateLines(lines, targetLang)
            val changed = if (result != null) LyricTranslate.hasChanges(lines, result.lines) else false
            applyTranslationOutcome(cur.lyrics, targetLang, result?.lines, changed, bySource = false, detectedSourceLanguage = result?.sourceLanguage)
        }
    }

    private suspend fun applyTranslationOutcome(
        expectedLyrics: Lyrics,
        targetLang: String,
        translatedLines: List<String>?,
        changed: Boolean,
        bySource: Boolean,
        detectedSourceLanguage: String?,
    ) {
        withContext(Dispatchers.Main) {
            val latest = _state.value as? State.Loaded ?: return@withContext
            if (latest.lyrics != expectedLyrics) return@withContext
            if (translatedLines == null) {
                if (latest.translationRequested) translationNotice(R.string.lyrics_translation_unavailable)
                _state.value = latest.copy(translating = false, translationChecked = true, showTranslation = false, translationRequested = false)
                return@withContext
            }
            if (latest.translationRequested && !changed) translationNotice(R.string.lyrics_translation_unchanged)
            _state.value = latest.copy(
                translating = false, translationChecked = true,
                showTranslation = latest.translationRequested && changed,
                translationRequested = false,
                translations = translatedLines.takeIf { changed },
                translationLanguage = targetLang.takeIf { changed },
                translationBySource = bySource,
                sourceLanguage = if (bySource) latest.sourceLanguage else detectedSourceLanguage,
            )
        }
    }
}
