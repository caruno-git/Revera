package com.music.spotui.ui.immersive.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.music.spotui.di.Graph
import com.music.spotui.ui.look.LocalReduceMotion
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImmersiveSkeletonsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Graph.setAppForTest(RuntimeEnvironment.getApplication())
        resetSharedShimmerClockForTest()
    }

    @After
    fun tearDown() {
        resetSharedShimmerClockForTest()
    }

    private fun applyAndStepFrame() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    @Test
    fun rendersCleanlyWithAutoAdvanceTrue() {
        rule.mainClock.autoAdvance = true
        var visible by mutableStateOf(true)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReduceMotion provides false) {
                    if (visible) {
                        ImmersiveShimmerBox(Modifier.size(120.dp, 24.dp).testTag("shimmer"))
                    }
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("shimmer").assertIsDisplayed()
        assertEquals(1, sharedShimmerSubscriberCountForTest())
        assertFalse(sharedShimmerHasActiveDriverForTest())

        rule.runOnIdle { visible = false }
        rule.waitForIdle()
        rule.onNodeWithTag("shimmer").assertDoesNotExist()
        assertEquals(0, sharedShimmerSubscriberCountForTest())
        assertNull(sharedShimmerDriverOwnerForTest())
    }

    @Test
    fun rendersAndAdvancesThrottledProgressWithAutoAdvanceFalse() {
        rule.mainClock.autoAdvance = false
        var visible by mutableStateOf(true)
        var compositions = 0
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReduceMotion provides false) {
                    if (visible) {
                        SideEffect { compositions++ }
                        ImmersiveShimmerBox(Modifier.size(120.dp, 24.dp).testTag("shimmer"))
                    }
                }
            }
        }

        rule.onNodeWithTag("shimmer").assertIsDisplayed()
        assertEquals(1, sharedShimmerSubscriberCountForTest())
        assertTrue(sharedShimmerHasActiveDriverForTest())
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)

        // Frame 1 (16 ms): records the origin frame at progress 0.
        rule.mainClock.advanceTimeByFrame()
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)

        // Frame 2 (32 ms, +16 ms < 32 ms SHIMMER_STEP_MS): throttled without writing state.
        rule.mainClock.advanceTimeByFrame()
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)

        // Frame 3 (48 ms, +32 ms >= SHIMMER_STEP_MS): first published sweep step.
        rule.mainClock.advanceTimeByFrame()
        assertEquals(32f / 1400f, sharedShimmerProgressForTest(), 0.0005f)

        // Advance 704 ms (44 frames) -> elapsed 736 ms, exact 32 ms cadence multiple.
        rule.mainClock.advanceTimeBy(704L)
        assertEquals(736f / 1400f, sharedShimmerProgressForTest(), 0.0005f)

        // Advance another 704 ms -> elapsed 1440 ms, wrapped modulo 1400 ms to 40 ms.
        rule.mainClock.advanceTimeBy(704L)
        assertEquals(40f / 1400f, sharedShimmerProgressForTest(), 0.0005f)

        // Draw-phase reads must not force recomposition on animation ticks.
        assertEquals(1, compositions)

        rule.runOnUiThread { visible = false }
        applyAndStepFrame()
        rule.onNodeWithTag("shimmer").assertDoesNotExist()
        assertEquals(0, sharedShimmerSubscriberCountForTest())
        assertFalse(sharedShimmerHasActiveDriverForTest())
        assertNull(sharedShimmerDriverOwnerForTest())
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)
    }

    @Test
    fun reduceMotionSkipsSubscribingAndStopsActiveSubscriptionWhenToggled() {
        rule.mainClock.autoAdvance = false
        var reduceMotion by mutableStateOf(true)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
                    ImmersiveShimmerBox(Modifier.size(120.dp, 24.dp).testTag("reduced"))
                }
            }
        }

        rule.onNodeWithTag("reduced").assertIsDisplayed()
        rule.mainClock.advanceTimeBy(320L)
        assertEquals(0, sharedShimmerSubscriberCountForTest())
        assertFalse(sharedShimmerHasActiveDriverForTest())
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)

        rule.runOnUiThread { reduceMotion = false }
        applyAndStepFrame()
        assertEquals(1, sharedShimmerSubscriberCountForTest())
        assertTrue(sharedShimmerHasActiveDriverForTest())
        rule.mainClock.advanceTimeBy(320L)
        assertTrue(
            "Expected shimmer progress to advance once reduceMotion is off",
            sharedShimmerProgressForTest() > 0f,
        )

        rule.runOnUiThread { reduceMotion = true }
        applyAndStepFrame()
        assertEquals(0, sharedShimmerSubscriberCountForTest())
        assertFalse(sharedShimmerHasActiveDriverForTest())
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)
    }

    @Test
    fun multipleBoxesShareOneDriverAndHandOffWhenFirstDisposesBeforeSecond() {
        rule.mainClock.autoAdvance = false
        var showFirst by mutableStateOf(true)
        var showSecond by mutableStateOf(true)
        var showThird by mutableStateOf(true)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReduceMotion provides false) {
                    Column {
                        if (showFirst) {
                            ImmersiveShimmerBox(Modifier.size(120.dp, 20.dp).testTag("box-1"))
                        }
                        if (showSecond) {
                            ImmersiveShimmerBox(Modifier.size(120.dp, 20.dp).testTag("box-2"))
                        }
                        if (showThird) {
                            ImmersiveShimmerBox(Modifier.size(120.dp, 20.dp).testTag("box-3"))
                        }
                    }
                }
            }
        }

        assertEquals(3, sharedShimmerSubscriberCountForTest())
        assertTrue(sharedShimmerHasActiveDriverForTest())
        val firstOwner = sharedShimmerDriverOwnerForTest()
        assertNotNull(firstOwner)

        rule.mainClock.advanceTimeBy(224L)
        val progressBeforeHandoff = sharedShimmerProgressForTest()
        assertEquals(192f / 1400f, progressBeforeHandoff, 0.0005f)

        // Dispose the active driver (box-1) while box-2 and box-3 stay composed.
        rule.runOnUiThread { showFirst = false }
        applyAndStepFrame()
        rule.onNodeWithTag("box-1").assertDoesNotExist()
        rule.onNodeWithTag("box-2").assertIsDisplayed()
        rule.onNodeWithTag("box-3").assertIsDisplayed()
        assertEquals(2, sharedShimmerSubscriberCountForTest())
        assertTrue(sharedShimmerHasActiveDriverForTest())
        val secondOwner = sharedShimmerDriverOwnerForTest()
        assertNotNull(secondOwner)
        assertNotSame(firstOwner, secondOwner)

        // Phase continues smoothly from the new driver without resetting to 0.
        rule.mainClock.advanceTimeBy(224L)
        val progressAfterHandoff = sharedShimmerProgressForTest()
        assertTrue(
            "Expected continuous forward sweep after handoff: before=$progressBeforeHandoff after=$progressAfterHandoff",
            progressAfterHandoff > progressBeforeHandoff,
        )
        assertTrue(progressAfterHandoff < 0.5f)

        // Disposing a non-driver subscriber keeps the current driver intact.
        rule.runOnUiThread { showThird = false }
        applyAndStepFrame()
        assertEquals(1, sharedShimmerSubscriberCountForTest())
        assertTrue(sharedShimmerHasActiveDriverForTest())
        assertSame(secondOwner, sharedShimmerDriverOwnerForTest())

        // Disposing the last subscriber stops and resets the shared driver immediately.
        rule.runOnUiThread { showSecond = false }
        applyAndStepFrame()
        assertEquals(0, sharedShimmerSubscriberCountForTest())
        assertFalse(sharedShimmerHasActiveDriverForTest())
        assertNull(sharedShimmerDriverOwnerForTest())
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)

        rule.mainClock.advanceTimeBy(320L)
        assertEquals(0, sharedShimmerSubscriberCountForTest())
        assertFalse(sharedShimmerHasActiveDriverForTest())
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)
    }

    @Test
    fun songRowSkeletonSharesSingleDriverAndCleansUpOnDispose() {
        rule.mainClock.autoAdvance = false
        var loading by mutableStateOf(true)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReduceMotion provides false) {
                    if (loading) {
                        ImmersiveSongRowSkeleton(index = 0, modifier = Modifier.testTag("row-skeleton"))
                    }
                }
            }
        }

        rule.onNodeWithTag("row-skeleton").assertIsDisplayed()
        assertEquals(3, sharedShimmerSubscriberCountForTest())
        assertTrue(sharedShimmerHasActiveDriverForTest())

        rule.mainClock.advanceTimeBy(160L)
        assertTrue(sharedShimmerProgressForTest() > 0f)

        rule.runOnUiThread { loading = false }
        applyAndStepFrame()
        rule.onNodeWithTag("row-skeleton").assertDoesNotExist()
        assertEquals(0, sharedShimmerSubscriberCountForTest())
        assertFalse(sharedShimmerHasActiveDriverForTest())
        assertEquals(0f, sharedShimmerProgressForTest(), 0.0001f)
    }
}
