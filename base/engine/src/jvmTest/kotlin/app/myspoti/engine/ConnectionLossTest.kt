package app.myspoti.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A moment without signal: the music goes on, or the caller is told that it cannot. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionLossTest {
    private suspend fun TestScope.playing(): Rig {
        val rig = Rig(backgroundScope)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { rig.engine.events.collect { rig.events += it } }
        rig.start()
        rig.engine.handleDealerFrame(rig.replaceState(2, paused = false, seekTo = 0))
        rig.engine.handlePlayerEvent(PlayerEvent.Playing(0))
        rig.playFor(0, 10_000)
        runCurrent()
        return rig
    }
    private fun Rig.nextLoads() = player.calls.count { it.startsWith("load ${trackUriOf(advanceOf(2))} ") }

    @Test
    fun the_next_song_plays_when_the_report_of_the_ended_one_fails() = runTest {
        val rig = playing()
        rig.http.failNext("/melody/v1/msg/batch", 503)
        rig.engine.handlePlayerEvent(PlayerEvent.Ended(150_227))
        assertEquals(1, rig.nextLoads())
        assertEquals("before_track_load", rig.http.debugSources().last())
    }

    @Test
    fun the_next_song_does_not_wait_for_the_report_of_the_ended_one() = runTest {
        val rig = playing()
        rig.http.requestGates["/melody/v1/msg/batch"] = CompletableDeferred()
        val ending = launch { rig.engine.handlePlayerEvent(PlayerEvent.Ended(150_227)) }
        runCurrent()
        assertFalse(ending.isCompleted, "the report still waits for the network")
        assertEquals(1, rig.nextLoads())
        ending.cancel()
    }

    @Test
    fun a_song_that_cannot_be_resolved_is_tried_again() = runTest {
        val rig = Rig(backgroundScope)
        rig.start()
        rig.http.failNext("/storage-resolve/", 503, times = 2)
        rig.engine.handleDealerFrame(rig.replaceState(2, paused = false, seekTo = 0))
        assertEquals(3, rig.http.count("/storage-resolve/"))
        assertTrue(rig.player.calls.any { it.startsWith("load ") })
    }

    @Test
    fun a_song_that_stays_unreadable_is_told_and_a_refused_one_is_not_asked_again() = runTest {
        val rig = Rig(backgroundScope)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { rig.engine.events.collect { rig.events += it } }
        rig.start()
        rig.http.failNext("/storage-resolve/", 503, times = 3)
        runCatching { rig.engine.handleDealerFrame(rig.replaceState(2, paused = false, seekTo = 0)) }
        assertEquals(listOf(rig.trackUriOf(2)), rig.events.filterIsInstance<EngineEvent.LoadFailed>().map { it.uri })

        val refused = Rig(backgroundScope)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { refused.engine.events.collect { refused.events += it } }
        refused.start()
        refused.http.failNext("/storage-resolve/", 403)
        runCatching { refused.engine.handleDealerFrame(refused.replaceState(2, paused = false, seekTo = 0)) }
        assertEquals(1, refused.http.count("/storage-resolve/"))
        assertTrue(refused.events.none { it is EngineEvent.LoadFailed })
    }

    @Test
    fun a_request_that_times_out_does_not_end_the_handling_of_commands() = runTest {
        // What a timeout inside a request looks like to its caller: a CancellationException.
        val rig = Rig(backgroundScope)
        var hang = false
        val slow = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                if (hang && "/state" in request.url) { hang = false; withTimeout(30_000) { delay(60_000) } }
                return rig.http.request(request)
            }
        }
        NativeEngine(slow, rig.tokens, rig.sockets, rig.player, rig.env, EngineConfig(), backgroundScope).start()
        hang = true
        rig.sockets.socket.incoming.send(rig.replaceState(2, paused = false, seekTo = 0))
        runCurrent(); advanceTimeBy(30_001); runCurrent()
        rig.sockets.socket.incoming.send(rig.replaceState(3, paused = false, seekTo = 0))
        runCurrent()
        assertTrue(rig.player.calls.any { it.startsWith("load ${rig.trackUriOf(3)} ") }, "${rig.player.calls}")
    }
}
