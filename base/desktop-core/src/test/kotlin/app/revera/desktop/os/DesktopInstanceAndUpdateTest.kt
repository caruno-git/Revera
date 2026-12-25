/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DesktopInstanceAndUpdateTest {

    @Test
    fun singleInstanceLockBlocksSecondAcquireAndRaisesPrimaryWindow(@TempDir tempDir: File) {
        val primary = DesktopSingleInstanceLock.acquireOrNotifyExisting(tempDir)
        assertNotNull(primary, "First launch must acquire the instance lock")
        val raised = CountDownLatch(1)
        primary?.setOnRaise { raised.countDown() }

        try {
            val secondary = DesktopSingleInstanceLock.acquireOrNotifyExisting(tempDir)
            assertNull(secondary, "Second launch in same JVM/dataDir must return null")
            assertTrue(raised.await(3, TimeUnit.SECONDS), "Second launch must raise the primary instance")
        } finally {
            primary?.close()
        }

        val reacquired = DesktopSingleInstanceLock.acquireOrNotifyExisting(tempDir)
        assertNotNull(reacquired, "Lock must be cleanly re-acquirable after primary closes")
        reacquired?.close()
    }

    @Test
    fun semVerOrderingAndReleaseCheckerHandleUpdateUpToDateAndOffline() {
        val beta = requireNotNull(DesktopSemVer.parse("v1.1.0-beta.3"))
        val stable = requireNotNull(DesktopSemVer.parse("1.1.0"))
        val patch = requireNotNull(DesktopSemVer.parse("1.1.1"))
        val minor = requireNotNull(DesktopSemVer.parse("v1.2.0"))
        assertTrue(beta < stable)
        assertTrue(stable < patch)
        assertTrue(patch < minor)
        assertNull(DesktopSemVer.parse("not-a-version"))

        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 4, loopback).use { server ->
            val thread = Thread {
                repeat(2) {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        val body = """{"tag_name":"v1.2.0","html_url":"https://github.com/caruno-git/Revera/releases/tag/v1.2.0","body":"New glass UI"}"""
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Content-Length: ${bytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.UTF_8),
                        )
                        socket.getOutputStream().write(bytes)
                        socket.getOutputStream().flush()
                    }
                }
            }.apply { isDaemon = true; start() }

            val endpoint = URI("http", null, loopback.hostAddress, server.localPort, "/latest", null, null).toString()

            val available = DesktopUpdateChecker.checkForUpdates(currentVersion = "1.1.0", endpointUrl = endpoint)
            assertTrue(available is DesktopUpdateCheckResult.UpdateAvailable)
            val avail = available as DesktopUpdateCheckResult.UpdateAvailable
            assertEquals("1.2.0", avail.latestVersion)
            assertEquals("https://github.com/caruno-git/Revera/releases/tag/v1.2.0", avail.releaseUrl)

            val upToDate = DesktopUpdateChecker.checkForUpdates(currentVersion = "1.2.0", endpointUrl = endpoint)
            assertTrue(upToDate is DesktopUpdateCheckResult.UpToDate)

            thread.join(2_000L)
        }

        // Closed port -> graceful Offline result, never throws.
        val closedPort = ServerSocket(0, 1, loopback).use { it.localPort }
        val offlineUrl = URI("http", null, loopback.hostAddress, closedPort, "/latest", null, null).toString()
        val offline = DesktopUpdateChecker.checkForUpdates(currentVersion = "1.1.0", endpointUrl = offlineUrl)
        assertTrue(offline is DesktopUpdateCheckResult.Offline)
    }
}
