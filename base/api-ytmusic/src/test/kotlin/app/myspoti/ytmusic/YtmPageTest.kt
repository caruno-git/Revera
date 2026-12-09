package app.myspoti.ytmusic

import app.myspoti.web.PageHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [YtmPage] against a stand-in of the page and its script (what `ytm-page.js` answers). */
@OptIn(ExperimentalCoroutinesApi::class)
class YtmPageTest {
    private class FakePage(private val scope: CoroutineScope, private val now: () -> Long, var signedIn: Boolean = true, val inApp: Boolean = false) : PageHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        override val loads = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val calls = ArrayList<String>()
        var video: String? = null
        var paused = true
        var emitStateOnLoad = true
        var reloadOnResume = false
        var reloadOnAudio = false
        var announceReady = true
        var audioError: String? = null
        val audioModes = ArrayList<Boolean>()
        var resumeDelayMs = 0L
        var ignoreResumeCount = 0
        var pos = 0L
        private var gen = 0
        private val call = Regex("""MyspotiPage\.call\((\d+), "(\w+)", (\{.*?\})\)""")

        private fun post(s: String) { messages.tryEmit(s) }
        private fun state() = post("""{"type":"state","state":{"trackId":${video?.let { "\"$it\"" } ?: "null"},"paused":$paused,"buffering":false,"positionMs":$pos,"durationMs":200000,"ad":false,"at":${now()}}}""")

        override suspend fun evaluate(script: String) {
            if (script.startsWith("window.__mspPageGen = ")) {
                gen = script.removePrefix("window.__mspPageGen = ").substringBefore(';').toInt()
                if (!announceReady) return
                post("""{"type":"ready","page":$gen,"signedIn":$signedIn,"clientVersion":"1.2.3"}""")
                if (video != null && emitStateOnLoad) state()
                return
            }
            val m = call.find(script) ?: return
            val (id, method, rawArgs) = m.destructured
            val args = Json.parseToJsonElement(rawArgs).jsonObject
            calls += method + (args["ms"]?.jsonPrimitive?.longOrNull?.let { " $it" } ?: args["videoId"]?.jsonPrimitive?.content?.let { " $it" } ?: "")
            when (method) {
                "audio" -> {
                    audioModes += args["audible"]!!.jsonPrimitive.content == "true"
                    if (reloadOnAudio) {
                        reloadOnAudio = false
                        scope.launch { loads.emit(Ytm.HOME_URL) }
                        return
                    }
                    audioError?.let {
                        post("""{"type":"result","id":$id,"ok":false,"error":"$it"}""")
                        return
                    }
                }
                "state" -> {
                    post("""{"type":"result","id":$id,"ok":true,"value":{"trackId":${video?.let { "\"$it\"" } ?: "null"},"paused":$paused,"buffering":false,"positionMs":$pos,"durationMs":200000,"ad":false,"at":${now()}}}""")
                    return
                }
                "open" -> if (inApp) {
                    // The web app's own navigation: the song comes on the same page, no load.
                    scope.launch { delay(1_000); video = args["videoId"]!!.jsonPrimitive.content; paused = false; pos = 0; state() }
                    post("""{"type":"result","id":$id,"ok":true,"value":"inapp"}""")
                    return
                } else scope.launch { delay(1_000); video = args["videoId"]!!.jsonPrimitive.content; paused = false; pos = 0; loads.emit("https://music.youtube.com/watch") }
                "seek" -> { pos = args["ms"]!!.jsonPrimitive.longOrNull!!; state() }
                "resume" -> {
                    if (reloadOnResume) {
                        reloadOnResume = false
                        scope.launch { loads.emit(Ytm.HOME_URL) }
                        return
                    }
                    if (ignoreResumeCount > 0) { ignoreResumeCount--; paused = true; state() }
                    else if (resumeDelayMs > 0) scope.launch { delay(resumeDelayMs); paused = false; state() }
                    else { paused = false; state() }
                }
                "pause" -> { paused = true; state() }
            }
            post("""{"type":"result","id":$id,"ok":true,"value":true}""")
        }

        override suspend fun navigate(url: String) {
            calls += "navigate ${url.substringAfter("v=", "home")}"
            scope.launch { delay(1_000); video = url.substringAfter("v=", "").ifEmpty { null }; paused = false; pos = 0; loads.emit(url) }
        }
    }

    @Test fun `a song opened inside the web app is waited for on the same page`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime }, inApp = true)
        val bridge = app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope)
        val page = YtmPage(host, bridge, backgroundScope, wallClock = { testScheduler.currentTime })
        runCurrent()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        val gen = bridge.generation
        val played = async { page.play("vidAAAAAAA1") { 42_000 } }
        runCurrent(); advanceTimeBy(1_500); runCurrent()
        played.await()
        assertEquals(listOf("state", "open vidAAAAAAA1", "seek 42000", "resume"), host.calls)
        assertEquals(gen, bridge.generation, "no page load")
        assertEquals("vidAAAAAAA1", page.state.value?.trackId)
    }

    @Test fun `a song is played by loading its watch page, then sought to the local place`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime })
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope, wallClock = { testScheduler.currentTime })
        runCurrent()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        assertTrue(page.ready.value)
        assertEquals("1.2.3", page.pageInfo("clientVersion"))
        val played = async { page.play("vidAAAAAAA1") { 42_000 } }
        runCurrent(); advanceTimeBy(1_500); runCurrent()
        played.await()
        assertEquals(listOf("state", "open vidAAAAAAA1", "seek 42000", "resume"), host.calls)
        assertEquals("vidAAAAAAA1", page.state.value?.trackId)
        // The same song again: no load, only kept in step.
        host.calls.clear()
        page.play("vidAAAAAAA1") { 42_500 }
        assertEquals(listOf("want vidAAAAAAA1", "resume"), host.calls)
        page.release()
        assertEquals("pause", host.calls.last())
    }

    @Test fun `a page without its script yet is loaded plainly, and signed out it takes no commands`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime }, signedIn = false)
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope, wallClock = { testScheduler.currentTime })
        runCurrent()
        val played = async { page.play("vidAAAAAAA2") { 0 } }
        runCurrent(); advanceTimeBy(1_500); runCurrent()
        played.await()
        assertEquals(listOf("navigate vidAAAAAAA2", "want vidAAAAAAA2", "resume"), host.calls)
        assertFalse(page.ready.value, "signed out: not ready for the sync")
        assertEquals(false, page.signedIn)
    }

    @Test fun `the script's state message`() {
        val s = YtmPage.parseState(Json.parseToJsonElement("""{"trackId":"vidAAAAAAA1","paused":false,"buffering":true,"positionMs":1200,"durationMs":5000,"ad":true,"at":10}"""))!!
        assertEquals("vidAAAAAAA1", s.trackId); assertTrue(s.buffering); assertTrue(s.ad); assertEquals(1200, s.positionAt(99_999))
    }
    @Test fun `audible ownership is restored after reload and disabled before mirror reuse`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime })
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope)
        runCurrent()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        assertTrue(host.calls.none { it == "audio" }, "mirroring stays silent by default")
        page.setAudible(true)
        host.calls.clear()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        assertTrue(host.calls.any { it == "audio" }, "audible mode is restored on the new document")
        page.setAudible(false)
        host.calls.clear()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        assertTrue(host.calls.none { it == "audio" }, "mirror reuse must not restore audible mode")
    }
    @Test fun `reannounced page reads its current song instead of navigating again`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime }, inApp = true)
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope, wallClock = { testScheduler.currentTime })
        runCurrent()
        host.video = "vidAAAAAAA1"
        host.pos = 42_000
        host.emitStateOnLoad = false
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        page.play("vidAAAAAAA1") { 42_000 }
        assertEquals(listOf("state", "want vidAAAAAAA1", "resume"), host.calls)
        assertEquals("vidAAAAAAA1", page.state.value?.trackId)
    }
    @Test fun `audio ownership survives navigation before and after a queue track starts`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime }, inApp = true)
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope,
            wallClock = { testScheduler.currentTime })
        runCurrent()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        val played = async {
            host.reloadOnAudio = true
            page.setAudible(true)
            page.play("vidAAAAAAA1") { 0 }
            host.reloadOnAudio = true
            page.setAudible(true)
        }
        runCurrent(); advanceTimeBy(2_000); runCurrent()
        played.await()
        assertEquals("vidAAAAAAA1", page.state.value?.trackId)
        assertFalse(page.state.value!!.paused)
        assertEquals(1, host.calls.count { it.startsWith("open") }, "no duplicate queue transition")
        assertTrue(host.calls.count { it == "audio" } >= 4)
    }

    @Test fun `audio ownership recovery is bounded when the page never returns`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime })
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope)
        runCurrent()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        host.announceReady = false
        host.reloadOnAudio = true
        val result = async { runCatching { page.setAudible(true) }.exceptionOrNull() }
        runCurrent(); advanceTimeBy(30_001); runCurrent()
        assertTrue(result.await() is app.myspoti.web.PageException)
        assertEquals("audio: page did not recover in 30 s", result.await()?.message)
    }

    @Test fun `audio errors on a current document are reported without retry`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime })
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope)
        runCurrent()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        host.audioError = "audio rejected"
        val failure = runCatching { page.setAudible(true) }.exceptionOrNull()
        assertEquals("audio rejected", failure?.message)
        assertEquals(listOf("audio"), host.calls)
    }

    @Test fun `a handoff during audio recovery does not restore stale audible ownership`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime })
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope)
        runCurrent()
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        host.announceReady = false
        host.reloadOnAudio = true
        val result = async { page.setAudible(true) }
        runCurrent()
        assertFalse(result.isCompleted)
        page.setAudible(false)
        host.announceReady = true
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        advanceTimeBy(101); runCurrent()
        result.await()
        assertEquals(listOf(true, false), host.audioModes)
    }
    @Test fun `a resume superseded by navigation retries on the ready document`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime }, inApp = true)
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope, wallClock = { testScheduler.currentTime })
        runCurrent()
        host.video = "vidAAAAAAA1"
        host.reloadOnResume = true
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        val played = async { page.play("vidAAAAAAA1") { 0 } }
        runCurrent(); advanceTimeBy(500); runCurrent()
        played.await()
        assertFalse(page.state.value!!.paused)
        assertTrue(host.calls.count { it == "resume" } >= 2)
        assertTrue(host.calls.none { it.startsWith("open") || it.startsWith("navigate") })
    }
    @Test fun `play waits for media to start rather than the resume command acknowledgement`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime }, inApp = true)
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope,
            wallClock = { testScheduler.currentTime })
        runCurrent()
        host.video = "vidAAAAAAA1"
        host.resumeDelayMs = 700
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        val played = async { page.play("vidAAAAAAA1") { 0 } }
        runCurrent()
        assertFalse(played.isCompleted, "a paused state is not a successful start")
        advanceTimeBy(699); runCurrent()
        assertFalse(played.isCompleted)
        advanceTimeBy(1); runCurrent()
        played.await()
        assertFalse(page.state.value!!.paused)
    }

    @Test fun `a resume ignored during cueing is retried until playback actually starts`() = runTest {
        val host = FakePage(backgroundScope, { testScheduler.currentTime }, inApp = true)
        val page = YtmPage(host, app.myspoti.web.PageBridge(host, YtmPage.SCRIPT, backgroundScope), backgroundScope,
            wallClock = { testScheduler.currentTime })
        runCurrent()
        host.video = "vidAAAAAAA1"
        host.ignoreResumeCount = 1
        host.loads.emit(Ytm.HOME_URL); runCurrent()
        val played = async { page.play("vidAAAAAAA1") { 0 } }
        runCurrent(); advanceTimeBy(1_501); runCurrent()
        played.await()
        assertFalse(page.state.value!!.paused)
        assertEquals(2, host.calls.count { it == "resume" })
    }

}
