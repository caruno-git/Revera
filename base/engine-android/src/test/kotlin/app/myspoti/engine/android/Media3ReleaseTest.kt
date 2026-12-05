/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.engine.android

import android.os.Looper
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.HttpResponse
import app.myspoti.engine.LicenceChannel
import app.myspoti.engine.PlayableMedia
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Media3ReleaseTest {
    @Test fun releaseCancelsAStuckCertificateAndFreesThePlayerOnce() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val certificate = CompletableDeferred<ByteArray>()
        val log = CopyOnWriteArrayList<String>()
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse = error("no CDN request before certificate")
        }
        val player = Media3DrmPlayer(RuntimeEnvironment.getApplication(), http, log = log::add, looper = Looper.getMainLooper())
        shadowOf(Looper.getMainLooper()).idle()
        val media = PlayableMedia(
            "spotify:track:test", "test-file", 10, "mp4a.40.2", 128_000, listOf("https://cdn.invalid/audio"),
            emptyMap(), 0L..3L, 4L, 1_000, emptyList(), null, 3_000L, null, Long.MAX_VALUE,
        )
        try {
            player.load(media, 0, true, object : LicenceChannel {
                override suspend fun serviceCertificate(): ByteArray {
                    started.countDown()
                    try { return certificate.await() } finally { cancelled.countDown() }
                }
                override suspend fun licence(challenge: ByteArray): ByteArray = error("not reached")
            })
            assertTrue("load must be waiting for its certificate", started.await(5, TimeUnit.SECONDS))
            player.release()
            player.release()
            assertTrue("release must cancel network work rather than queue behind it", cancelled.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("the decoder is released exactly once", 1, log.count { it == "player: released" })
        } finally {
            certificate.complete(ByteArray(0))
            player.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
