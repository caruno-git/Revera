/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.player

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.myspoti.power.EnergySettings
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import com.music.spotui.data.DataSaver
import com.music.spotui.data.preferences.isCanvasWifiOnly
import com.music.spotui.di.Graph
import com.music.spotui.ui.components.SongBlend
import com.music.spotui.ui.look.MeshGradientBackground
import com.music.spotui.ui.look.MeshPalette
import com.music.spotui.ui.look.lerp
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.security.MessageDigest

/** The cover opening into the Canvas, and the clip's fade in. */
internal const val CANVAS_OPEN_MS = 720

/** How much closer the clip starts as it opens. */
internal const val CANVAS_OPEN_ZOOM = 0.08f

/** How much the sleeve grows as it opens into the clip. */
internal const val CANVAS_COVER_GROW = 0.12f

internal val CanvasShade = Brush.verticalGradient(
    listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0.05f), Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.8f)),
)

internal val TopHeroScrim = Brush.verticalGradient(
    0.00f to Color.Black.copy(alpha = 0.38f),
    0.55f to Color.Black.copy(alpha = 0.14f),
    1.00f to Color.Transparent,
)

private val PortraitBackdropShade = Brush.verticalGradient(
    0.00f to Color.Transparent,
    0.42f to Color.Black.copy(alpha = 0.14f),
    0.72f to Color.Black.copy(alpha = 0.22f),
    1.00f to Color.Black.copy(alpha = 0.16f),
)

/**
 * The Canvas of the song shown, as the Classic player finds it (same view model, cache and
 * settings: Canvases off, data saver, Wi-Fi only, energy saving); null when there is none.
 */
@Composable
internal fun rememberImmersiveCanvas(state: ImmersivePlayerState): String? {
    val context = LocalContext.current
    val vm: PlayerViewModel = viewModel()
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val allowed = energy.policy.allowCanvas && !DataSaver.active &&
        !(DataSaver.metered && isCanvasWifiOnly(context))
    val trackId = state.trackId
    LaunchedEffect(trackId, allowed, state.buffering) {
        vm.loadCanvas(if (allowed) trackId else "", allowFetch = !state.buffering)
    }
    val canvas = vm.canvasState.value
    // Known already (looked up when the song started): this very frame, not one later.
    val known = remember(trackId) { Graph.api.knownCanvas(trackId)?.getOrNull() }
    return (if (canvas.trackId == trackId) canvas.url else known).takeIf { allowed && trackId.isNotBlank() && !state.adPlaying }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun PlayerBackdrop(
    palette: MeshPalette,
    outgoing: MeshPalette,
    blend: SongBlend?,
    trackKey: String,
    coverUrl: String = "",
    portrait: Boolean = false,
) {
    MeshGradientBackground(
        palette = if (blend == null) palette else lerp(outgoing, palette, blend.progress()),
        trackKey = trackKey,
        colorFadeMillis = if (blend == null) 1400 else 250,
    )
    if (portrait && coverUrl.isNotBlank()) {
        GlideImage(
            model = coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1.35f
                    scaleY = -1.35f
                    alpha = 0.44f
                },
            requestBuilderTransform = { it.override(96).transform(BackdropBlurTransformation) },
        )
    }
    if (portrait) {
        Box(Modifier.fillMaxSize().background(PortraitBackdropShade))
    }
}

private object BackdropBlurTransformation : BitmapTransformation() {
    private val ID_BYTES = "revera.backdrop.blur.v1".toByteArray(Charsets.UTF_8)

    override fun updateDiskCacheKey(messageDigest: MessageDigest) {
        messageDigest.update(ID_BYTES)
    }

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = ID_BYTES.contentHashCode()

    override fun transform(
        pool: BitmapPool,
        toTransform: Bitmap,
        outWidth: Int,
        outHeight: Int,
    ): Bitmap {
        val w = toTransform.width.coerceAtLeast(1)
        val h = toTransform.height.coerceAtLeast(1)
        val out = pool.get(w, h, Bitmap.Config.ARGB_8888)
        val src = if (toTransform.config == Bitmap.Config.ARGB_8888) {
            toTransform
        } else {
            toTransform.copy(Bitmap.Config.ARGB_8888, false)
        }
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        src.getPixels(a, 0, w, 0, 0, w, h)
        if (src !== toTransform) src.recycle()
        boxBlur(a, b, w, h, radius = 10)
        boxBlur(b, a, w, h, radius = 10)
        out.setPixels(a, 0, w, 0, 0, w, h)
        return out
    }

    private fun boxBlur(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val tmp = IntArray(w * h)
        val div = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (k in -radius..radius) {
                val c = src[row + k.coerceIn(0, w - 1)]
                sa += (c ushr 24) and 0xff; sr += (c ushr 16) and 0xff; sg += (c ushr 8) and 0xff; sb += c and 0xff
            }
            for (x in 0 until w) {
                tmp[row + x] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val outC = src[row + (x - radius).coerceIn(0, w - 1)]
                val inC = src[row + (x + radius + 1).coerceIn(0, w - 1)]
                sa += ((inC ushr 24) and 0xff) - ((outC ushr 24) and 0xff)
                sr += ((inC ushr 16) and 0xff) - ((outC ushr 16) and 0xff)
                sg += ((inC ushr 8) and 0xff) - ((outC ushr 8) and 0xff)
                sb += (inC and 0xff) - (outC and 0xff)
            }
        }
        for (x in 0 until w) {
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (k in -radius..radius) {
                val c = tmp[k.coerceIn(0, h - 1) * w + x]
                sa += (c ushr 24) and 0xff; sr += (c ushr 16) and 0xff; sg += (c ushr 8) and 0xff; sb += c and 0xff
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val outC = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                val inC = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                sa += ((inC ushr 24) and 0xff) - ((outC ushr 24) and 0xff)
                sr += ((inC ushr 16) and 0xff) - ((outC ushr 16) and 0xff)
                sg += ((inC ushr 8) and 0xff) - ((outC ushr 8) and 0xff)
                sb += (inC and 0xff) - (outC and 0xff)
            }
        }
    }
}
