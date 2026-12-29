/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/components/LiquidGlass.kt at edc1e6f.
 * Modified for Myspoti, 2026-10.
 */
package com.music.spotui.ui.immersive.shell

import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.Density
import app.myspoti.host.android.AppLog
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.shell.backdrop.Backdrop
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.LayerBackdrop

/**
 * The page under the glass, laid on the page colour so the blur never runs into transparency
 * (where it does, the sharp page shows through the glass). Draws nothing but [Immersive.GlassFill]
 * when it cannot sample the page: the glass is inside the recorded page itself (it would draw the
 * page into itself). A glass in another window (a sheet) samples the page by screen position.
 */
internal class PageBackdrop(private val page: LayerBackdrop) : Backdrop {
    override val isCoordinatesDependent: Boolean = true

    override fun onAttachReader() {
        page.onAttachReader()
    }

    override fun onDetachReader() {
        page.onDetachReader()
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val source = page.layerCoordinates
        page.moves // read: a page sliding or arriving redraws this glass on every frame
        if (coordinates == null || source == null || !source.isAttached || !coordinates.isAttached ||
            page.isInsideSource(coordinates)
        ) {
            report(false, source, coordinates, false, false, page)
            drawRect(Immersive.GlassFill, topLeft = FAR_TOP_LEFT, size = FAR_SIZE)
            return
        }
        val sameWindow = source.findRoot() === coordinates.findRoot()
        // Another window (the sheet's dialog): each recorded layer is drawn at the surface's
        // position on the screen, which is what both windows share.
        val usable = sameWindow || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        report(usable, source, coordinates, true, sameWindow, page)
        drawRect(if (usable) Immersive.Page else Immersive.GlassFill, topLeft = FAR_TOP_LEFT, size = FAR_SIZE)
        if (!usable) return
        if (sameWindow) {
            with(page) { drawBackdrop(density, coordinates, layerBlock) }
        } else {
            val surface = coordinates.positionOnScreen()
            with(page) { drawSources { src -> surface - src.positionOnScreen() } }
        }
    }

    /**
     * One Logcat line per change of state (at most a handful per run): whether the shared page
     * recording is attached and non-empty, which a diagnostic report then proves or disproves.
     */
    private fun report(
        usable: Boolean,
        source: LayoutCoordinates?,
        coordinates: LayoutCoordinates?,
        attached: Boolean,
        sameWindow: Boolean,
        page: LayerBackdrop,
    ) {
        if (reports >= 14) return
        val recorded = page.recordedSize()
        val line = buildString {
            append("glass: ")
            append(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) "LENS" else "LIVE_BLUR")
            if (recorded.width > 0 && recorded.height > 0) append(" backdrop recorded ${recorded.width}x${recorded.height}")
            else append(" backdrop empty (0x0)")
            append(if (usable) ", sampled" else ", NOT sampled")
            if (coordinates != null && coordinates.isAttached) append(" for a ${coordinates.size.width}x${coordinates.size.height} surface")
            if (!usable) {
                append(" [page coordinates ").append(if (source == null) "null" else if (source.isAttached) "attached" else "detached")
                append(", surface ").append(if (coordinates == null) "null" else if (coordinates.isAttached) "attached" else "detached")
                append(", same window ").append(sameWindow)
                append(", surface inside page ").append(attached.not() && coordinates != null && page.isInsideSource(coordinates))
                append("]")
            }
        }
        if (line == lastReport || reports >= 14) return
        lastReport = line
        reports++
        AppLog.d(line)
    }

    private companion object {
        @Volatile var lastReport: String? = null
        @Volatile var reports = 0

        // Past every edge, whatever the scale and padding of the recording.
        val FAR_TOP_LEFT = Offset(-20_000f, -20_000f)
        val FAR_SIZE = Size(40_000f, 40_000f)
    }
}

private fun LayoutCoordinates.findRoot(): LayoutCoordinates {
    var c = this
    while (true) c = c.parentCoordinates ?: return c
}
