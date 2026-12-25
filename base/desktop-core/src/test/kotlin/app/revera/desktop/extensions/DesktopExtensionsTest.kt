/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DesktopExtensionsTest {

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

    private fun packSyntheticExtension(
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
              "description": "Synthetic test extension",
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

    @Test
    fun loadsAndVerifiesAllNineSignedBuiltinsAndSkipsRedundantWritesOnWarmStart(@TempDir tempDir: Path) = runTest {
        assertEquals(8_000L, DesktopExtensionHostImpl.BUILTIN_LYRICS_MS)

        val bundled = DesktopBuiltinExtensions.loadAll()
        assertEquals(9, bundled.size)
        assertEquals(
            DesktopBuiltinExtensions.SOURCES.map { DesktopBuiltinExtensions.id(it) },
            bundled.map { it.id },
        )

        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore()
        val writesBeforeFirst = DesktopBuiltinExtensions.diskSeedWrites.get()
        val host = DesktopExtensionHostImpl(paths = paths, settingsStore = settings)
        try {
            host.initialize()
            assertTrue(host.ready.value)
            val records = host.extensions.value
            assertEquals(9, records.size)
            assertTrue(records.all { it.builtin && it.enabled })
            assertEquals(9, host.lyricsSourceIds().size)
            assertEquals(writesBeforeFirst + 9, DesktopBuiltinExtensions.diskSeedWrites.get())

            val lrclibId = DesktopBuiltinExtensions.id("lrclib")
            host.setEnabled(lrclibId, false)
            assertFalse(host.extensions.value.first { it.id == lrclibId }.enabled)
        } finally {
            host.close()
        }

        // Re-initializing skips all 9 package.zip rewrites and preserves user disabled state.
        val writesBeforeWarm = DesktopBuiltinExtensions.diskSeedWrites.get()
        val reloaded = DesktopExtensionHostImpl(paths = paths, settingsStore = settings)
        try {
            reloaded.initialize()
            assertEquals(writesBeforeWarm, DesktopBuiltinExtensions.diskSeedWrites.get())
            val lrclibId = DesktopBuiltinExtensions.id("lrclib")
            assertFalse(reloaded.extensions.value.first { it.id == lrclibId }.enabled)
        } finally {
            reloaded.close()
        }

        // Deleting a single package.zip self-heals exclusively that missing builtin (+1 write).
        val spotifyZip = File(File(paths.extensionsDir, DesktopBuiltinExtensions.id("spotify")), "package.zip")
        assertTrue(spotifyZip.delete())
        val writesBeforeHeal = DesktopBuiltinExtensions.diskSeedWrites.get()
        val healed = DesktopExtensionHostImpl(paths = paths, settingsStore = settings)
        try {
            healed.initialize()
            assertEquals(writesBeforeHeal + 1, DesktopBuiltinExtensions.diskSeedWrites.get())
            assertTrue(spotifyZip.isFile)
        } finally {
            healed.close()
        }
    }

    @Test
    fun providedRefreshBatcherCoalescesAndPhasedStartupOrdersThreeWaves() = runTest {
        val recomputeCount = AtomicInteger(0)
        val batcher = DesktopProvidedRefreshBatcher { recomputeCount.incrementAndGet() }

        batcher.batch {
            repeat(5) { batcher.request() }
            assertEquals(0, recomputeCount.get())
        }
        assertEquals(1, recomputeCount.get())

        val startedOrder = CopyOnWriteArrayList<String>()
        val phaseMarkers = CopyOnWriteArrayList<String>()

        data class Item(val id: String, val granted: Set<String>, val enabled: Boolean = true)

        val items = listOf(
            Item("com.example.addon", setOf("lyrics.provide")),
            Item(DesktopBuiltinExtensions.id("lrclib"), setOf("lyrics.provide")),
            Item("com.example.audio", setOf("audio.source")),
            Item("com.example.disabled", setOf("audio.source"), enabled = false),
        )

        val beforePhases = recomputeCount.get()
        DesktopExtensionStartup.startAll(
            extensions = items,
            batcher = batcher,
            isEnabled = { it.enabled },
            grantedOf = { it.granted },
            idOf = { it.id },
            maxConcurrency = 2,
            startOne = { item ->
                startedOrder.add(item.id)
                batcher.request()
            },
            onAudioReady = { phaseMarkers.add("audio") },
            onBuiltinsReady = { phaseMarkers.add("builtins") },
            onAllReady = { phaseMarkers.add("all") },
        )

        assertEquals(
            listOf("com.example.audio", DesktopBuiltinExtensions.id("lrclib"), "com.example.addon"),
            startedOrder.toList(),
        )
        assertEquals(listOf("audio", "builtins", "all"), phaseMarkers.toList())
        assertEquals(beforePhases + 3, recomputeCount.get())
    }

    @Test
    fun customSyntheticZipExtensionSupportsHooksOverridesSettingsStorageAndLogs(@TempDir tempDir: Path) = runTest {
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore()
        val host = DesktopExtensionHostImpl(paths = paths, settingsStore = settings, loadBuiltins = false)

        val extA = packSyntheticExtension(
            id = "com.test.sourcea",
            name = "Source A",
            actionsJson = """[
                {"name": "audio.source", "why": "Provide test audio streams"},
                {"name": "download.source", "why": "Provide test downloads"},
                {"name": "lyrics.provide", "why": "Provide test lyrics"},
                {"name": "storage", "why": "Persist counter"},
                {"name": "settings.page", "why": "Read quality setting"}
            ]""",
            settingsJson = """[
                {"key": "prefix", "type": "text", "label": "Prefix", "default": "alpha"}
            ]""",
            script = """
                myspoti.provide('audio-source', function(t) {
                    myspoti.log('audio requested for ' + t.title);
                    var count = Number(myspoti.storage.get('hits') || '0') + 1;
                    myspoti.storage.set('hits', String(count));
                    var prefix = myspoti.settings.get('prefix') || 'default';
                    return {
                        url: 'https://cdn.example.com/' + prefix + '/' + t.id + '.flac',
                        codec: 'flac',
                        bitDepth: 24,
                        sampleRate: 96000
                    };
                });
                myspoti.provide('download-source', function(q) {
                    return [{
                        url: 'https://cdn.example.com/dl/' + q.id + '.flac',
                        format: 'flac',
                        bitDepth: 16,
                        sampleRate: 44100,
                        provider: 'Source A'
                    }];
                });
                myspoti.provide('lyrics', function(t) {
                    var parsed = myspoti.lyrics.codec('ttml', {
                        body: '<tt><body><div><p begin="1.0s" end="3.0s"><span begin="1.0s" end="2.0s">Hello </span><span begin="2.0s" end="3.0s">Desktop</span></p></div></body></tt>'
                    });
                    if (parsed) parsed.provider = 'Source A Lyrics';
                    return parsed;
                });
            """.trimIndent(),
        )

        val extB = packSyntheticExtension(
            id = "com.test.sourceb",
            name = "Source B",
            actionsJson = """[
                {"name": "audio.source", "why": "Provide alternate test audio"}
            ]""",
            script = """
                myspoti.provide('audio-source', function(t) {
                    return {
                        url: 'https://alt.example.com/' + t.id + '.mp3',
                        codec: 'mp3'
                    };
                });
            """.trimIndent(),
        )

        try {
            host.initialize()
            val zipFile = File(tempDir.toFile(), "source-a.zip").apply { writeBytes(extA) }
            val recordA = host.installZip(zipFile)
            assertEquals("com.test.sourcea", recordA.id)
            assertTrue(recordA.hasSettings)
            host.installBytes(extB, "memory")

            host.setSetting("com.test.sourcea", "prefix", "\"hires\"")
            assertEquals("\"hires\"", host.getSetting("com.test.sourcea", "prefix"))

            val track = TrackInfo(
                id = "track42",
                uri = "spotify:track:track42",
                title = "Midnight Test",
                artist = "Tester",
                artists = listOf("Tester"),
                album = "Album",
                durationMs = 180_000L,
            )

            val streamA = host.resolveAudio(track)
            assertNotNull(streamA)
            assertEquals("com.test.sourcea", streamA?.providerId)
            assertEquals("https://cdn.example.com/hires/track42.flac", streamA?.url)
            assertEquals(24, streamA?.bitDepth)
            assertEquals(96_000, streamA?.sampleRate)

            host.setPerTrackSourceOverride("track42", "com.test.sourceb")
            val overridden = host.resolveAudio(track)
            assertEquals("com.test.sourceb", overridden?.providerId)
            assertEquals("https://alt.example.com/track42.mp3", overridden?.url)

            val downloads = host.resolveDownload(track)
            assertEquals(1, downloads.size)
            assertEquals("com.test.sourcea", downloads[0].first)
            assertEquals("https://cdn.example.com/dl/track42.flac", downloads[0].second.url)

            val lyrics = host.resolveLyrics(track, "com.test.sourcea")
            assertNotNull(lyrics)
            assertEquals("Source A Lyrics", lyrics?.provider)
            assertTrue(lyrics?.wordSynced == true)
            assertEquals("Hello Desktop", lyrics?.lines?.firstOrNull()?.text)

            val storageFile = File(File(paths.extensionsDir, "com.test.sourcea"), "storage.json")
            assertTrue(storageFile.isFile)
            val reopenedStorage = DesktopExtensionStorage(storageFile)
            assertEquals("\"1\"", reopenedStorage.get("hits"))
            assertTrue(reopenedStorage.size() > 0)

            val logs = host.logsFor("com.test.sourcea")
            assertTrue(logs.any { it.message.contains("audio requested for Midnight Test") })
            host.clearLogs("com.test.sourcea")
            assertTrue(host.logsFor("com.test.sourcea").isEmpty())

            host.uninstall("com.test.sourceb")
            assertFalse(host.extensions.value.any { it.id == "com.test.sourceb" })
            assertNull(host.resolveAudio(track, preferredExtensionId = "com.test.sourceb"))
        } finally {
            host.close()
        }
    }
}
