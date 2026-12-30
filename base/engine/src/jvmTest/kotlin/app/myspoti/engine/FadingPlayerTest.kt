package app.myspoti.engine

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FadingPlayerTest {
    private object NoLicence : LicenceChannel {
        override suspend fun serviceCertificate() = ByteArray(0)
        override suspend fun licence(challenge: ByteArray) = ByteArray(0)
    }

    private fun media(name: String) = PlayableMedia("spotify:track:$name", name, 10, "mp4a.40.2", 128_000, emptyList(), emptyMap(), 0L..1L, 2L, 1_000, emptyList(), null, LENGTH, null, 0L)

    private class Rig(val test: TestScope, crossfade: Long) {
        val player = FakePlayer()
        val fader = FadingPlayer(player, test.backgroundScope, { test.currentTime }, { crossfade })
        val events = ArrayList<PlayerEvent>()
        init { fader.setListener { events += it } }
        val volume get() = player.calls.lastOrNull { it.startsWith("volume") }?.substringAfter(' ')?.toInt() ?: 65535
        val lowest get() = player.calls.filter { it.startsWith("volume") }.minOfOrNull { it.substringAfter(' ').toInt() } ?: 65535
        fun tell(e: PlayerEvent) { player.onEvent!!(e); test.runCurrent() }
        fun pass(ms: Long) { test.advanceTimeBy(ms); test.runCurrent() }
        /** The song from [from] to [to], its place told as the player does. */
        fun play(from: Long, to: Long) { for (at in from until to step 250) { tell(PlayerEvent.Position(at)); pass(250) } }
        fun load(m: PlayableMedia) { fader.load(m, 0, true, NoLicence); test.runCurrent() }
        fun calls() = player.calls.filterNot { it.startsWith("volume") }.also { test.runCurrent() }
    }

    private fun rig(crossfade: Long = 0L, body: suspend TestScope.(Rig) -> Unit) = runTest {
        val r = Rig(this, crossfade)
        r.load(media("a"))
        r.tell(PlayerEvent.Playing(0))
        body(r)
    }

    @Test fun `a song that plays is left alone`() = rig { r ->
        r.pass(60_000)
        assertEquals(65535, r.volume)
        assertEquals(listOf("load spotify:track:a @0 play=true"), r.calls())
    }

    @Test fun `a pause goes down first, and the resume comes up`() = rig { r ->
        r.fader.pause()
        r.pass(80)
        assertTrue(r.volume in 1..30_000, "half way down: ${r.volume}")
        assertFalse("pause" in r.calls())
        r.pass(100)
        assertEquals("pause", r.calls().last())
        assertEquals(0, r.volume)
        r.tell(PlayerEvent.Position(200)) // was still on its way
        r.pass(1_000)
        assertEquals(0, r.volume)
        r.tell(PlayerEvent.Paused(160))
        r.fader.resume()
        r.tell(PlayerEvent.Playing(160))
        r.pass(250)
        assertTrue(r.volume in 1..30_000, "half way up: ${r.volume}")
        r.pass(300)
        assertEquals(65535, r.volume)
    }

    @Test fun `a resume during the pause's fade keeps the song playing`() = rig { r ->
        r.fader.pause()
        r.pass(80)
        r.fader.resume()
        r.tell(PlayerEvent.Playing(80))
        r.pass(600)
        assertEquals(65535, r.volume)
        assertFalse("pause" in r.calls())
    }

    @Test fun `a second pause does not wait again, and one with nothing playing goes at once`() = rig { r ->
        r.fader.pause()
        r.pass(100)
        r.fader.pause()
        r.pass(80)
        assertEquals(1, r.calls().count { it == "pause" })
        r.tell(PlayerEvent.Paused(160))
        r.fader.pause()
        test(r) { assertEquals(2, r.calls().count { it == "pause" }) }
    }

    @Test fun `another song is loaded once this one went down, and none of its places are told as the new one's`() = rig { r ->
        r.events.clear()
        r.load(media("b"))
        r.pass(40)
        r.tell(PlayerEvent.Position(90_000))
        assertTrue(r.volume in 1..30_000, "going down: ${r.volume}")
        assertFalse(r.calls().last().startsWith("load spotify:track:b"))
        assertEquals(emptyList<PlayerEvent>(), r.events)
        r.pass(40)
        assertEquals("load spotify:track:b @0 play=true", r.calls().last())
        assertEquals(65535, r.volume)
        r.tell(PlayerEvent.Playing(0))
        assertEquals(listOf<PlayerEvent>(PlayerEvent.Playing(0)), r.events)
        r.pass(100)
        assertEquals(65535, r.volume)
    }

    @Test fun `what is asked during the fade to another song goes to that song`() = rig { r ->
        r.load(media("b"))
        r.pass(20)
        r.fader.pause()
        r.pass(1)
        assertEquals(listOf("load spotify:track:b @0 play=true", "pause"), r.calls().takeLast(2))
        r.fader.resume()
        r.tell(PlayerEvent.Playing(0))
        r.pass(600)
        assertEquals(65535, r.volume)
    }

    @Test fun `a song picked while paused starts on its level`() = rig { r ->
        r.fader.pause()
        r.pass(200)
        r.tell(PlayerEvent.Paused(160))
        r.load(media("b"))
        r.pass(1)
        assertEquals(65535, r.volume)
        val calls = r.player.calls
        assertTrue(calls.indexOf("load spotify:track:b @0 play=true") < calls.lastIndexOf("volume 65535"), calls.toString())
    }

    @Test fun `the end of a song fades out and the next one comes up`() = rig(crossfade = 6_000) { r ->
        r.fader.preload(media("b"), NoLicence)
        r.play(LENGTH - 7_000, LENGTH - 6_000)
        assertEquals(65535, r.volume)
        r.play(LENGTH - 6_000, LENGTH - 3_000)
        assertTrue(r.volume in 5_000..30_000, "half way: ${r.volume}")
        r.play(LENGTH - 3_000, LENGTH)
        assertTrue(r.volume in 1..2_000, "at the end: ${r.volume}")
        r.tell(PlayerEvent.Ended(LENGTH))
        r.load(media("b"))
        r.tell(PlayerEvent.Playing(0))
        assertTrue(r.volume < 2_000)
        r.pass(700)
        assertEquals(65535, r.volume)
    }

    @Test fun `a seek back out of the fade brings the level back`() = rig(crossfade = 6_000) { r ->
        r.fader.preload(media("b"), NoLicence)
        r.tell(PlayerEvent.Position(LENGTH - 1_000))
        r.pass(100)
        assertTrue(r.volume < 5_000)
        r.tell(PlayerEvent.Seeked(10_000))
        r.pass(700)
        assertEquals(65535, r.volume)
    }

    @Test fun `the last song and a song with the crossfade off end on their level`() {
        rig(crossfade = 6_000) { r -> r.tell(PlayerEvent.Position(LENGTH - 1_000)); r.pass(900); assertEquals(65535, r.lowest) }
        rig(crossfade = 0) { r ->
            r.fader.preload(media("b"), NoLicence)
            r.tell(PlayerEvent.Position(LENGTH - 1_000)); r.pass(900); assertEquals(65535, r.lowest)
        }
    }

    @Test fun `the sleep timer's end goes down slowly, also over a change of song`() = rig { r ->
        val timer = launch { r.fader.fadeOut(20_000); r.fader.pause() }
        r.pass(10_000)
        assertTrue(r.volume in 5_000..12_000, "half way: ${r.volume}")
        r.load(media("b"))
        r.pass(100)
        r.tell(PlayerEvent.Playing(0))
        r.pass(4_900)
        assertTrue(r.volume in 500..2_000, "three quarters: ${r.volume}")
        r.pass(5_100)
        assertTrue(timer.isCompleted)
        assertEquals("pause", r.calls().last())
        assertEquals(0, r.volume)
        r.tell(PlayerEvent.Paused(10_000))
        r.fader.resume()
        r.tell(PlayerEvent.Playing(10_000))
        r.pass(600)
        assertEquals(65535, r.volume)
    }

    @Test fun `a sleep timer turned off during its fade brings the level back`() = rig { r ->
        val timer = launch { r.fader.fadeOut(20_000); r.fader.pause() }
        r.pass(15_000)
        timer.cancel()
        r.pass(600)
        assertEquals(65535, r.volume)
        assertFalse("pause" in r.calls())
    }

    @Test fun `the user's volume holds through a fade`() = rig { r ->
        r.fader.setVolume(30_000)
        r.fader.pause()
        r.pass(200)
        r.tell(PlayerEvent.Paused(160))
        r.fader.resume()
        r.tell(PlayerEvent.Playing(160))
        r.pass(600)
        assertEquals(30_000, r.volume)
    }

    private fun test(r: Rig, check: () -> Unit) { r.test.runCurrent(); check() }

    private companion object { const val LENGTH = 200_000L }
}
