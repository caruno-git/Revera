/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

class DesktopLazyLyricsExtensionTest {

    private class FakeSettingsStore(initial: DesktopSettings = DesktopSettings()) : DesktopSettingsStore {
        private val state = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = state.asStateFlow()
        override fun current(): DesktopSettings = state.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
            val next = transform(state.value)
            state.value = next
            return next
        }
        override suspend fun reload(): DesktopSettings = state.value
        override suspend fun reset(): DesktopSettings {
            state.value = DesktopSettings()
            return state.value
        }
    }

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config"),
        dataDir = File(root, "data"),
        cacheDir = File(root, "cache"),
        logsDir = File(root, "logs"),
        extensionsDir = File(root, "extensions"),
        downloadsDir = File(root, "downloads"),
        browserProfileDir = File(root, "browser"),
        lyricsCacheDir = File(root, "lyrics-cache"),
        streamCacheDir = File(root, "stream-cache"),
    ).also { it.ensureDirectories() }

    private fun sampleTrack(): TrackInfo = TrackInfo(
        id = "track99",
        uri = "spotify:track:track99",
        title = "Lazy Wake",
        artist = "Revera",
        artists = listOf("Revera"),
        album = "Bench",
        durationMs = 200_000L,
    )

    private fun packExtension(
        id: String,
        name: String,
        actionsJson: String,
        script: String,
        settingsJson: String = "[]",
    ): ByteArray {
        val manifest = """
            {
              "id": "$id",
              "name": "$name",
              "version": "1.0.0",
              "versionCode": 1,
              "apiVersion": 1,
              "author": "Revera Tests",
              "description": "Lazy lifecycle test extension",
              "main": "main.js",
              "actions": $actionsJson,
              "settings": $settingsJson
            }
        """.trimIndent()
        return ExtensionPackage.packFiles(
            mapOf(
                "manifest.json" to manifest.toByteArray(Charsets.UTF_8),
                "main.js" to script.toByteArray(Charsets.UTF_8),
            ),
        )
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            withContext(Dispatchers.Default) { delay(25L) }
        }
        return condition()
    }

    @Test
    fun builtinLyricsExtensionsStayLazyOnInitializeAndExposeAllNineSources(@TempDir tempDir: Path) = runTest {
        val paths = testPaths(tempDir.toFile())
        val host = DesktopExtensionHostImpl(
            paths = paths,
            settingsStore = FakeSettingsStore(),
            loadBuiltins = true,
        )
        try {
            host.initialize()
            assertTrue(host.ready.value)
            assertEquals(9, host.extensions.value.size)
            assertTrue(host.extensions.value.all { it.enabled && it.builtin })
            assertEquals(9, host.lyricsSourceIds().size)
            assertEquals(0, host.activeRuntimeCount())
            for (source in DesktopBuiltinExtensions.SOURCES) {
                assertNull(host.activeRuntime(DesktopBuiltinExtensions.id(source)))
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun pureLyricsExtensionStartsOnDemandUnloadsAfterIdleAndWakesAgain(@TempDir tempDir: Path) = runBlocking {
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore()
        val extId = "com.test.lazylyrics"
        val zip = packExtension(
            id = extId,
            name = "Lazy Lyrics",
            actionsJson = """[
                {"name": "lyrics.provide", "why": "Provide test lyrics"}
            ]""",
            script = """
                myspoti.provide('lyrics', function(t) {
                    return {
                        provider: 'Lazy Lyrics',
                        synced: true,
                        lines: [{ time: 1000, text: 'Lyrics for ' + t.title }]
                    };
                });
            """.trimIndent(),
        )

        val seeder = DesktopExtensionHostImpl(paths = paths, settingsStore = settings, loadBuiltins = false)
        try {
            seeder.initialize()
            seeder.installBytes(zip, "test")
            assertNull(seeder.activeRuntime(extId))
        } finally {
            seeder.close()
        }

        val host = DesktopExtensionHostImpl(
            paths = paths,
            settingsStore = settings,
            loadBuiltins = false,
            lazyIdleTimeoutMs = 180L,
        )
        try {
            host.initialize()
            assertTrue(host.ready.value)
            assertTrue(host.extensions.value.any { it.id == extId && it.enabled })
            assertTrue(extId in host.lyricsSourceIds())
            assertNull(host.activeRuntime(extId))

            val first = host.resolveLyrics(sampleTrack(), extId)
            assertNotNull(first)
            assertEquals("Lazy Lyrics", first?.provider)
            assertEquals("Lyrics for Lazy Wake", first?.lines?.firstOrNull()?.text)
            assertNotNull(host.activeRuntime(extId))

            val unloaded = waitUntil(timeoutMs = 3_000L) { host.activeRuntime(extId) == null }
            assertTrue(unloaded, "Expected idle reaper to unload lazy lyrics runtime")
            assertNull(host.activeRuntime(extId))
            assertTrue(extId in host.lyricsSourceIds())

            val second = host.resolveLyrics(sampleTrack(), extId)
            assertNotNull(second)
            assertEquals("Lyrics for Lazy Wake", second?.lines?.firstOrNull()?.text)
            assertNotNull(host.activeRuntime(extId))
        } finally {
            host.close()
        }
    }

    @Test
    fun pureRomanizeExtensionIsLazyExposedViaHasRomanizerAndAutoUnloads(@TempDir tempDir: Path) = runBlocking {
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore()
        val extId = "com.test.lazyroman"
        val zip = packExtension(
            id = extId,
            name = "Lazy Romanizer",
            actionsJson = """[
                {"name": "lyrics.romanize", "why": "Romanize lyrics lines"}
            ]""",
            script = """
                myspoti.provide('lyrics-romanize', function(req) {
                    return {
                        lines: req.lines.map(function(line) {
                            return { index: line.index, romanization: 'rom-' + line.index };
                        })
                    };
                });
            """.trimIndent(),
        )

        val seeder = DesktopExtensionHostImpl(paths = paths, settingsStore = settings, loadBuiltins = false)
        try {
            seeder.initialize()
            seeder.installBytes(zip, "test")
        } finally {
            seeder.close()
        }

        val host = DesktopExtensionHostImpl(
            paths = paths,
            settingsStore = settings,
            loadBuiltins = false,
            lazyIdleTimeoutMs = 180L,
        )
        try {
            host.initialize()
            assertTrue(host.hasRomanizer())
            assertNull(host.activeRuntime(extId))

            val first = host.romanizeLyrics(sampleTrack(), "ja", mapOf(0 to "\u3053\u3093\u306B\u3061\u306F"))
            assertEquals(mapOf(0 to "rom-0"), first)
            assertNotNull(host.activeRuntime(extId))

            val unloaded = waitUntil(timeoutMs = 3_000L) { host.activeRuntime(extId) == null }
            assertTrue(unloaded, "Expected idle reaper to unload lazy romanize runtime")
            assertTrue(host.hasRomanizer())

            val second = host.romanizeLyrics(sampleTrack(), "ja", mapOf(1 to "\u3055\u3088\u3046\u306A\u3089"))
            assertEquals(mapOf(1 to "rom-1"), second)
            assertNotNull(host.activeRuntime(extId))
        } finally {
            host.close()
        }
    }

    @Test
    fun eagerAudioAndSettingsExtensionsStartImmediatelyAndAreNotIdleUnloaded(@TempDir tempDir: Path) = runTest {
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore()
        val audioId = "com.test.eageraudio"
        val settingsLyricsId = "com.test.eagersettings"
        val audioZip = packExtension(
            id = audioId,
            name = "Eager Audio",
            actionsJson = """[
                {"name": "audio.source", "why": "Stream audio"},
                {"name": "lyrics.provide", "why": "Provide lyrics"}
            ]""",
            script = """
                myspoti.provide('audio-source', function(t) { return { url: 'https://cdn.example.com/a.mp3', codec: 'mp3' }; });
                myspoti.provide('lyrics', function(t) { return { plain: 'Eager line' }; });
            """.trimIndent(),
        )
        val settingsZip = packExtension(
            id = settingsLyricsId,
            name = "Settings Lyrics",
            actionsJson = """[
                {"name": "lyrics.provide", "why": "Provide lyrics"},
                {"name": "settings.page", "why": "Configure provider"}
            ]""",
            settingsJson = """[
                {"key": "mode", "type": "text", "label": "Mode", "default": "default"}
            ]""",
            script = """
                myspoti.provide('lyrics', function(t) { return { plain: 'Settings line' }; });
            """.trimIndent(),
        )

        val seeder = DesktopExtensionHostImpl(paths = paths, settingsStore = settings, loadBuiltins = false)
        try {
            seeder.initialize()
            seeder.installBytes(audioZip, "test")
            seeder.installBytes(settingsZip, "test")
        } finally {
            seeder.close()
        }

        val clock = AtomicLong(1_000L)
        val host = DesktopExtensionHostImpl(
            paths = paths,
            settingsStore = settings,
            loadBuiltins = false,
            lazyIdleTimeoutMs = 100L,
            clockMs = clock::get,
        )
        try {
            host.initialize()
            assertNotNull(host.activeRuntime(audioId))
            assertNotNull(host.activeRuntime(settingsLyricsId))
            assertTrue(audioId in host.audioSourceIds())
            assertTrue(audioId in host.lyricsSourceIds())
            assertTrue(settingsLyricsId in host.lyricsSourceIds())

            clock.addAndGet(60_000L)
            assertEquals(0, host.reapIdleRuntimesNow())
            assertNotNull(host.activeRuntime(audioId))
            assertNotNull(host.activeRuntime(settingsLyricsId))
        } finally {
            host.close()
        }
    }
}
