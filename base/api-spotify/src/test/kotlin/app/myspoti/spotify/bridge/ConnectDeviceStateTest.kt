/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.spotify.bridge

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class ConnectDeviceStateTest {
    @Test fun `bridge distinguishes an empty device list from active remote playback`() {
        val node = System.getProperty("myspoti.node")?.takeIf { it.isNotBlank() } ?: "node"
        assumeTrue(runCatching {
            val check = ProcessBuilder(node, "--version").start()
            check.waitFor(5, TimeUnit.SECONDS) && check.exitValue() == 0
        }.getOrDefault(false), "Node is not installed")
        val script = File.createTempFile("spotify-connect-bridge", ".js")
        val harness = File.createTempFile("spotify-connect-test", ".js")
        try {
            script.writeText(javaClass.getResourceAsStream("/bridge/player-bridge.js")!!.bufferedReader().use { it.readText() })
            harness.writeText(javaClass.getResourceAsStream("/node/connect-device-state.js")!!.bufferedReader().use { it.readText() })
            val process = ProcessBuilder(node, harness.path, script.path).redirectErrorStream(true).start()
            try {
                assertTrue(process.waitFor(15, TimeUnit.SECONDS), "Bridge fixture timed out")
                val output = process.inputStream.bufferedReader().readText()
                assertEquals(0, process.exitValue(), output)
            } finally { if (process.isAlive) process.destroyForcibly() }
        } finally { script.delete(); harness.delete() }
    }
}
