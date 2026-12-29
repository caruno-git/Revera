/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopLogLevel
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopPlatform
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class DesktopAppLogTest {

    private fun testPaths(tempDir: Path): DesktopPaths = DesktopPlatformPaths.resolve(
        osName = "Windows 11",
        env = { key -> if (key == "LOCALAPPDATA") tempDir.toFile().absolutePath else null },
        userHome = tempDir.toFile(),
    )

    @Test
    fun ringBufferRetainsLatestEntriesWithinCapacity(@TempDir tempDir: Path) {
        var now = 1_700_000_000_000L
        DesktopAppLog(
            paths = testPaths(tempDir),
            maxEntries = 5,
            clockMs = { now.also { now += 1_000L } },
        ).use { appLog ->
            for (index in 1..8) {
                appLog.info("Player", "Event #$index")
            }

            val captured = appLog.entries.value
            assertEquals(5, captured.size)
            assertEquals(listOf("Event #4", "Event #5", "Event #6", "Event #7", "Event #8"), captured.map { it.message })
            assertEquals(DesktopLogLevel.INFO, captured.first().level)
            assertEquals("Player", captured.first().tag)
        }
    }

    @Test
    fun redactsBearerTokensSpotifyCookiesSapisidAndQuerySecrets(@TempDir tempDir: Path) {
        DesktopAppLog(paths = testPaths(tempDir)).use { appLog ->
            val bearerSecret = "eyJhbGciOiJIUzI1NiJ9.payload_secret_part.signature99"
            val spDcSecret = "AQB_very_sensitive_sp_dc_cookie_value"
            val spKeySecret = "secret-sp-key-778899"
            val sapisidSecret = "SAPISID_VALUE_12345/AbCdEf"
            val queryTokenSecret = "tok_live_query_987654"

            appLog.info("Auth", "Authorization: Bearer $bearerSecret")
            appLog.info("Auth", "Standalone Bearer $bearerSecret accepted")
            appLog.info("Cookie", "Loaded sp_dc=$spDcSecret and sp_key=$spKeySecret for session")
            appLog.info("Ytm", "Header SAPISID=$sapisidSecret __Secure-3PAPISID=sec_3p_999 SAPISIDHASH 1700000_hashvalue99")
            appLog.info("Http", "GET https://api.example.org/v1/tracks?access_token=$queryTokenSecret&track=4cOdK2wGLETKBW3PvgPWqT")
            appLog.warn("Net", "Request failed", IllegalStateException("Bad cookie sp_dc=$spDcSecret"))
            appLog.flush()

            val combinedMemory = appLog.entries.value.joinToString("\n") { it.message }
            val combinedDisk = AtomicFileStore.readTextOrNull(appLog.logFile).orEmpty()

            for (content in listOf(combinedMemory, combinedDisk)) {
                assertFalse(content.contains(bearerSecret), "Bearer token leaked in logs")
                assertFalse(content.contains(spDcSecret), "sp_dc leaked in logs")
                assertFalse(content.contains(spKeySecret), "sp_key leaked in logs")
                assertFalse(content.contains(sapisidSecret), "SAPISID leaked in logs")
                assertFalse(content.contains("sec_3p_999"), "__Secure-3PAPISID leaked in logs")
                assertFalse(content.contains("1700000_hashvalue99"), "SAPISIDHASH leaked in logs")
                assertFalse(content.contains(queryTokenSecret), "Query access_token leaked in logs")
                assertTrue(content.contains("(hidden)"), "Expected (hidden) redaction marker")
                assertTrue(content.contains("track=4cOdK2wGLETKBW3PvgPWqT"), "Non-secret track id must remain intact")
            }
        }
    }

    @Test
    fun rotatesLogFileWhenSizeExceedsThreshold(@TempDir tempDir: Path) {
        val paths = testPaths(tempDir)
        DesktopAppLog(
            paths = paths,
            maxFileBytes = 512L,
            maxBackupFiles = 2,
        ).use { appLog ->
            val payload = "Track playback telemetry update " + "x".repeat(80)
            repeat(20) { index ->
                appLog.info("Engine", "$index $payload")
            }
            appLog.flush()

            val current = File(paths.logsDir, DesktopAppLog.LOG_FILE_NAME)
            val backup1 = File(paths.logsDir, "${DesktopAppLog.LOG_FILE_NAME}.1")
            val backup2 = File(paths.logsDir, "${DesktopAppLog.LOG_FILE_NAME}.2")
            val backup3 = File(paths.logsDir, "${DesktopAppLog.LOG_FILE_NAME}.3")

            assertTrue(current.isFile)
            assertTrue(backup1.isFile, "Expected rotated backup .1")
            assertTrue(backup2.isFile, "Expected rotated backup .2")
            assertFalse(backup3.exists(), "Old backups beyond maxBackupFiles must be removed")
            assertTrue(current.length() <= 512L)
        }
    }

    @Test
    fun buffersAsynchronouslyFlushesOnErrorAndCloseAndHonorsMinFileLevel(@TempDir tempDir: Path) {
        val paths = testPaths(tempDir)
        DesktopAppLog(
            paths = paths,
            flushIntervalMs = 60_000L,
            flushBufferBytes = 65_536,
        ).use { appLog ->
            appLog.debug("Trace", "High frequency debug line")
            appLog.info("Boot", "Buffered startup info")

            assertEquals(2, appLog.entries.value.size)
            assertFalse(appLog.logFile.exists(), "Hot path log() must not block on synchronous disk writes")

            appLog.flush()
            val afterExplicitFlush = AtomicFileStore.readTextOrNull(appLog.logFile).orEmpty()
            assertTrue(afterExplicitFlush.contains("Buffered startup info"))
            assertFalse(afterExplicitFlush.contains("High frequency debug line"))

            appLog.info("Engine", "Queued before error")
            appLog.error("Engine", "Immediate error flush")
            val afterError = AtomicFileStore.readTextOrNull(appLog.logFile).orEmpty()
            assertTrue(afterError.contains("Queued before error"))
            assertTrue(afterError.contains("Immediate error flush"))
        }

        val debugPaths = DesktopPlatformPaths.resolve(
            osName = "Windows 11",
            env = { key -> if (key == "LOCALAPPDATA") tempDir.resolve("debug-logs").toFile().absolutePath else null },
            userHome = tempDir.resolve("debug-logs").toFile(),
        )
        val debugLog = DesktopAppLog(
            paths = debugPaths,
            minFileLevel = DesktopLogLevel.DEBUG,
            flushIntervalMs = 60_000L,
            flushBufferBytes = 65_536,
        )
        debugLog.debug("Verbose", "Included when minFileLevel is DEBUG")
        assertFalse(debugLog.logFile.exists())
        debugLog.close()
        val flushedOnClose = AtomicFileStore.readTextOrNull(debugLog.logFile).orEmpty()
        assertTrue(flushedOnClose.contains("Included when minFileLevel is DEBUG"))
    }

    @Test
    fun exportsDiagnosticsBundleWithSystemPathsSettingsAndMaskedLogs(@TempDir tempDir: Path) = runTest {
        val paths = testPaths(tempDir)
        paths.ensureDirectories()
        val settings = DesktopSettings(
            accountMode = DesktopAccountMode.YTMUSIC,
            themeMode = DesktopThemeMode.AMOLED,
            localMusicDirectories = listOf("/music/a", "/music/b"),
        )
        DesktopAppLog(
            paths = paths,
            platform = DesktopPlatform.LINUX,
            settingsProvider = { settings },
            clockMs = { 1_700_000_000_000L },
        ).use { appLog ->
            appLog.info("Boot", "Revera started cleanly")
            appLog.error("Auth", "Cookie: sp_dc=TOP_SECRET_EXPORT_VALUE; SAPISID=YTM_SECRET_999")

            val dest = tempDir.resolve("exports/revera-diagnostics.txt").toFile()
            val exported = appLog.exportDiagnostics(dest)
            assertEquals(dest, exported)
            assertTrue(dest.isFile)

            val content = AtomicFileStore.readTextOrNull(dest).orEmpty()
            assertTrue(content.contains("=== Revera Desktop Diagnostics ==="))
            assertTrue(content.contains("Platform: Linux"))
            assertTrue(content.contains("JavaVersion:"))
            assertTrue(content.contains("[Paths]"))
            assertTrue(content.contains("configDir:"))
            assertTrue(content.contains("[SettingsSummary]"))
            assertTrue(content.contains("accountMode: YTMUSIC"))
            assertTrue(content.contains("themeMode: AMOLED"))
            assertTrue(content.contains("localMusicDirectoryCount: 2"))
            assertTrue(content.contains("Revera started cleanly"))
            assertFalse(content.contains("TOP_SECRET_EXPORT_VALUE"))
            assertFalse(content.contains("YTM_SECRET_999"))
        }
    }
}
