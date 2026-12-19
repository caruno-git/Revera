package app.myspoti.spotify

import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import app.myspoti.spotify.bridge.PageDevice
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Exercise the real watch coroutine, bridge serialization, callbacks and state publication.
 * Only the remote browser is simulated. No Spotify account or Android runtime is needed.
 */
class TransitionIntegrationTest {
    private class Host : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        var now = 100_000L
        var probes = 0
        var sends = 0
        var reads = 0
        var state = "null"
        var fail = false
        var onProbe: () -> Unit = {}
        val methods = mutableListOf<String>()
        val a = """{"uri":"spotify:track:A","uid":"one","durationMs":180000}"""
        val b = """{"uri":"spotify:track:B","uid":"two","durationMs":180000}"""
        val ad = """{"uri":"spotify:ad:break","uid":"ad","kind":"ad"}"""
        fun row(item: String) = """{"track":$item,"contextUri":"spotify:playlist:p","playbackId":"id","next":$b,"isPaused":false,"isBuffering":false,"timestamp":$now,"restrictions":{}}"""
        suspend fun push(item: String) = messages.emit("""{"type":"state","state":${row(item)}}""")
        override suspend fun evaluate(script: String) {
            val parts = Regex("""Myspoti\.call\((\d+),\s*"([^"]+)""").find(script)?.groupValues ?: return
            val method = parts[2]
            methods.add(method)
            val value = when (method) {
                "media.state" -> {
                    now += 5000L
                    """{"paused":true,"active":true,"remote":false,"time":0,"readyState":0}"""
                }
                "player.state" -> { reads++; state }
                "player.localEpoch" -> { probes++; onProbe(); if (probes == 1) "null" else "12" }
                "player.continueSession" -> { sends++; state = row(b); "\"sent\"" }
                else -> "null"
            }
            val ok = !fail || method != "player.state"
            messages.emit("""{"type":"result","id":${parts[1]},"ok":$ok,"value":$value,"error":"not ready"}""")
        }
    }

    private fun scenario(test: suspend (Host, Bridge, SpotifyPlayer) -> Unit) = runBlocking {
        val host = Host()
        val child = CoroutineScope(coroutineContext + SupervisorJob())
        val reported = PageDevice.reported
        val joined = PageDevice.joined.value
        val rejected = PageDevice.registrationRejected.value
        try {
            PageDevice.joined()
            val bridge = Bridge(host, child) { host.now }
            val player = SpotifyPlayer(bridge, child)
            yield()
            withTimeout(25_000L) {
                host.messages.emit("""{"type":"ready","version":1}""")
                bridge.ready.first { it }
                host.push(host.a)
                player.pageState.first { it?.item?.uid == "one" }
                host.push(host.ad)
                player.adPlaying.first { it }
                host.now += 5000L
                test(host, bridge, player)
                assertFalse(host.methods.any { it == "player.play" || it == "player.next" })
            }
            Unit
        } finally {
            child.coroutineContext[Job]?.cancelAndJoin()
            PageDevice.joined()
            if (rejected) PageDevice.registrationUnauthorized() else if (!joined) PageDevice.pageGone()
            PageDevice.reported = reported
        }
    }

    @Test fun unavailableDeviceThenOneDispatchAndConfirmedSuccessor() = scenario { host, _, player ->
        player.pageState.first { it?.item?.uid == "two" }
        assertEquals(2, host.probes)
        assertEquals(1, host.sends)
        assertFalse(player.adPlaying.value)
    }

    @Test fun userActionDuringDeviceReadCancelsDispatch() = scenario { host, _, player ->
        host.onProbe = { player.noteUserAction() }
        player.adPlaying.first { !it }
        assertEquals(1, host.probes)
        assertEquals(0, host.sends)
        assertNull(player.pageState.value)
    }

    @Test fun failingStateReadsReleaseSpinnerAndAcceptLatePlayback() = scenario { host, _, player ->
        host.fail = true
        player.transitionNeedsSelection.first { it }
        assertTrue(host.reads >= 3)
        assertNull(player.pageState.value)
        assertEquals(0, host.sends)
        host.push(host.b)
        player.pageState.first { it?.item?.uid == "two" }
        assertFalse(player.transitionNeedsSelection.value)
    }

    @Test fun retiredPageDoesNotDispatch() = scenario { host, bridge, player ->
        host.onProbe = { bridge.pageGone() }
        player.adPlaying.first { !it }
        assertEquals(1, host.probes)
        assertEquals(0, host.sends)
    }
}
