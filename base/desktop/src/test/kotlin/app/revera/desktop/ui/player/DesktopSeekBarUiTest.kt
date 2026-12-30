/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.revera.desktop.ui.look.DesktopThinSlider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class DesktopSeekBarUiTest {

    @Test
    fun seekMathNormalizesBoundsHandlesNonFiniteAndPreservesLongDurationPrecision() {
        assertEquals(0f, normalizeSeekFraction(5_000L, 0L))
        assertEquals(0f, normalizeSeekFraction(-100L, 180_000L))
        assertEquals(1f, normalizeSeekFraction(250_000L, 180_000L))
        assertEquals(0.5f, normalizeSeekFraction(90_000L, 180_000L), 0.0001f)

        assertEquals(0L, fractionToSeekPositionMs(Float.NaN, 180_000L))
        assertEquals(0L, fractionToSeekPositionMs(Float.POSITIVE_INFINITY, 180_000L))
        assertEquals(0L, fractionToSeekPositionMs(-0.2f, 180_000L))
        assertEquals(180_000L, fractionToSeekPositionMs(1.4f, 180_000L))
        assertEquals(0L, fractionToSeekPositionMs(0.5f, 0L))

        // Long 3-hour mix (10,800,000ms) keeps exact midpoint without float truncation drift.
        val threeHoursMs = 10_800_000L
        assertEquals(5_400_000L, fractionToSeekPositionMs(0.5f, threeHoursMs))
        assertEquals(threeHoursMs, fractionToSeekPositionMs(1.0f, threeHoursMs))
    }

    @Test
    fun pendingSeekSettleToleranceProtectsShortSeeksAndProjectsElapsedPlayback() {
        // Short 800ms seek uses tight 400ms tolerance so stale pre-seek position does NOT clear hold.
        assertEquals(400L, computeSeekSettleToleranceMs(seekTargetMs = 10_800L, seekOriginMs = 10_000L))
        assertFalse(
            isPendingSeekSettled(
                reportedPosMs = 10_200L,
                pendingTargetMs = 10_800L,
                pendingOriginMs = 10_000L,
                elapsedSinceSeekMs = 100L,
                isPlaying = true,
                speedFactor = 1.0f,
                durationMs = 180_000L,
            ),
        )
        // Fresh position matching target + elapsed clears hold.
        assertTrue(
            isPendingSeekSettled(
                reportedPosMs = 11_050L,
                pendingTargetMs = 10_800L,
                pendingOriginMs = 10_000L,
                elapsedSinceSeekMs = 250L,
                isPlaying = true,
                speedFactor = 1.0f,
                durationMs = 180_000L,
            ),
        )
    }

    @Test
    fun keyboardSeekAccumulatorStacksRapidStepPressesAndResetsOnTrackSwitch() {
        var nowMs = 1_000L
        val acc = DesktopKeyboardSeekAccumulator(clockMs = { nowMs }, windowMs = 600L)

        // Rapid Right presses before playback state settles accumulate +5s, +10s, +15s.
        assertEquals(15_000L, acc.nextTargetMs("track-a", currentPositionMs = 10_000L, durationMs = 180_000L, deltaMs = 5_000L))
        nowMs += 100L
        assertEquals(20_000L, acc.nextTargetMs("track-a", currentPositionMs = 10_000L, durationMs = 180_000L, deltaMs = 5_000L))
        nowMs += 100L
        assertEquals(25_000L, acc.nextTargetMs("track-a", currentPositionMs = 10_000L, durationMs = 180_000L, deltaMs = 5_000L))

        // Track switch resets anchor to new track's position.
        nowMs += 50L
        assertEquals(5_000L, acc.nextTargetMs("track-b", currentPositionMs = 0L, durationMs = 120_000L, deltaMs = 5_000L))

        // After quiet window expires, anchor resets to live position.
        nowMs += 1_000L
        assertEquals(45_000L, acc.nextTargetMs("track-b", currentPositionMs = 50_000L, durationMs = 120_000L, deltaMs = -5_000L))
    }

    @Test
    fun thinSliderPointerClickDragReleaseAndRightClickIgnore() {
        var sliderVal by mutableFloatStateOf(0.1f)
        val changes = ArrayList<Float>()
        var finishCount = 0

        val scene = ImageComposeScene(width = 400, height = 60, density = Density(1f)) {
            Box(modifier = Modifier.width(400.dp)) {
                DesktopThinSlider(
                    value = sliderVal,
                    onValueChange = { next ->
                        sliderVal = next
                        changes += next
                    },
                    onValueChangeFinished = { finishCount++ },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        try {
            scene.render(nanoTime = 0L)

            // Right-click must not change slider value or trigger seek commit.
            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = Offset(300f, 14f),
                buttons = PointerButtons(isSecondaryPressed = true),
                button = PointerButton.Secondary,
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = Offset(300f, 14f),
                buttons = PointerButtons(isSecondaryPressed = false),
                button = PointerButton.Secondary,
            )
            scene.render(nanoTime = 16_000_000L)
            assertTrue(changes.isEmpty(), "Right click must be ignored by DesktopThinSlider")
            assertEquals(0, finishCount)

            // Drag with final position moved on Release: final X must be emitted and finish called once.
            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = Offset(100f, 14f),
                buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary,
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Move,
                position = Offset(200f, 14f),
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            // Dragging past right edge twice should deduplicate clamped 1.0f updates.
            scene.sendPointerEvent(
                eventType = PointerEventType.Move,
                position = Offset(420f, 14f),
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Move,
                position = Offset(450f, 14f),
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = Offset(300f, 14f),
                buttons = PointerButtons(isPrimaryPressed = false),
                button = PointerButton.Primary,
            )
            scene.render(nanoTime = 32_000_000L)

            assertEquals(1, finishCount)
            assertEquals(0.75f, sliderVal, 0.01f)
            assertEquals(1, changes.count { it >= 0.999f }, "Clamped edge moves should deduplicate identical 1.0f emissions")
        } finally {
            scene.close()
        }
    }

    @Test
    fun seekBarDragInvokesOnSeekOnceOnReleaseAndDoesNotSnapBackOnStaleShortTick() {
        var reportedPosMs by mutableLongStateOf(10_000L)
        var buffering by mutableStateOf(false)
        val emittedSeeks = ArrayList<Long>()

        val scene = ImageComposeScene(width = 400, height = 80, density = Density(1f)) {
            Box(modifier = Modifier.width(400.dp)) {
                DesktopSeekBar(
                    trackKey = "track-1",
                    positionMs = reportedPosMs,
                    durationMs = 100_000L,
                    enabled = true,
                    isLive = false,
                    isPlaying = true,
                    isBuffering = buffering,
                    stackedTimestamps = true,
                    onSeek = { target -> emittedSeeks += target },
                )
            }
        }
        try {
            scene.render(nanoTime = 0L)

            // Drag across multiple points to a short forward target (10_000ms -> 11_000ms, i.e. 11% = 44px).
            scene.sendPointerEvent(
                eventType = PointerEventType.Press,
                position = Offset(80f, 14f),
                buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary,
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Move,
                position = Offset(60f, 14f),
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            scene.sendPointerEvent(
                eventType = PointerEventType.Move,
                position = Offset(44f, 14f),
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            scene.render(nanoTime = 16_000_000L)
            assertTrue(emittedSeeks.isEmpty(), "onSeek must not fire per-pixel while dragging")

            scene.sendPointerEvent(
                eventType = PointerEventType.Release,
                position = Offset(44f, 14f),
                buttons = PointerButtons(isPrimaryPressed = false),
                button = PointerButton.Primary,
            )
            scene.render(nanoTime = 32_000_000L)

            assertEquals(1, emittedSeeks.size, "onSeek must fire exactly once on release")
            assertTrue(abs(emittedSeeks.first() - 11_000L) <= 300L, "Unexpected seek target: ${emittedSeeks.first()}")

            // Recompose while reportedPosMs is STILL 10_000L (stale before controller updates): thumb must NOT snap back!
            buffering = true
            scene.render(nanoTime = 48_000_000L)
            val progressAfterCommit = findProgressFraction(scene)
            assertTrue(
                progressAfterCommit >= 0.107f,
                "Short seek must not snap back to 0.10f before controller confirms (got $progressAfterCommit)",
            )

            // Even a stale pre-seek tick (10_200ms) must not pull the slider back.
            reportedPosMs = 10_200L
            scene.render(nanoTime = 64_000_000L)
            val progressAfterStaleTick = findProgressFraction(scene)
            assertTrue(
                progressAfterStaleTick >= 0.107f,
                "Stale pre-seek tick must not pull slider back (got $progressAfterStaleTick)",
            )

            // Once real post-seek position lands, slider adopts it smoothly.
            buffering = false
            reportedPosMs = 11_150L
            scene.render(nanoTime = 80_000_000L)
            assertEquals(0.1115f, findProgressFraction(scene), 0.002f)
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
