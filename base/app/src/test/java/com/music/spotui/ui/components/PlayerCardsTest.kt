package com.music.spotui.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xhdpi", application = Application::class)
class PlayerCardsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var song by mutableIntStateOf(5)
    private var last by mutableIntStateOf(9)
    private var skipWorks = true
    private lateinit var cards: PlayerCards

    /** The song in the middle of the screen, as last composed. */
    private var inTheMiddle: () -> Int = { 0 }

    private fun songOf(id: Int) = SongsModel(id, "Song $id", "", "", "", "").takeIf { id in 1..last }

    /** A queue of songs 1 to [last], swiped as in the Classic player. */
    private fun player() = rule.setContent {
        cards = rememberPlayerCards(song, songOf(song - 1), songOf(song + 1))
        val arrived = cards.arrived(song)
        val shift: () -> Float = remember(arrived) { { if (arrived) 0f else cards.position() } }
        val now by rememberUpdatedState(song)
        val shown = song
        LaunchedEffect(cards) {
            snapshotFlow { cards.pager.settledPage }.collect { page ->
                if (page == 1) return@collect
                cards.landed(now)
                if (skipWorks) songOf(now + page - 1)?.let { song = it.id }
            }
        }
        SideEffect { inTheMiddle = { shift().roundToInt().let { if (it == 0) shown else cards.neighbour(it)?.id ?: 0 } } }
        Column(Modifier.fillMaxSize().testTag("player").swipeAnywhere(true, cards.pager, true, {}) {}) {
            HorizontalPager(cards.pager, Modifier.fillMaxWidth().height(300.dp)) { Spacer(Modifier.fillMaxSize()) }
            OnPlayerCards(cards, shift, 720f, neighbour = { Text(it?.title.orEmpty(), Modifier.testTag("neighbour")) }) {
                Text("Song $shown", Modifier.testTag("current"))
            }
        }
    }

    private fun drag(share: Float, release: Boolean = true) = rule.onNodeWithTag("player").performTouchInput {
        down(Offset(width * if (share < 0) 0.9f else 0.1f, height * 0.9f))
        repeat(10) { moveBy(Offset(width * share / 10, 0f), delayMillis = 40) }
        repeat(5) { moveBy(Offset.Zero, delayMillis = 40) }
        if (release) up()
    }

    private fun left(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x

    @Test fun theNextSongComesInBesideTheCurrentOneUnderTheFinger() {
        player()
        val rest = left("current")
        drag(-0.4f, release = false)
        rule.waitForIdle()
        // The finger's way less the touch slop, and the next card one width further.
        val moved = left("current") - rest
        assertTrue("moved $moved", moved in -0.4f * 720f..-0.3f * 720f)
        assertEquals(720f + moved, left("neighbour"), 2f)
        assertEquals("Song 6", cards.neighbour(1)?.title)
    }

    @Test fun aLandedSwipeNeverShowsAnotherSongThanTheOneSwipedTo() {
        player()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        drag(-0.6f)
        val seen = ArrayList<Int>()
        repeat(120) { rule.mainClock.advanceTimeByFrame(); seen += inTheMiddle() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(6, song)
        // From past the middle on, frame by frame: never the song before again, nor the one after.
        assertEquals(listOf(6), seen.dropWhile { it == 5 }.distinct())
        assertEquals(1, cards.pager.currentPage)
        assertEquals(0f, cards.position())
        assertEquals(1, cards.arrivals)
        assertEquals(listOf("Song 5", "Song 7"), listOf(cards.previous?.title, cards.next?.title))
    }

    @Test fun swipesGoOnFromTheSongTheyLandedOn() {
        player()
        repeat(3) { drag(-0.6f); rule.waitForIdle() }
        assertEquals(8, song)
        repeat(2) { drag(0.6f); rule.waitForIdle() }
        assertEquals(6, song)
    }

    @Test fun aQueueThatChangesUnderTheFingerKeepsTheCardAndTheSwipe() {
        player()
        drag(-0.6f, release = false)
        rule.runOnIdle { last = 6 }
        rule.waitForIdle()
        assertEquals("Song 6", cards.next?.title)
        rule.onNodeWithTag("player").performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(6, song)
        assertEquals(null, cards.next)
    }

    @Test fun aSkipThatNeverComesGivesThePlaceBack() {
        skipWorks = false
        player()
        drag(-0.6f)
        rule.mainClock.advanceTimeBy(4_000L)
        rule.waitForIdle()
        assertEquals(5, song)
        assertEquals(1, cards.pager.currentPage)
        skipWorks = true
        drag(-0.6f)
        rule.waitForIdle()
        assertEquals(6, song)
    }

    @Test fun aSongThatEndsByItselfIsNoArrival() {
        player()
        rule.runOnIdle { song = 6 }
        rule.waitForIdle()
        assertEquals(0, cards.arrivals)
        assertEquals("Song 7", cards.next?.title)
    }
}
