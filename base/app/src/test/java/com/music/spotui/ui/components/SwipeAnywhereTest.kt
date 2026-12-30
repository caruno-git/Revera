package com.music.spotui.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.look.ThinSlider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xhdpi", application = Application::class)
class SwipeAnywhereTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var pager: PagerState
    private var swipes = 0
    private val steps = ArrayList<Int>()
    private val seeks = ArrayList<Float>()

    /** A page as the Classic player's: the covers, the seek bar, and room around them. */
    private fun player(enabled: Boolean = true, pagerShown: Boolean = true, canGo: (Int) -> Boolean = { true }) = rule.setContent {
        pager = rememberPagerState(initialPage = 1, pageCount = { 3 })
        Column(Modifier.fillMaxSize().testTag("player").swipeAnywhere(enabled, pager, pagerShown, { swipes++ }, canGo) { steps += it }) {
            if (pagerShown) HorizontalPager(pager, Modifier.fillMaxWidth().height(300.dp)) { Spacer(Modifier.fillMaxSize()) }
            ThinSlider(value = { 0.5f }, onValueChange = { seeks += it }, modifier = Modifier.testTag("seek"))
        }
    }

    /** From below the covers, by [share] of the width. */
    private fun drag(share: Float, tag: String = "player", y: Float = 0.9f) {
        rule.onNodeWithTag(tag).performTouchInput {
            down(Offset(width * if (share < 0) 0.9f else 0.1f, height * y))
            repeat(10) { moveBy(Offset(width * share / 10, 0f), delayMillis = 40) }
            // Held still before it is let go: a drag, not a flick.
            repeat(5) { moveBy(Offset.Zero, delayMillis = 40) }
            up()
        }
        rule.waitForIdle()
    }

    @Test fun aSwipeToASideWithNoSongSpringsBack() {
        player(canGo = { it > 0 })
        drag(0.6f)
        assertEquals(1, pager.settledPage)
        drag(-0.6f)
        assertEquals(2, pager.settledPage)
    }

    @Test fun aSwipeBelowTheCoverLandsOnTheNextSong() {
        player()
        drag(-0.6f)
        assertEquals(2, pager.settledPage)
        assertEquals(1, swipes)
        assertTrue("the pager changes the song itself", steps.isEmpty())
    }

    @Test fun aSwipeTheOtherWayLandsOnTheSongBefore() {
        player()
        drag(0.6f)
        assertEquals(0, pager.settledPage)
    }

    @Test fun aShortDragGoesBack() {
        player()
        drag(-0.2f)
        assertEquals(1, pager.settledPage)
        assertEquals(0f, pager.currentPageOffsetFraction, 0.01f)
    }

    @Test fun theSeekBarKeepsItsOwnDrag() {
        player()
        drag(-0.6f, tag = "seek", y = 0.5f)
        assertEquals(1, pager.settledPage)
        assertEquals(0, swipes)
        assertTrue(seeks.isNotEmpty())
    }

    @Test fun overAVideoTheSwipeChangesTheSongItself() {
        player(pagerShown = false)
        drag(-0.6f)
        drag(0.6f)
        assertEquals(listOf(1, -1), steps)
    }

    @Test fun nothingMovesWhenThereIsNothingToSwipeTo() {
        player(enabled = false)
        drag(-0.6f)
        assertEquals(1, pager.settledPage)
        assertEquals(0, swipes)
    }

    @Test fun aFlickIsEnoughButNotBackwards() {
        fun step(dragged: Float, velocity: Float) = swipeStep(dragged, velocity, threshold = 300f, flingVelocity = 900f, flingMinDrag = 36f)
        assertEquals(1, step(-60f, -1500f))
        assertEquals(-1, step(60f, 1500f))
        assertEquals(0, step(-120f, 1500f))
        assertEquals(0, step(-10f, -1500f))
    }
}
