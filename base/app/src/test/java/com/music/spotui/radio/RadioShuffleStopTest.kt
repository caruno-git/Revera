package com.music.spotui.radio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RadioShuffleStopTest {
    @Test fun stoppingRadioDiscardsThePendingShuffleResult() = runTest {
        com.music.spotui.di.Graph.setAppForTest(org.robolectric.RuntimeEnvironment.getApplication())
        val entered = CompletableDeferred<Unit>()
        val result = CompletableDeferred<RadioStation>()
        val started = mutableListOf<RadioStation>()
        val shuffle = async {
            RadioPlayer.shuffle(
                find = { entered.complete(Unit); result.await() },
                start = { started.add(it) },
            )
        }
        entered.await()
        RadioPlayer.stop()
        result.complete(RadioStation("test", "Test", "https://example.org/radio", "", "", emptyList(), "", "", "", "MP3", 128, 0, 0, true))
        assertEquals(RadioPlayer.Shuffled.SUPERSEDED, shuffle.await())
        assertEquals(emptyList<RadioStation>(), started)
        assertFalse(RadioPlayer.shuffling.value)
    }
}
