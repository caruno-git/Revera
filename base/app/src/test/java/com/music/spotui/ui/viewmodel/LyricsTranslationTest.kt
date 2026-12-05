package com.music.spotui.ui.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModelStore
import com.music.spotui.data.api.LyricTranslate
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LyricsTranslationTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val notices = mutableListOf<Int>()

    @Before fun mainDispatcher() { Dispatchers.setMain(dispatcher) }
    @After fun clear() { store.clear(); Dispatchers.resetMain() }

    private fun model(lyrics: Lyrics, request: (List<String>, String) -> LyricTranslate.Result?): LyricsViewModel =
        LyricsViewModel(request, dispatcher, notices::add).also {
            store.put("lyrics", it)
            state(it).value = LyricsViewModel.State.Loaded(lyrics, sourceLanguage = lyrics.language)
        }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: LyricsViewModel) = vm.javaClass.getDeclaredField("_state")
        .apply { isAccessible = true }.get(vm) as MutableStateFlow<LyricsViewModel.State>

    private fun loaded(vm: LyricsViewModel) = vm.state.value as LyricsViewModel.State.Loaded

    @Test fun androidFactoryCanStillUseTheNoArgConstructor() {
        val vm = LyricsViewModel::class.java.getDeclaredConstructor().newInstance()
        store.put("lyrics", vm)
        assertEquals(LyricsViewModel.State.Loading, vm.state.value)
    }

    @Test fun matchingLanguageStillTranslatesTheWholeSongOnceAndKeepsTheResult() = runTest(dispatcher) {
        val lines = listOf("Welcome", "Stay here", "Sing with me", "Bonjour le monde")
        val translated = listOf("Welcome", "Stay here", "Sing with me", "Hello world")
        val calls = mutableListOf<List<String>>()
        val vm = model(Lyrics(lines.map { LyricLine(0, it) }, synced = false, language = "en")) { text, target ->
            calls += text
            assertEquals("en-US", target)
            // A dominant language matching the target must not hide a translated foreign verse.
            LyricTranslate.Result(translated, "en")
        }
        vm.toggleTranslation("en-US")
        advanceUntilIdle()
        assertEquals(listOf(lines), calls)
        assertTrue(loaded(vm).showTranslation)
        assertEquals(translated, loaded(vm).translations)
        vm.toggleTranslation("en-US")
        assertFalse(loaded(vm).showTranslation)
        vm.toggleTranslation("en-US")
        advanceUntilIdle()
        assertTrue(loaded(vm).showTranslation)
        assertEquals(1, calls.size)
    }

    @Test fun unknownLanguageDoesNotRequireAPreflightDetectionRequest() = runTest(dispatcher) {
        val lines = listOf("Welcome", "Bonjour")
        var calls = 0
        val vm = model(Lyrics(lines.map { LyricLine(0, it) }, synced = false)) { text, _ ->
            calls++
            assertEquals(lines, text)
            LyricTranslate.Result(listOf("Welcome", "Hello"), "en")
        }
        vm.toggleTranslation("en")
        advanceUntilIdle()
        assertEquals(1, calls)
        assertTrue(loaded(vm).showTranslation)
    }

    @Test fun matchingSongLanguageKeepsSourceTranslationsAndBatchesOnlyMissingLines() = runTest(dispatcher) {
        val lyrics = Lyrics(listOf(
            LyricLine(0, "Welcome", translation = "Welcome"),
            LyricLine(1, "Bonjour"),
            LyricLine(2, "Bonsoir"),
        ), synced = true, language = "en", translationLanguage = "en")
        val calls = mutableListOf<List<String>>()
        val vm = model(lyrics) { text, _ ->
            calls += text
            LyricTranslate.Result(listOf("Hello", "Good evening"), "fr")
        }
        vm.toggleTranslation("en")
        advanceUntilIdle()
        assertEquals(listOf(listOf("Bonjour", "Bonsoir")), calls)
        assertEquals(listOf("Welcome", "Hello", "Good evening"), loaded(vm).translations)
        assertTrue(loaded(vm).showTranslation)
        assertTrue(loaded(vm).translationBySource)
    }

    @Test fun completeSourceTranslationsDoNotNeedTheMachine() = runTest(dispatcher) {
        val lyrics = Lyrics(listOf(LyricLine(0, "Bonjour", translation = "Hello")),
            synced = false, language = "en", translationLanguage = "en")
        val vm = model(lyrics) { _, _ -> error("Source translation already covers every line") }
        vm.toggleTranslation("en")
        advanceUntilIdle()
        assertEquals(listOf("Hello"), loaded(vm).translations)
        assertTrue(loaded(vm).showTranslation)
    }

    @Test fun aPreviousSongsTranslationDoesNotReplaceNewLyrics() = runTest(dispatcher) {
        val vm = model(Lyrics(listOf(LyricLine(0, "Bonjour")), synced = false, language = "en")) { _, _ ->
            LyricTranslate.Result(listOf("Hello"), "en")
        }
        vm.toggleTranslation("en")
        val next = LyricsViewModel.State.Loaded(Lyrics(listOf(LyricLine(0, "Another song")), synced = false))
        state(vm).value = next
        advanceUntilIdle()
        assertEquals(next, vm.state.value)
    }
    @Test fun unchangedAnswerShowsAToastAndDoesNotActivateOrCacheTranslation() = runTest(dispatcher) {
        val lines = listOf("Русский текст", "Hello world")
        var calls = 0
        val vm = model(Lyrics(lines.map { LyricLine(0, it) }, synced = false, language = "ru")) { _, _ ->
            calls++
            LyricTranslate.Result(lines, "ru")
        }
        vm.toggleTranslation("ru")
        advanceUntilIdle()
        assertFalse(loaded(vm).showTranslation)
        assertEquals(null, loaded(vm).translationLanguage)
        assertEquals(null, loaded(vm).translations)
        assertEquals(listOf(app.myspoti.engine.R.string.lyrics_translation_unchanged), notices)
        vm.toggleTranslation("ru")
        advanceUntilIdle()
        assertEquals(2, calls)
        assertEquals(2, notices.size)
    }

    @Test fun failedRequestShowsTheFailureToast() = runTest(dispatcher) {
        val vm = model(Lyrics(listOf(LyricLine(0, "Hello")), synced = false)) { _, _ -> null }
        vm.toggleTranslation("ru")
        advanceUntilIdle()
        assertFalse(loaded(vm).showTranslation)
        assertEquals(listOf(app.myspoti.engine.R.string.lyrics_translation_unavailable), notices)
    }

    @Test fun unchangedSourceTranslationAlsoShowsAToast() = runTest(dispatcher) {
        val lyrics = Lyrics(listOf(LyricLine(0, "Hello", translation = "Hello")),
            synced = false, language = "ru", translationLanguage = "ru")
        val vm = model(lyrics) { _, _ -> error("No missing lines") }
        vm.toggleTranslation("ru")
        advanceUntilIdle()
        assertFalse(loaded(vm).showTranslation)
        assertEquals(listOf(app.myspoti.engine.R.string.lyrics_translation_unchanged), notices)
    }

}
