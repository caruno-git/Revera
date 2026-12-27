package com.music.spotui.di

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.palette.graphics.Palette as AndroidPalette
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import java.util.Collections

/**
 * Side of the cover decode for colours and the mesh gradient. Glide keys its decodes on the size,
 * so one size means the cover is decoded once for both.
 */
const val COVER_DECODE_PX = 128

class Palette {
    companion object {
        /** The tint when a cover gives none (none loaded). */
        val NEUTRAL = Color(0xFF2A2A2A)

        // Cover colours already computed (process-wide): a screen opening on a known
        // cover gets its colour in the first frame instead of popping in afterwards.
        private val colors = Collections.synchronizedMap(
            object : LinkedHashMap<String, Color>(64, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>?) = size > 200
            },
        )

        fun cachedSecond(imageUrl: String): Color? = colors["2|$imageUrl"]
        fun cachedFirst(imageUrl: String): Color? = colors["1|$imageUrl"]

        /**
         * The first colour carries white text and icons (mini player, player gradient). A cover
         * with no dark swatch gets darkened along the same hue until white reads cleanly on it.
         */
        internal fun readableUnderWhite(c: Color): Color {
            var out = c
            var t = 0f
            while (out.luminance() > MAX_TINT_LUMINANCE && t < 0.8f) {
                t += 0.05f
                out = lerp(c, Color.Black, t)
            }
            return out
        }

        /** White on a colour of this luminance has a contrast ratio of about 5.5:1. */
        private const val MAX_TINT_LUMINANCE = 0.14f
    }

    fun extractFirstColorFromImageUrl(context: Context, imageUrl: String, onColorExtracted: (Color) -> Unit) {
        extractColor(context, imageUrl, primaryFirst = true, resizeArea = null, onColorExtracted = onColorExtracted)
    }

    fun extractSecondColorFromCoverUrl(context: Context, imageUrl: String, onColorExtracted: (Color) -> Unit) {
        extractColor(context, imageUrl, primaryFirst = false, resizeArea = 50 * 50, onColorExtracted = onColorExtracted)
    }

    private fun extractColor(
        context: Context,
        imageUrl: String,
        primaryFirst: Boolean,
        resizeArea: Int?,
        onColorExtracted: (Color) -> Unit,
    ) {
        val primaryKey = if (primaryFirst) "1|$imageUrl" else "2|$imageUrl"
        val secondaryKey = if (primaryFirst) "2|$imageUrl" else "1|$imageUrl"
        colors[primaryKey]?.let { onColorExtracted(it); return }
        Glide.with(context)
            .asBitmap()
            .load(imageUrl)
            .override(COVER_DECODE_PX, COVER_DECODE_PX)
            .disallowHardwareConfig()
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    val builder = AndroidPalette.from(resource)
                    if (resizeArea != null) builder.resizeBitmapArea(resizeArea)
                    builder.generate { palette ->
                        val firstColor = firstColorFrom(palette)
                        val secondColor = secondColorFrom(palette)
                        val primary = if (primaryFirst) firstColor else secondColor
                        val secondary = if (primaryFirst) secondColor else firstColor
                        if (primary != null) {
                            colors[primaryKey] = primary
                            onColorExtracted(primary)
                        }
                        if (secondary != null) {
                            synchronized(colors) {
                                if (!colors.containsKey(secondaryKey)) colors[secondaryKey] = secondary
                            }
                        }
                    }
                }

                override fun onLoadCleared(placeholder: Drawable?) {}

                // No cover (failed load): a neutral tint, never the song before's.
                override fun onLoadFailed(errorDrawable: Drawable?) { onColorExtracted(NEUTRAL) }
            })
    }

    private fun firstColorFrom(palette: AndroidPalette?): Color? =
        palette?.let { it.darkVibrantSwatch ?: it.darkMutedSwatch ?: it.dominantSwatch ?: it.vibrantSwatch }
            ?.rgb?.let { readableUnderWhite(Color(it or (0xFF shl 24))) }

    private fun secondColorFrom(palette: AndroidPalette?): Color? =
        palette?.let { it.mutedSwatch ?: it.darkMutedSwatch ?: it.dominantSwatch ?: it.vibrantSwatch }
            ?.rgb?.let { Color(it or (0xFF shl 24)) }
}
