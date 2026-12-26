/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.ByteBoundedBitmapLruCache
import app.revera.desktop.ui.DesktopAppLanguage
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopStringsLoader
import app.revera.desktop.ui.pages.DesktopTrackSortColumn
import app.revera.desktop.ui.pages.DesktopTrackSortState
import app.revera.desktop.ui.pages.hasMeaningfulAddedAtColumn
import app.revera.desktop.ui.pages.sortDesktopTracks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class DesktopLocalizationAndArtworkTest {

    @Test
    fun allSeventyMobileLanguagesLoadWithFullKeyAndPlaceholderParity() {
        val enKeys = DesktopStringsLoader.englishKeys()
        val ruKeys = DesktopStringsLoader.russianKeys()
        assertTrue(enKeys.isNotEmpty(), "Expected English i18n keys to be loaded")
        assertTrue(ruKeys.isNotEmpty(), "Expected Russian i18n keys to be loaded")
        assertEquals(enKeys, ruKeys, "English and Russian i18n property bundles must contain identical keys")
        assertEquals(70, DesktopAppLanguage.SUPPORTED_TAGS.size, "Expected exact 70 mobile Revera languages")
        assertEquals(71, DesktopAppLanguage.AVAILABLE.size, "Expected System + 70 mobile languages")

        val en = DesktopStringsLoader.resolve("en")
        val ru = DesktopStringsLoader.resolve("ru")
        assertFalse(en.isRussian)
        assertTrue(ru.isRussian)
        assertEquals("Settings", en.t("settings.title"))
        assertFalse(ru.t("settings.title").equals("Settings", ignoreCase = true))

        val placeholderRegex = Regex("""\{\d+}""")
        for (tag in DesktopAppLanguage.SUPPORTED_TAGS) {
            val keys = DesktopStringsLoader.keysFor(tag)
            assertEquals(enKeys, keys, "Locale $tag must have identical keys to English")
            val resolved = DesktopStringsLoader.resolve(tag)
            assertEquals(tag, resolved.languageCode, "Expected resolved language code $tag")
            assertTrue(DesktopAppLanguage.nativeName(tag).isNotBlank(), "Native name blank for $tag")
            assertTrue(DesktopAppLanguage.englishName(tag).isNotBlank(), "English name blank for $tag")
            for (k in enKeys) {
                val value = resolved.t(k)
                assertTrue(value.isNotBlank(), "Blank value for key=$k in locale=$tag")
                val expectedPlaceholders = placeholderRegex.findAll(en.t(k)).map { it.value }.sorted().toList()
                val actualPlaceholders = placeholderRegex.findAll(value).map { it.value }.sorted().toList()
                assertEquals(expectedPlaceholders, actualPlaceholders, "Placeholder mismatch for key=$k in locale=$tag")
            }
        }

        // Verify system locale auto-matching including regional & legacy ISO tags.
        assertEquals("ru", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("ru-RU")).languageCode)
        assertEquals("en", DesktopStringsLoader.resolve("system", Locale.US).languageCode)
        assertEquals("en-GB", DesktopStringsLoader.resolve("system", Locale.UK).languageCode)
        assertEquals("uk", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("uk-UA")).languageCode)
        assertEquals("pt-BR", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("pt-BR")).languageCode)
        assertEquals("pt-PT", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("pt-PT")).languageCode)
        assertEquals("zh-TW", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("zh-TW")).languageCode)
        assertEquals("zh-HK", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("zh-HK")).languageCode)
        assertEquals("zh", DesktopStringsLoader.resolve("system", Locale.SIMPLIFIED_CHINESE).languageCode)
        assertEquals("es-MX", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("es-MX")).languageCode)
        assertEquals("es-AR", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("es-AR")).languageCode)
        assertEquals("fr-CA", DesktopStringsLoader.resolve("system", Locale.CANADA_FRENCH).languageCode)
        assertEquals("id", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("in-ID")).languageCode)
        assertEquals("he", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("iw-IL")).languageCode)
        assertEquals("nb", DesktopStringsLoader.resolve("system", Locale.forLanguageTag("no-NO")).languageCode)
    }

    @Test
    fun formatReleaseDateStripsIsoTimestampCleanly() {
        val en = DesktopStringsLoader.resolve("en")
        val ru = DesktopStringsLoader.resolve("ru")

        val enFormatted = en.formatReleaseDate("2026-12-05T00:00:00Z").orEmpty()
        val ruFormatted = ru.formatReleaseDate("2026-12-05T00:00:00Z").orEmpty()

        assertTrue(enFormatted.contains("2026"), "Expected year in formatted EN date: $enFormatted")
        assertFalse(enFormatted.contains("T00:00:00Z"), "Raw ISO suffix leaked in EN date: $enFormatted")
        assertTrue(ruFormatted.contains("2026"), "Expected year in formatted RU date: $ruFormatted")
        assertFalse(ruFormatted.contains("T00:00:00Z"), "Raw ISO suffix leaked in RU date: $ruFormatted")
        assertEquals("2024", en.formatReleaseDate("2024"))
    }

    @Test
    fun formatAddedAtFormatsRelativeAndCalendarDatesAndSortsByAddedAt() {
        val en = DesktopStringsLoader.resolve("en")
        val ru = DesktopStringsLoader.resolve("ru")
        val today = LocalDate.of(2026, 12, 26)

        assertEquals(en.t("date.today"), en.formatAddedAt("2026-12-26T10:15:00Z", today))
        assertEquals(ru.t("date.today"), ru.formatAddedAt("2026-12-26", today))
        assertEquals(en.t("date.yesterday"), en.formatAddedAt("2026-12-25", today))
        assertEquals(ru.t("date.yesterday"), ru.formatAddedAt("2026-12-25", today))
        assertEquals(en.tf("date.days_ago", 4L), en.formatAddedAt("2026-12-22", today))
        assertEquals(ru.tf("date.days_ago", 4L), ru.formatAddedAt("2026-12-22", today))
        val olderEn = en.formatAddedAt("2026-11-10T08:00:00Z", today)
        assertTrue(olderEn.contains("2026"), "Expected year in older formatted date: $olderEn")
        assertFalse(olderEn.contains("T08:00:00Z"), "Raw ISO suffix leaked: $olderEn")
        assertEquals("", en.formatAddedAt(null, today))
        assertEquals("", en.formatAddedAt("   ", today))

        val t1 = DesktopAudioTrack(
            id = "1", uri = "spotify:track:1", title = "Alpha", artist = "A", album = "Al",
            durationMs = 100_000L, source = DesktopTrackSource.SPOTIFY_WEB, addedAt = "2026-12-20T09:00:00Z",
        )
        val t2 = DesktopAudioTrack(
            id = "2", uri = "spotify:track:2", title = "Beta", artist = "B", album = "Al",
            durationMs = 120_000L, source = DesktopTrackSource.SPOTIFY_WEB, addedAt = "2026-12-26T09:00:00Z",
        )
        val t3 = DesktopAudioTrack(
            id = "3", uri = "spotify:track:3", title = "Gamma", artist = "C", album = "Al",
            durationMs = 140_000L, source = DesktopTrackSource.SPOTIFY_WEB, addedAt = "2026-12-23T09:00:00Z",
        )
        assertTrue(hasMeaningfulAddedAtColumn(listOf(t1, t2)))
        assertFalse(hasMeaningfulAddedAtColumn(listOf(t1.copy(addedAt = null))))

        val asc = sortDesktopTracks(listOf(t2, t3, t1), DesktopTrackSortState(DesktopTrackSortColumn.ADDED_AT, ascending = true))
        assertEquals(listOf("1", "3", "2"), asc.map { it.id })
        val desc = sortDesktopTracks(listOf(t1, t3, t2), DesktopTrackSortState(DesktopTrackSortColumn.ADDED_AT, ascending = false))
        assertEquals(listOf("2", "3", "1"), desc.map { it.id })
    }

    @Test
    fun artworkUrlCandidatesResolveSpotifyUrisAndUpgradeLowResCdnSizes() {
        val spotifyImage = DesktopArtworkLoader.resolveArtworkUrlCandidates("spotify:image:ab67706c0000da84deadbeef")
        assertEquals(
            listOf(
                "https://i.scdn.co/image/ab67706c0000da84deadbeef",
                "https://image-cdn-ak.spotifycdn.com/image/ab67706c0000da84deadbeef",
            ),
            spotifyImage,
        )

        val upgradedAlbum = DesktopArtworkLoader.resolveArtworkUrlCandidates(
            "https://i.scdn.co/image/ab67616d00001e021234567890abcdef",
        )
        assertEquals(
            listOf(
                "https://i.scdn.co/image/ab67616d0000b2731234567890abcdef",
                "https://i.scdn.co/image/ab67616d00001e021234567890abcdef",
            ),
            upgradedAlbum,
        )

        val upgradedArtist = DesktopArtworkLoader.resolveArtworkUrlCandidates(
            "https://i.scdn.co/image/ab6761610000f1781234567890abcdef",
        )
        assertEquals(
            listOf(
                "https://i.scdn.co/image/ab6761610000e5eb1234567890abcdef",
                "https://i.scdn.co/image/ab6761610000f1781234567890abcdef",
            ),
            upgradedArtist,
        )
        assertEquals(
            listOf("https://i.scdn.co/image/ab67616d000048511234567890abcdef"),
            DesktopArtworkLoader.resolveArtworkUrlCandidates(
                "https://i.scdn.co/image/ab67616d000048511234567890abcdef",
                preferHighRes = false,
            ),
        )
    }

    @Test
    fun byteBoundedMemoryLruEvictsEldestWithinBudgetAndDownscalesOversizedCovers() {
        assertEquals(32L * 1024L * 1024L, DesktopArtworkLoader.DEFAULT_MAX_MEMORY_BYTES)
        assertEquals(384, DesktopArtworkLoader.MAX_COVER_DIMENSION_PX)

        // Three 100x100 RGBA bitmaps = 3 * 40,000 = 120,000 bytes budget.
        val cache = ByteBoundedBitmapLruCache(maxBytes = 120_000L)
        val b1 = ImageBitmap(100, 100)
        val b2 = ImageBitmap(100, 100)
        val b3 = ImageBitmap(100, 100)
        val b4 = ImageBitmap(100, 100)
        val b5 = ImageBitmap(150, 100) // 60,000 bytes

        cache["k1"] = b1
        cache["k2"] = b2
        cache["k3"] = b3
        assertEquals(3, cache.entryCount())
        assertEquals(120_000L, cache.sizeBytes())

        // Touch k1 so k2 becomes the eldest LRU entry.
        assertSame(b1, cache["k1"])
        cache["k4"] = b4
        assertNull(cache["k2"], "Expected eldest LRU entry k2 to be evicted")
        assertSame(b1, cache["k1"])
        assertSame(b3, cache["k3"])
        assertSame(b4, cache["k4"])
        assertEquals(120_000L, cache.sizeBytes())

        // Inserting a 60,000-byte entry must evict two 40,000-byte entries so total <= 120,000.
        cache["k5"] = b5
        assertTrue(cache.sizeBytes() <= 120_000L, "Cache exceeded byte budget: ${cache.sizeBytes()}")
        assertEquals(100_000L, cache.sizeBytes())
        assertEquals(2, cache.entryCount())
        assertSame(b5, cache["k5"])

        // Verify 640x640 encoded cover PNG is downscaled to 384x384 on decode (~2.78x RAM cut per cover).
        val png640 = encodeSolidPng(width = 640, height = 640, argb = 0xFF1DB954.toInt())
        val decodedCover = DesktopArtworkLoader.decodeSkiaBitmap(png640)
        assertNotNull(decodedCover)
        assertEquals(384, decodedCover?.width)
        assertEquals(384, decodedCover?.height)
        assertEquals(589_824L, decodedCover?.let(DesktopArtworkLoader::estimateBitmapBytes))
    }

    @Test
    fun concurrentInFlightLoadsDeduplicateTwentyCallersAndSurviveSingleCallerCancellation() = runBlocking {
        val testKey = "url:https://cdn.revera.invalid/test-inflight-dedup-cover.jpg"
        DesktopArtworkLoader.evictMemoryKey(testKey)
        try {
            val invocations = AtomicInteger(0)
            val loaderEntered = CompletableDeferred<Unit>()
            val releaseGate = CompletableDeferred<Unit>()
            val expectedBitmap = ImageBitmap(64, 64)

            val callers = (0 until 20).map {
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    DesktopArtworkLoader.loadOrPut(testKey) {
                        invocations.incrementAndGet()
                        loaderEntered.complete(Unit)
                        releaseGate.await()
                        expectedBitmap
                    }
                }
            }

            loaderEntered.await()
            // Cancel caller 0 while in-flight; the remaining 19 callers must still receive the shared decode.
            callers[0].cancelAndJoin()
            releaseGate.complete(Unit)

            val results = callers.drop(1).awaitAll()
            assertEquals(19, results.size)
            results.forEach { bmp -> assertSame(expectedBitmap, bmp) }
            assertEquals(1, invocations.get(), "Expected 20 concurrent loads to execute fetcher once")

            // Subsequent load hits memory LRU without invoking fetcher again.
            val cachedHit = DesktopArtworkLoader.loadOrPut(testKey) {
                invocations.incrementAndGet()
                ImageBitmap(16, 16)
            }
            assertSame(expectedBitmap, cachedHit)
            assertEquals(1, invocations.get())
        } finally {
            DesktopArtworkLoader.evictMemoryKey(testKey)
        }
    }

    @Test
    fun pruneDiskCacheEvictsOldestImgFilesToStayWithin150MbBudget(@TempDir tempDir: Path) {
        assertEquals(150L * 1024L * 1024L, DesktopArtworkLoader.DEFAULT_MAX_DISK_CACHE_BYTES)
        val artworkDir = File(tempDir.toFile(), "artwork").apply { mkdirs() }
        val payload = ByteArray(4_096) { (it and 0xFF).toByte() }
        val baseTimeMs = 1_700_000_000_000L

        val files = (0 until 5).map { idx ->
            File(artworkDir, "cover-$idx.img").apply {
                writeBytes(payload)
                setLastModified(baseTimeMs + idx * 60_000L)
            }
        }
        val untouchedSidecar = File(artworkDir, "keep.meta").apply { writeBytes(payload) }

        DesktopArtworkLoader.pruneDiskCache(artworkDir, maxBytes = 10_000L)

        assertFalse(files[0].exists(), "Oldest file 0 should be pruned")
        assertFalse(files[1].exists(), "Oldest file 1 should be pruned")
        assertFalse(files[2].exists(), "Oldest file 2 should be pruned")
        assertTrue(files[3].exists(), "Recent file 3 should be retained")
        assertTrue(files[4].exists(), "Newest file 4 should be retained")
        assertTrue(untouchedSidecar.exists(), "Non-.img files must not be deleted by artwork pruning")
    }

    @Test
    fun downsampled48x48ColorExtractionPreservesQuadrantMeshAndAccentOnLarge512x512Bitmap() {
        val large512 = buildFourQuadrantBitmap(size = 512)
        val small32 = buildFourQuadrantBitmap(size = 32)

        val sampled = DesktopArtworkLoader.toSampledPixelMap(large512)
        assertNotNull(sampled)
        assertEquals(48, sampled?.width)
        assertEquals(48, sampled?.height)

        val largeMesh = DesktopArtworkLoader.extractMeshColors(key = null, bitmap = large512)
        val smallMesh = DesktopArtworkLoader.extractMeshColors(key = null, bitmap = small32)
        assertEquals(4, largeMesh.size)
        assertEquals(4, smallMesh.size)

        // Quadrant order: 0=Top-Left (Rose), 1=Top-Right (Emerald), 2=Bottom-Right (Royal Blue), 3=Bottom-Left (Amber)
        assertTrue(largeMesh[0].red > largeMesh[0].green + 0.35f && largeMesh[0].red > largeMesh[0].blue + 0.25f)
        assertTrue(largeMesh[1].green > largeMesh[1].red + 0.35f && largeMesh[1].green > largeMesh[1].blue + 0.15f)
        assertTrue(largeMesh[2].blue > largeMesh[2].red + 0.35f && largeMesh[2].blue > largeMesh[2].green + 0.25f)
        assertTrue(largeMesh[3].red > largeMesh[3].blue + 0.45f && largeMesh[3].green > largeMesh[3].blue + 0.30f)

        for (i in 0 until 4) {
            assertColorClose(smallMesh[i], largeMesh[i], tolerance = 0.06f)
        }

        val largeAccent = DesktopArtworkLoader.extractAccentColor(key = null, bitmap = large512)
        val smallAccent = DesktopArtworkLoader.extractAccentColor(key = null, bitmap = small32)
        assertNotNull(largeAccent)
        assertNotNull(smallAccent)
    }

    private fun buildFourQuadrantBitmap(size: Int): ImageBitmap {
        val half = size / 2f
        val surface = Surface.makeRasterN32Premul(size, size)
        try {
            val canvas = surface.canvas
            val paint = Paint().apply { isAntiAlias = false }
            paint.color = 0xFFE11D48.toInt()
            canvas.drawRect(Rect.makeXYWH(0f, 0f, half, half), paint)
            paint.color = 0xFF10B981.toInt()
            canvas.drawRect(Rect.makeXYWH(half, 0f, half, half), paint)
            paint.color = 0xFF2563EB.toInt()
            canvas.drawRect(Rect.makeXYWH(half, half, half, half), paint)
            paint.color = 0xFFF59E0B.toInt()
            canvas.drawRect(Rect.makeXYWH(0f, half, half, half), paint)
            val snapshot = surface.makeImageSnapshot()
            try {
                return snapshot.toComposeImageBitmap()
            } finally {
                snapshot.close()
            }
        } finally {
            surface.close()
        }
    }

    private fun encodeSolidPng(width: Int, height: Int, argb: Int): ByteArray {
        val surface = Surface.makeRasterN32Premul(width, height)
        try {
            val paint = Paint().apply { color = argb }
            surface.canvas.drawRect(Rect.makeWH(width.toFloat(), height.toFloat()), paint)
            val snapshot = surface.makeImageSnapshot()
            try {
                return snapshot.encodeToData(EncodedImageFormat.PNG)?.bytes ?: ByteArray(0)
            } finally {
                snapshot.close()
            }
        } finally {
            surface.close()
        }
    }

    private fun assertColorClose(expected: Color, actual: Color, tolerance: Float) {
        assertTrue(abs(expected.red - actual.red) <= tolerance, "Red mismatch: expected=$expected actual=$actual")
        assertTrue(abs(expected.green - actual.green) <= tolerance, "Green mismatch: expected=$expected actual=$actual")
        assertTrue(abs(expected.blue - actual.blue) <= tolerance, "Blue mismatch: expected=$expected actual=$actual")
    }
}
