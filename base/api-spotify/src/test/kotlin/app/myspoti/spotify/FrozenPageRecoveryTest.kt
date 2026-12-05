/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.spotify

import app.myspoti.spotify.bridge.AdSchedule
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FrozenPageRecoveryTest {
    private val time = VirtualTime()
    private class Host : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        var silent = false
        var mediaMisses = 0
        val calls = mutableListOf<Pair<String, String>>()
        override suspend fun evaluate(script: String) {
            val m = Regex("""Myspoti\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
            val method = m.groupValues[2]
            calls += method to m.groupValues[3]
            if (silent && (method == "media.state" || method == "bridge.version")) {
                if (method == "media.state") mediaMisses++
                return
            }
            val value = if (method == "media.state")
                """{"paused":false,"muted":false,"level":1,"own":1,"time":10,"active":true}""" else "null"
            messages.emit("""{"type":"result","id":${m.groupValues[1]},"ok":true,"value":$value}""")
        }
    }
    private val host = Host()
    private val bridge = Bridge(host, time.scope, time::now)
    private val player = SpotifyPlayer(bridge, time.scope)
    private var ordinaryReloads = 0
    private var replacements = 0

    @AfterEach fun clearAds() { AdSchedule.clear() }

    private suspend fun start(paused: Boolean = false) {
        AdSchedule.clear()
        host.messages.emit("""{"type":"ready"}""")
        time.waitFor("ready", 1_000) { bridge.ready.value }
        host.messages.emit("""{"type":"state","state":{"track":{"kind":"track","uri":"spotify:track:A","name":"A","durationMs":200000},"contextUri":"spotify:playlist:C","isPaused":$paused,"isBuffering":false,"positionMs":42000,"timestamp":${time.now()},"restrictions":{}}}""")
        time.waitFor("state", 1_000) { player.state.value?.item != null }
        player.reloadHost = { ordinaryReloads++; newPage() }
        player.recoverFrozenHost = { replacements++; newPage() }
        host.silent = true
    }

    private fun newPage() {
        bridge.pageGone()
        time.scope.launch {
            delay(300)
            host.silent = false
            host.messages.emit("""{"type":"ready"}""")
            host.messages.emit("""{"type":"state","state":null}""")
        }
    }

    @Test fun `repeated failed media reads and pings replace the view and restore the track`() = time.test {
        start()
        time.waitFor("replacement", 60_000) { replacements == 1 }
        assertTrue(host.mediaMisses >= 2)
        time.waitFor("track restored", 20_000) { host.calls.any { it.first == "player.play" } }
        val play = host.calls.first { it.first == "player.play" }.second
        assertTrue("spotify:track:A" in play && "spotify:playlist:C" in play, play)
        assertEquals(0, ordinaryReloads)
    }

    @Test fun `one missed read and ping do not replace a temporarily busy page`() = time.test {
        start()
        time.waitFor("first ping", 30_000) { host.calls.any { it.first == "bridge.version" } }
        delay(3_100)
        host.silent = false
        delay(8_000)
        assertEquals(0, replacements)
        assertEquals(0, ordinaryReloads)
    }

    @Test fun `a paused frozen page waits until resume before replacing the view`() = time.test {
        start(paused = true)
        delay(130_000)
        assertEquals(0, replacements)
        player.resume()
        assertEquals(1, replacements)
        assertEquals(0, ordinaryReloads)
    }

    @Test fun `a user pause during replacement prevents restoring playback`() = time.test {
        start()
        time.waitFor("replacement", 60_000) { replacements == 1 }
        time.scope.launch { runCatching { player.pause() } }
        delay(12_000)
        assertFalse(host.calls.any { it.first == "player.play" || it.first == "player.resume" }, host.calls.toString())
    }

    @Test fun `an ordinary reload uses the ordinary host callback`() = time.test {
        start(paused = true)
        assertTrue(player.reloadPage())
        assertEquals(1, ordinaryReloads)
        assertEquals(0, replacements)
    }
}
