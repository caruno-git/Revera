/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopVolumeControlUiTest {

    @Test
    fun sanitizeVolumeFractionHandlesNonFiniteAndBounds() {
        assertEquals(0.5f, sanitizeVolumeFraction(Float.NaN, fallback = 0.5f))
        assertEquals(0.25f, sanitizeVolumeFraction(Float.POSITIVE_INFINITY, fallback = 0.25f))
        assertEquals(0f, sanitizeVolumeFraction(-0.4f))
        assertEquals(1f, sanitizeVolumeFraction(1.6f))
        assertEquals(0.62f, sanitizeVolumeFraction(0.62f), 0.0001f)
    }

    @Test
    fun volumeControlDragHoldsPendingTargetUnmutesAndHandlesMuteClick() {
        var reportedVolume by mutableFloatStateOf(0.80f)
        var reportedMuted by mutableStateOf(true)
        val emittedVolumes = ArrayList<Float>()
        var toggleMuteCalls = 0

        val scene = ImageComposeScene(width = 240, height = 60, density = Density(1f)) {
            Box {
                DesktopVolumeControl(
                    volume = reportedVolume,
                    muted = reportedMuted,
                    onToggleMute = {
                        toggleMuteCalls++
                        reportedMuted = !reportedMuted
                    },
                    onVolumeChange = { next -> emittedVolumes += next },
                    sliderWidth = 100.dp,
                    buttonSize = 36.dp,
                )
            }
        }
        try {
            scene.render(nanoTime = 0L)
            // Muted displays 0f on slider.
            assertEquals(0f, findProgressFraction(scene), 0.001f)

            // Slider starts at x = 36 (buttonSize) + 4 (gap) = 40px, width = 100px.
            // Dragging to x = 90px (50% of slider) while muted must immediately unmute visually and emit ~0.5f.
            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = Offset(90f, 18f),
                buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary,
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = Offset(90f, 18f),
                buttons = PointerButtons(isPrimaryPressed = false),
                button = PointerButton.Primary,
            )
            scene.render(nanoTime = 16_000_000L)

            assertTrue(emittedVolumes.isNotEmpty(), "Expected volume change callback on slider click")
            assertEquals(0.50f, emittedVolumes.last(), 0.02f)
            // Before controller state catches up (still muted=true, volume=0.80f), slider must hold ~0.50f (no snap-back).
            assertEquals(0.50f, findProgressFraction(scene), 0.02f)

            // Controller confirms new volume and unmuted state.
            reportedVolume = 0.50f
            reportedMuted = false
            scene.render(nanoTime = 32_000_000L)
            assertEquals(0.50f, findProgressFraction(scene), 0.02f)

            // Clicking the mute icon (x=18, y=18) toggles mute immediately even right after drag.
            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = Offset(18f, 18f),
                buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary,
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = Offset(18f, 18f),
                buttons = PointerButtons(isPrimaryPressed = false),
                button = PointerButton.Primary,
            )
            scene.render(nanoTime = 48_000_000L)
            assertEquals(1, toggleMuteCalls)
            assertEquals(0f, findProgressFraction(scene), 0.001f)
        } finally {
            scene.close()
        }
    }

    @Test
    fun volumeControlDoesNotFreezeAfterExternalUpdatesAndConsecutiveDrags() {
        var reportedVolume by mutableFloatStateOf(0.85f)
        var reportedMuted by mutableStateOf(false)
        val emittedVolumes = ArrayList<Float>()

        val scene = ImageComposeScene(width = 240, height = 60, density = Density(1f)) {
            Box {
                DesktopVolumeControl(
                    volume = reportedVolume,
                    muted = reportedMuted,
                    onToggleMute = { reportedMuted = !reportedMuted },
                    onVolumeChange = { next ->
                        emittedVolumes += next
                        reportedVolume = next
                    },
                    sliderWidth = 100.dp,
                    buttonSize = 36.dp,
                )
            }
        }
        try {
            scene.render(nanoTime = 0L)
            assertEquals(0.85f, findProgressFraction(scene), 0.01f)

            // Drag to 20% (x = 40 + 20 = 60).
            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = Offset(80f, 18f),
                buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary,
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Move,
                position = Offset(60f, 18f),
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = Offset(60f, 18f),
                buttons = PointerButtons(isPrimaryPressed = false),
                button = PointerButton.Primary,
            )
            scene.render(nanoTime = 16_000_000L)
            assertEquals(0.20f, reportedVolume, 0.02f)
            assertEquals(0.20f, findProgressFraction(scene), 0.02f)

            // External keyboard volume shortcut changes reportedVolume to 0.75f -> slider must adopt it.
            reportedVolume = 0.75f
            scene.render(nanoTime = 32_000_000L)
            assertEquals(0.75f, findProgressFraction(scene), 0.02f)
        } finally {
            scene.close()
        }
    }

    private fun findProgressFraction(scene: ImageComposeScene): Float {
        for (owner in scene.semanticsOwners) {
            val found = findProgressInTree(owner.unmergedRootSemanticsNode)
            if (found != null) return found
        }
        error("ProgressBarRangeInfo node not found in semantics tree")
    }

    private fun findProgressInTree(node: SemanticsNode): Float? {
        node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let { return it.current }
        for (child in node.children) {
            val found = findProgressInTree(child)
            if (found != null) return found
        }
        return null
    }
}
