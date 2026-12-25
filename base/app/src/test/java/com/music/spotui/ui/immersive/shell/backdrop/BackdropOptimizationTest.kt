package com.music.spotui.ui.immersive.shell.backdrop

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.immersive.lyrics.BlurEffectCache
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.BackdropReaderTracker
import com.music.spotui.ui.immersive.shell.backdrop.effects.blur
import com.music.spotui.ui.immersive.shell.backdrop.highlight.HighlightRecordCache
import com.music.spotui.ui.immersive.shell.backdrop.highlight.HighlightStyle
import com.music.spotui.ui.immersive.shell.backdrop.internal.AmbientHighlightShaderString
import com.music.spotui.ui.immersive.shell.backdrop.internal.DefaultHighlightShaderString
import com.music.spotui.ui.immersive.shell.backdrop.internal.RoundedRectRefractionShaderString
import com.music.spotui.ui.immersive.shell.backdrop.internal.RoundedRectRefractionWithDispersionShaderString
import com.music.spotui.ui.immersive.shell.backdrop.shadow.ShadowRecordCache
import com.music.spotui.ui.immersive.shell.shouldUseInlineLensBlur
import com.music.spotui.ui.look.MeshBlurCache
import com.music.spotui.ui.look.computeMeshBlurLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackdropOptimizationTest {

    @Test fun highlightRecordCacheHitsOnIdenticalAndAlphaOnlyChanges() {
        val cache = HighlightRecordCache()
        val outline = Outline.Rounded(RoundRect(Rect(0f, 0f, 200f, 60f), CornerRadius(30f)))
        val size = Size(200f, 60f)

        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 0.75.dp, 0.375.dp, HighlightStyle.Default))
        // Identical inputs hit the cache (alpha is applied on the GraphicsLayer, not recorded).
        assertFalse(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 0.75.dp, 0.375.dp, HighlightStyle.Default))
    }

    @Test fun highlightRecordCacheMissesOnInputChangesAndGenericOutline() {
        val cache = HighlightRecordCache()
        val outline = Outline.Rectangle(Rect(0f, 0f, 200f, 60f))
        val size = Size(200f, 60f)

        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 0.75.dp, 0.375.dp, HighlightStyle.Default))
        assertTrue(cache.needsRecord(outline, Size(210f, 60f), 3f, LayoutDirection.Ltr, 0.75.dp, 0.375.dp, HighlightStyle.Default))
        assertTrue(cache.needsRecord(outline, Size(210f, 60f), 3f, LayoutDirection.Ltr, 1.dp, 0.375.dp, HighlightStyle.Default))
        assertTrue(cache.needsRecord(outline, Size(210f, 60f), 3f, LayoutDirection.Ltr, 1.dp, 0.5.dp, HighlightStyle.Default))
        assertTrue(cache.needsRecord(outline, Size(210f, 60f), 3f, LayoutDirection.Ltr, 1.dp, 0.5.dp, HighlightStyle.Ambient))
        assertTrue(cache.needsRecord(outline, Size(210f, 60f), 2f, LayoutDirection.Ltr, 1.dp, 0.5.dp, HighlightStyle.Ambient))
        assertTrue(cache.needsRecord(outline, Size(210f, 60f), 2f, LayoutDirection.Rtl, 1.dp, 0.5.dp, HighlightStyle.Ambient))

        val generic = Outline.Generic(Path())
        assertTrue(cache.needsRecord(generic, Size(210f, 60f), 2f, LayoutDirection.Rtl, 1.dp, 0.5.dp, HighlightStyle.Ambient))
        assertTrue(cache.needsRecord(generic, Size(210f, 60f), 2f, LayoutDirection.Rtl, 1.dp, 0.5.dp, HighlightStyle.Ambient))

        cache.reset()
        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 0.75.dp, 0.375.dp, HighlightStyle.Default))
    }

    @Test fun shadowRecordCacheHitsAndMissesAppropriately() {
        val cache = ShadowRecordCache()
        val outline = Outline.Rounded(RoundRect(Rect(0f, 0f, 200f, 60f), CornerRadius(30f)))
        val size = Size(200f, 60f)
        val color = Color.Black.copy(alpha = 0.22f)

        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 54f, 0f, 0f, color))
        assertFalse(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 54f, 0f, 0f, color))

        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 36f, 0f, 0f, color))
        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 36f, 2f, 0f, color))
        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 36f, 2f, 4f, color))
        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 36f, 2f, 4f, Color.Red))
        assertTrue(cache.needsRecord(outline, Size(220f, 60f), 3f, LayoutDirection.Ltr, 36f, 2f, 4f, Color.Red))

        val generic = Outline.Generic(Path())
        assertTrue(cache.needsRecord(generic, Size(220f, 60f), 3f, LayoutDirection.Ltr, 36f, 2f, 4f, Color.Red))
        assertTrue(cache.needsRecord(generic, Size(220f, 60f), 3f, LayoutDirection.Ltr, 36f, 2f, 4f, Color.Red))

        cache.reset()
        assertTrue(cache.needsRecord(outline, size, 3f, LayoutDirection.Ltr, 54f, 0f, 0f, color))
    }

    @Test fun blurEffectCacheReusesAndClearsProperly() {
        val cache = BlurEffectCache()
        assertNull(cache.get(0f))
        assertNull(cache.get(-2f))

        val first = cache.get(8f)
        val same = cache.get(8f)
        assertSame(first, same)

        val changed = cache.get(12f)
        assertNotSame(first, changed)
        assertNull(cache.get(Float.NaN))
        assertNull(cache.get(Float.POSITIVE_INFINITY))
        assertNull(cache.get(0f))
    }

    @Test fun unspecifiedSizeAndNonFiniteBlurRadiusAreRejectedBeforeCreatingRenderEffect() {
        assertFalse(hasValidBackdropSize(Size.Unspecified))
        assertFalse(hasValidBackdropSize(Size.Zero))
        assertFalse(hasValidBackdropSize(Size(Float.NaN, 100f)))
        assertFalse(hasValidBackdropSize(Size(100f, Float.POSITIVE_INFINITY)))
        assertTrue(hasValidBackdropSize(Size(100f, 48f)))

        val scope = object : BackdropEffectScopeImpl() {
            override val shape: androidx.compose.ui.graphics.Shape = androidx.compose.ui.graphics.RectangleShape
        }
        scope.apply { blur(Float.NaN) }
        assertNull("blur(NaN) must not produce a BlurEffect", scope.renderEffect)
        scope.apply { blur(Float.POSITIVE_INFINITY) }
        assertNull("blur(Infinity) must not produce a BlurEffect", scope.renderEffect)
    }

    @Test fun shadersKeepFp32GeometryAndFixRadiusAtCenteredCoord() {
        val shaders = listOf(
            "RoundedRectRefraction" to RoundedRectRefractionShaderString,
            "RoundedRectRefractionWithDispersion" to RoundedRectRefractionWithDispersionShaderString,
            "DefaultHighlight" to DefaultHighlightShaderString,
            "AmbientHighlight" to AmbientHighlightShaderString,
        )
        val forbiddenFp16Geometry = Regex("""\bhalf[234]?\s+(coord|centeredCoord|halfSize|cornerCoord|refractedCoord|dispersedCoord)\b""")
        for ((name, source) in shaders) {
            assertTrue("$name must call radiusAt(centeredCoord, cornerRadii)", source.contains("radiusAt(centeredCoord, cornerRadii)"))
            assertFalse("$name must not declare geometry as half", forbiddenFp16Geometry.containsMatchIn(source))
        }
        assertTrue(RoundedRectRefractionShaderString.contains("uniform float blurRadius;"))
        assertTrue(RoundedRectRefractionWithDispersionShaderString.contains("uniform float blurRadius;"))
        assertTrue(RoundedRectRefractionWithDispersionShaderString.contains("sampleBackdrop("))
    }

    @Test fun backdropReaderTrackerCountsWithoutUnderflow() {
        val tracker = BackdropReaderTracker()
        assertFalse(tracker.hasReaders)
        assertEquals(0, tracker.readerCount)

        tracker.detach()
        assertFalse(tracker.hasReaders)
        assertEquals(0, tracker.readerCount)

        tracker.attach()
        tracker.attach()
        assertTrue(tracker.hasReaders)
        assertEquals(2, tracker.readerCount)

        tracker.detach()
        assertTrue(tracker.hasReaders)
        assertEquals(1, tracker.readerCount)

        tracker.detach()
        assertFalse(tracker.hasReaders)
        assertEquals(0, tracker.readerCount)
    }

    @Test fun inlineLensBlurAppliesToThinBarsAndLeavesLargeSheetsChained() {
        assertTrue(shouldUseInlineLensBlur(0f))
        assertTrue(shouldUseInlineLensBlur(0.24f))
        assertFalse(shouldUseInlineLensBlur(0.5f))
        assertFalse(shouldUseInlineLensBlur(1f))
        assertFalse(shouldUseInlineLensBlur(Float.NaN))
    }

    @Test fun meshBlurLayoutDownscalesLargeSurfacesAndCachesBlurEffect() {
        val small = computeMeshBlurLayout(180, 180)
        assertEquals(IntSize(180, 180), small.childSize)
        assertEquals(1f, small.resolutionScale, 1e-4f)

        val large = computeMeshBlurLayout(720, 1650)
        assertEquals(IntSize(180, 413), large.childSize)
        assertTrue(large.resolutionScale <= 0.26f)
        assertTrue(large.displayScale >= 5.0f)

        val blurCache = MeshBlurCache()
        assertNull(blurCache.get(0f))
        assertNull(blurCache.get(Float.NaN))
        assertNull(blurCache.get(Float.POSITIVE_INFINITY))
        val first = blurCache.get(16f)
        assertSame(first, blurCache.get(16f))
        assertNotSame(first, blurCache.get(20f))
    }
}
