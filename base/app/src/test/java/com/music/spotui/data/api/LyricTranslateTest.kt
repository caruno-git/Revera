package com.music.spotui.data.api

import org.junit.Assert.*
import org.junit.Test

class LyricTranslateTest {
    @Test fun russianAndEnglishFragmentsUseOneRequestAndPreserveLinePositions() {
        val lines = listOf("Русский куплет", "И снова: Hello world!", "Good night", "♪", "", "Hello world")
        val requests = mutableListOf<String>()
        val result = LyricTranslate.translateLines(lines, "ru-RU") { text, target ->
            requests += text
            assertEquals("ru-RU", target)
            LyricTranslate.Response("Привет, мир\nСпокойной ночи", "en")
        }
        assertEquals(listOf("Hello world\nGood night"), requests)
        assertEquals(listOf("Русский куплет", "И снова: Привет, мир!", "Спокойной ночи", "♪", "", "Привет, мир"), result?.lines)
    }

    @Test fun repeatedFragmentsAreReplacedFromRightToLeftWithoutMovingPunctuation() {
        val result = LyricTranslate.translateLines(listOf("Hello, мир, Hello!"), "ru") { text, _ ->
            assertEquals("Hello", text)
            LyricTranslate.Response("Привет", "en")
        }
        assertEquals(listOf("Привет, мир, Привет!"), result?.lines)
    }

    @Test fun russianOnlyDoesNotNeedANetworkRequest() {
        val lines = listOf("Русский текст", "123", "♪")
        val result = LyricTranslate.translateLines(lines, "ru") { _, _ -> error("Nothing foreign to translate") }
        assertEquals(lines, result?.lines)
        assertFalse(LyricTranslate.hasChanges(lines, result!!.lines))
    }

    @Test fun foreignOnlyStillUsesOneWholeTextRequest() {
        val result = LyricTranslate.translateLines(listOf("Hello", "", "Good night"), "ru") { text, _ ->
            assertEquals("Hello\nGood night", text)
            LyricTranslate.Response("Привет\nСпокойной ночи\n", "en")
        }
        assertEquals(listOf("Привет", "", "Спокойной ночи"), result?.lines)
    }

    @Test fun otherTargetsKeepTheWholeTextRequest() {
        val result = LyricTranslate.translateLines(listOf("Привет", "Hello"), "de") { text, _ ->
            assertEquals("Привет\nHello", text)
            LyricTranslate.Response("Hallo\nHallo", "ru")
        }
        assertEquals(listOf("Hallo", "Hallo"), result?.lines)
    }

    @Test fun lostBatchBoundariesAreAnErrorRatherThanOriginalTextFallback() {
        for (lines in listOf(listOf("Привет", "Hello", "Good night"), listOf("Hello", "Good night"))) {
            assertNull(LyricTranslate.translateLines(lines, "ru") { _, _ -> LyricTranslate.Response("Привет", "en") })
        }
    }

    @Test fun unchangedResponseIsNotAChangedTranslation() {
        assertFalse(LyricTranslate.hasChanges(listOf(" Hello ", "♪", ""), listOf("Hello", "♪", "")))
        assertFalse(LyricTranslate.hasChanges(listOf("Hello"), listOf("")))
        assertTrue(LyricTranslate.hasChanges(listOf("Hello"), listOf("Привет")))
    }

    @Test fun failedForeignBatchDoesNotInventATranslationOrRetry() {
        var calls = 0
        assertNull(LyricTranslate.translateLines(listOf("Привет, Hello"), "ru") { _, _ -> calls++; null })
        assertEquals(1, calls)
    }
}
