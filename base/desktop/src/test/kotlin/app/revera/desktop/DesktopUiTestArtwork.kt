/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop

import androidx.compose.ui.graphics.toComposeImageBitmap
import app.revera.desktop.ui.DesktopArtworkLoader
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

internal object DesktopUiTestArtwork {
    const val COVER_NORTHERN = "memory://cover/northern-lights"
    const val COVER_ANALOG = "memory://cover/analog-drift"
    const val COVER_NIGHT_BUS = "memory://cover/night-bus"
    const val COVER_NIGHT_CODING = "memory://cover/night-coding"
    const val COVER_DAILY_1 = "memory://cover/daily-mix-1"
    const val COVER_RELEASE = "memory://cover/release-radar"
    const val COVER_DISCOVER = "memory://cover/discover-weekly"
    const val COVER_ON_REPEAT = "memory://cover/on-repeat"
    const val COVER_HUSKY = "memory://cover/husky"
    const val COVER_SOLID_RED = "memory://cover/solid-red-bw"

    private var seeded = false

    fun seedAll() {
        if (seeded) return
        seeded = true
        seed(COVER_NORTHERN, 0xFF0A2239.toInt(), 0xFF14B8A6.toInt(), 0xFFFB7185.toInt(), 0xFFFDE68A.toInt(), 0)
        seed(COVER_ANALOG, 0xFF2B1012.toInt(), 0xFFEA580C.toInt(), 0xFFFBBF24.toInt(), 0xFFFFEDD5.toInt(), 1)
        seed(COVER_NIGHT_BUS, 0xFF0F172A.toInt(), 0xFF38BDF8.toInt(), 0xFF818CF8.toInt(), 0xFFE0F2FE.toInt(), 2)
        seed(COVER_NIGHT_CODING, 0xFF16132B.toInt(), 0xFF7C3AED.toInt(), 0xFFEC4899.toInt(), 0xFF67E8F9.toInt(), 3)
        seed(COVER_DAILY_1, 0xFF0B2E22.toInt(), 0xFF10B981.toInt(), 0xFF34D399.toInt(), 0xFFFEF08A.toInt(), 0)
        seed(COVER_RELEASE, 0xFF2A0E24.toInt(), 0xFFE11D48.toInt(), 0xFFFB923C.toInt(), 0xFFFCE7F3.toInt(), 2)
        seed(COVER_DISCOVER, 0xFF0D1F3C.toInt(), 0xFF2563EB.toInt(), 0xFF06B6D4.toInt(), 0xFFCFFAFE.toInt(), 1)
        seed(COVER_ON_REPEAT, 0xFF27180B.toInt(), 0xFFD97706.toInt(), 0xFFF43F5E.toInt(), 0xFFFEF3C7.toInt(), 3)
        seed(COVER_HUSKY, 0xFF1F2937.toInt(), 0xFF6366F1.toInt(), 0xFF22D3EE.toInt(), 0xFFFFFFFF.toInt(), 0)
        seedSolidRedWithBwCenter(COVER_SOLID_RED)
    }

    private fun seedSolidRedWithBwCenter(url: String) {
        val size = 320
        val surface = Surface.makeRasterN32Premul(size, size)
        try {
            val canvas = surface.canvas
            val paint = Paint().apply { isAntiAlias = true }
            // Pure acidic red background reproducing the problematic monochrome cover edge case.
            paint.color = 0xFFE50000.toInt()
            canvas.drawRect(Rect.makeWH(size.toFloat(), size.toFloat()), paint)
            // High-contrast monochrome photo insert in center.
            paint.color = 0xFF121212.toInt()
            canvas.drawRect(Rect.makeXYWH(76f, 76f, 168f, 168f), paint)
            paint.color = 0xFFEDEDED.toInt()
            canvas.drawCircle(160f, 138f, 34f, paint)
            paint.color = 0xFF9A9A9A.toInt()
            canvas.drawRect(Rect.makeXYWH(106f, 178f, 108f, 44f), paint)
            DesktopArtworkLoader.seedArtworkCache(url, surface.makeImageSnapshot().toComposeImageBitmap())
        } finally {
            surface.close()
        }
    }

    private fun seed(
        url: String,
        bgColor: Int,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        motif: Int,
    ) {
        val size = 320
        val surface = Surface.makeRasterN32Premul(size, size)
        try {
            val canvas = surface.canvas
            val paint = Paint().apply { isAntiAlias = true }

            paint.color = bgColor
            canvas.drawRect(Rect.makeWH(size.toFloat(), size.toFloat()), paint)

            paint.maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, 46f, true)
            paint.color = primaryColor
            canvas.drawCircle(size * 0.28f, size * 0.30f, size * 0.44f, paint)
            paint.color = secondaryColor
            canvas.drawCircle(size * 0.78f, size * 0.72f, size * 0.42f, paint)
            paint.color = accentColor
            canvas.drawCircle(size * 0.72f, size * 0.22f, size * 0.20f, paint)
            paint.maskFilter = null

            when (motif) {
                0 -> {
                    paint.color = 0xCC0A0A0F.toInt()
                    canvas.drawCircle(size * 0.50f, size * 0.52f, size * 0.26f, paint)
                    paint.color = accentColor
                    canvas.drawCircle(size * 0.50f, size * 0.52f, size * 0.10f, paint)
                }

                1 -> {
                    paint.color = 0xD8FFFFFF.toInt()
                    val heights = floatArrayOf(0.24f, 0.48f, 0.36f, 0.58f, 0.28f)
                    for (i in heights.indices) {
                        val barW = 24f
                        val x = 68f + i * 40f
                        val h = size * heights[i]
                        canvas.drawRect(Rect.makeXYWH(x, size * 0.78f - h, barW, h), paint)
                    }
                }

                2 -> {
                    paint.color = 0xCCFFFFFF.toInt()
                    canvas.drawRect(Rect.makeXYWH(0f, size * 0.62f, size.toFloat(), 6f), paint)
                    paint.color = accentColor
                    canvas.drawCircle(size * 0.50f, size * 0.48f, size * 0.19f, paint)
                }

                else -> {
                    paint.color = 0x44FFFFFF
                    canvas.drawRect(Rect.makeXYWH(48f, 48f, size - 96f, 10f), paint)
                    paint.color = accentColor
                    canvas.drawRect(Rect.makeXYWH(48f, 212f, size * 0.56f, 16f), paint)
                    paint.color = 0xCCFFFFFF.toInt()
                    canvas.drawRect(Rect.makeXYWH(48f, 240f, size * 0.36f, 10f), paint)
                }
            }

            DesktopArtworkLoader.seedArtworkCache(url, surface.makeImageSnapshot().toComposeImageBitmap())
        } finally {
            surface.close()
        }
    }
}
