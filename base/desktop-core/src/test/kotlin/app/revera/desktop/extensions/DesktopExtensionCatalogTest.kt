/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.CodeHost
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.revera.desktop.contracts.DesktopCatalogEntryAction
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopSettingsStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DesktopExtensionCatalogTest {

    private class FakeSettingsStore(initial: DesktopSettings = DesktopSettings()) : DesktopSettingsStore {
        private val state = MutableStateFlow(initial)
        override val settings: StateFlow<DesktopSettings> = state.asStateFlow()
        override fun current(): DesktopSettings = state.value
        override suspend fun update(transform: (DesktopSettings) -> DesktopSettings): DesktopSettings {
            val next = transform(state.value)
            state.value = next
            return next
        }
        override suspend fun reload(): DesktopSettings = state.value
        override suspend fun reset(): DesktopSettings {
            state.value = DesktopSettings()
            return state.value
        }
    }

    private fun testPaths(root: File): DesktopPaths = DesktopPaths(
        configDir = File(root, "config"),
        dataDir = File(root, "data"),
        cacheDir = File(root, "cache"),
        logsDir = File(root, "logs"),
        extensionsDir = File(root, "extensions"),
        downloadsDir = File(root, "downloads"),
        browserProfileDir = File(root, "browser"),
        lyricsCacheDir = File(root, "lyrics-cache"),
        streamCacheDir = File(root, "stream-cache"),
    ).also { it.ensureDirectories() }

    private fun packAudioExtension(
        id: String,
        name: String,
        version: String,
        versionCode: Int,
        streamUrl: String = "https://cdn.example.com/track.flac",
    ): ByteArray {
        val manifest = """
            {
              "id": "$id",
              "name": "$name",
              "version": "$version",
              "versionCode": $versionCode,
              "apiVersion": 1,
              "author": "Catalog Tests",
              "description": "Test audio source $version",
              "main": "main.js",
              "actions": [
                { "name": "audio.source", "why": "Resolve audio stream" }
              ]
            }
        """.trimIndent()
        val script = """
            myspoti.provide('audio-source', function(q) {
              return { url: "$streamUrl", codec: "flac" };
            });
        """.trimIndent()
        return ExtensionPackage.packFiles(
            mapOf(
                "manifest.json" to manifest.toByteArray(Charsets.UTF_8),
                "main.js" to script.toByteArray(Charsets.UTF_8),
            ),
        )
    }

    private fun wrapAsRepoArchive(rootFolder: String, id: String, name: String, version: String, versionCode: Int): ByteArray {
        val manifest = """
            {
              "id": "$id",
              "name": "$name",
              "version": "$version",
              "versionCode": $versionCode,
              "apiVersion": 1,
              "author": "Archive Author",
              "description": "Packed from repository archive",
              "main": "main.js",
              "actions": [
                { "name": "audio.source", "why": "Stream audio" }
              ]
            }
        """.trimIndent()
        val script = """
            myspoti.provide('audio-source', function(q) {
              return { url: "https://cdn.example.com/archive.mp3", codec: "mp3" };
            });
        """.trimIndent()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("$rootFolder/manifest.json"))
            z.write(manifest.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry("$rootFolder/main.js"))
            z.write(script.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry("$rootFolder/docs/ignored.txt"))
            z.write("ignored".toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
        return out.toByteArray()
    }

    private fun localUrl(port: Int, path: String): String {
        val builder = HttpUrl.Builder()
            .scheme("http")
            .host(InetAddress.getLoopbackAddress().hostAddress)
            .port(port)
        path.trimStart('/').split('/').filter { it.isNotEmpty() }.forEach { segment ->
            builder.addPathSegment(segment)
        }
        return builder.build().toString()
    }

    private fun plainTestHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    @Test
    fun fetchesOfficialAndCustomReposInstallsVerifiesShaAndUpdatesAll(@TempDir tempDir: Path) = runTest {
        val v1Zip = packAudioExtension("com.test.hifi", "HiFi Direct", "1.0.0", 1)
        val v1Sha = ExtensionPackage.sha256(v1Zip)
        val v2Zip = packAudioExtension("com.test.hifi", "HiFi Direct", "2.0.0", 2)
        val v2Sha = ExtensionPackage.sha256(v2Zip)
        val badShaZip = packAudioExtension("com.test.tampered", "Tampered Ext", "1.0.0", 1)
        val archiveZip = wrapAsRepoArchive("ext-repo-main", "com.test.archive", "Repo Archive Ext", "1.1.0", 11)

        var serveV2 = false
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/official/index.json") { ex ->
            val (ver, code, file, sha) = if (serveV2) {
                listOf("2.0.0", "2", "hifi-v2.zip", v2Sha)
            } else {
                listOf("1.0.0", "1", "hifi-v1.zip", v1Sha)
            }
            val body = """
                {
                  "format": 1,
                  "name": "Official Test Catalog",
                  "extensions": [
                    {
                      "id": "com.test.hifi",
                      "name": "HiFi Direct",
                      "version": "$ver",
                      "versionCode": $code,
                      "apiVersion": 1,
                      "author": "Catalog Tests",
                      "description": "Lossless audio extension",
                      "actions": [{ "name": "audio.source", "why": "Stream audio" }],
                      "url": "$file",
                      "sha256": "$sha"
                    },
                    {
                      "id": "com.test.tampered",
                      "name": "Tampered Ext",
                      "version": "1.0.0",
                      "versionCode": 1,
                      "apiVersion": 1,
                      "author": "Catalog Tests",
                      "actions": [{ "name": "audio.source", "why": "Stream audio" }],
                      "url": "tampered.zip",
                      "sha256": "0000000000000000000000000000000000000000000000000000000000000000"
                    }
                  ]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/official/hifi-v1.zip") { ex ->
            ex.sendResponseHeaders(200, v1Zip.size.toLong())
            ex.responseBody.use { it.write(v1Zip) }
        }
        server.createContext("/official/hifi-v2.zip") { ex ->
            ex.sendResponseHeaders(200, v2Zip.size.toLong())
            ex.responseBody.use { it.write(v2Zip) }
        }
        server.createContext("/official/tampered.zip") { ex ->
            ex.sendResponseHeaders(200, badShaZip.size.toLong())
            ex.responseBody.use { it.write(badShaZip) }
        }
        server.createContext("/custom/index.json") { ex ->
            val body = """
                {
                  "format": 1,
                  "name": "Custom Audio Repo",
                  "extensions": [
                    {
                      "id": "com.test.archive",
                      "name": "Repo Archive Ext",
                      "version": "1.1.0",
                      "versionCode": 11,
                      "apiVersion": 1,
                      "author": "Archive Author",
                      "actions": [{ "name": "audio.source", "why": "Stream audio" }],
                      "url": "repo-archive.zip",
                      "sha256": ""
                    }
                  ]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/custom/repo-archive.zip") { ex ->
            ex.sendResponseHeaders(200, archiveZip.size.toLong())
            ex.responseBody.use { it.write(archiveZip) }
        }
        server.createContext("/blocked.json") { ex ->
            val body = """{"blocked":[{"id":"com.test.blocked","reason":"malicious test"}],"flagged":[]}"""
                .toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        val port = server.address.port
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore()
        val host = DesktopExtensionHostImpl(
            paths = paths,
            settingsStore = settings,
            loadBuiltins = false,
        )
        val fetcher = DesktopExtensionCatalogFetcher(
            paths = paths,
            httpClient = plainTestHttpClient(),
            allowPlainHttpForTests = true,
            blockedUrlOverride = localUrl(port, "/blocked.json"),
        )
        val catalog = DesktopExtensionCatalogServiceImpl(
            settingsStore = settings,
            extensions = host,
            fetcher = fetcher,
            officialRepoUrl = localUrl(port, "/official/index.json"),
            includeCommunityDiscovery = false,
        )

        try {
            host.initialize()
            catalog.refresh(force = true)

            val snap1 = catalog.snapshot.value
            assertFalse(snap1.loading)
            assertEquals(2, snap1.entries.size)
            val hifiEntry = snap1.entries.first { it.id == "com.test.hifi" }
            assertTrue(hifiEntry.official)
            assertTrue(hifiEntry.providesAudio)
            assertEquals(DesktopCatalogEntryAction.INSTALL, catalog.actionFor(hifiEntry, host.extensions.value))

            // 1-click install with valid SHA-256 activates runtime immediately.
            val installedV1 = catalog.installEntry(hifiEntry)
            assertEquals("1.0.0", installedV1.version)
            assertTrue(installedV1.enabled)
            assertTrue("com.test.hifi" in host.audioSourceIds())
            assertEquals(DesktopCatalogEntryAction.INSTALLED, catalog.actionFor(hifiEntry, host.extensions.value))

            // Checksum mismatch is strictly rejected.
            val tamperedEntry = snap1.entries.first { it.id == "com.test.tampered" }
            val mismatchError = runCatching { catalog.installEntry(tamperedEntry) }.exceptionOrNull()
            assertTrue(mismatchError is ExtensionException)
            assertTrue(mismatchError?.message?.contains("checksum", ignoreCase = true) == true)

            // Add custom repo URL, persist in settings, and install repository-wrapped archive.
            val customRepoUrl = localUrl(port, "/custom/index.json")
            catalog.addRepository(customRepoUrl)
            assertEquals(listOf(customRepoUrl), settings.current().extensionRepositories)
            val archiveEntry = catalog.snapshot.value.entries.first { it.id == "com.test.archive" }
            val archiveRecord = catalog.installEntry(archiveEntry)
            assertEquals("1.1.0", archiveRecord.version)
            assertTrue("com.test.archive" in host.audioSourceIds())

            // Publish v2 in official index, verify UPDATE detection and updateAll().
            serveV2 = true
            catalog.refresh(force = true)
            val hifiV2 = catalog.snapshot.value.entries.first { it.id == "com.test.hifi" }
            assertEquals(DesktopCatalogEntryAction.UPDATE, catalog.actionFor(hifiV2, host.extensions.value))
            val updatedCount = catalog.updateAll()
            assertEquals(1, updatedCount)
            assertEquals("2.0.0", host.extensions.value.first { it.id == "com.test.hifi" }.version)

            // Remove custom repo URL cleanly.
            catalog.removeRepository(customRepoUrl)
            assertTrue(settings.current().extensionRepositories.isEmpty())
            assertTrue(catalog.snapshot.value.entries.none { it.id == "com.test.archive" })
        } finally {
            catalog.close()
            host.close()
            server.stop(0)
        }
    }

    @Test
    fun searchesRemoteGitHubAndDirectRepoAndAppliesBlocklistOnFirstDiscovery(@TempDir tempDir: Path) = runTest {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/official/index.json") { ex ->
            val body = """{"format":1,"name":"Official","extensions":[]}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/blocked.json") { ex ->
            val body = """{"blocked":[{"id":"io.test.badext","reason":"unsafe"}],"flagged":[]}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/discovery/github") { ex ->
            val body = """
                {
                  "items": [
                    {
                      "full_name": "acme/bad-ext",
                      "owner": { "login": "acme", "id": 10 },
                      "default_branch": "main",
                      "pushed_at": "2026-12-20T00:00:00Z",
                      "id": 101
                    }
                  ]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/discovery/empty-gitlab") { ex ->
            val body = "[]".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/discovery/codeberg-429") { ex ->
            ex.sendResponseHeaders(429, -1)
            ex.close()
        }
        server.createContext("/ratings") { ex ->
            val body = """{"items":[]}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/remote-search") { ex ->
            val body = """
                {
                  "items": [
                    {
                      "full_name": "mehfooz/editvault",
                      "owner": { "login": "mehfooz", "id": 22 },
                      "default_branch": "main",
                      "pushed_at": "2026-12-28T00:00:00Z",
                      "id": 202
                    },
                    {
                      "full_name": "noise/not-an-ext",
                      "owner": { "login": "noise", "id": 23 },
                      "default_branch": "main",
                      "id": 203
                    }
                  ]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/raw/acme/bad-ext/main/manifest.json") { ex ->
            val body = """
                {
                  "id": "io.test.badext",
                  "name": "Bad Ext",
                  "version": "1.0.0",
                  "versionCode": 1,
                  "apiVersion": 1,
                  "author": "Acme",
                  "description": "Blocked test extension",
                  "main": "main.js",
                  "actions": [{ "name": "audio.source", "why": "Test audio" }]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/raw/mehfooz/editvault/main/manifest.json") { ex ->
            val body = """
                {
                  "id": "io.github.editvault.audio",
                  "name": "EditVault",
                  "version": "4.2.6",
                  "versionCode": 18,
                  "apiVersion": 1,
                  "author": "EditVault",
                  "description": "Audio and download source with FLAC and SoundCloud support.",
                  "main": "main.js",
                  "category": "tools",
                  "tags": ["flac", "soundcloud"],
                  "actions": [
                    { "name": "audio.source", "why": "Resolve audio stream" },
                    { "name": "download.source", "why": "Download track audio" }
                  ]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/raw/noise/not-an-ext/main/manifest.json") { ex ->
            ex.sendResponseHeaders(404, -1)
            ex.close()
        }
        server.start()

        val port = server.address.port
        val paths = testPaths(tempDir.toFile())
        val settings = FakeSettingsStore()
        val host = DesktopExtensionHostImpl(paths = paths, settingsStore = settings, loadBuiltins = false)
        val fetcher = DesktopExtensionCatalogFetcher(
            paths = paths,
            httpClient = plainTestHttpClient(),
            allowPlainHttpForTests = true,
            discoverySearchUrlOverride = { codeHost ->
                when (codeHost) {
                    CodeHost.GITHUB -> localUrl(port, "/discovery/github")
                    CodeHost.GITLAB -> localUrl(port, "/discovery/empty-gitlab")
                    CodeHost.CODEBERG -> localUrl(port, "/discovery/codeberg-429")
                }
            },
            ratingsUrlOverride = localUrl(port, "/ratings"),
            blockedUrlOverride = localUrl(port, "/blocked.json"),
            remoteSearchUrlOverride = { localUrl(port, "/remote-search") },
            directRepoManifestUrlOverride = { repo, branch ->
                localUrl(port, "/raw/${repo.owner}/${repo.name}/$branch/manifest.json")
            },
        )
        val catalog = DesktopExtensionCatalogServiceImpl(
            settingsStore = settings,
            extensions = host,
            fetcher = fetcher,
            officialRepoUrl = localUrl(port, "/official/index.json"),
            includeCommunityDiscovery = true,
        )

        try {
            host.initialize()
            catalog.refresh(force = true)

            val snap = catalog.snapshot.value
            assertEquals(1, snap.entries.size)
            assertEquals("blocked", snap.entries.first().hiddenReason)
            val discoveryStatus = snap.repos.first { it.community }
            assertEquals(1, discoveryStatus.entryCount)
            assertEquals(null, discoveryStatus.error)

            // Remote keyword search finds EditVault and ignores repos without valid manifests.
            val keywordResults = catalog.searchRemote("editvault")
            assertEquals(1, keywordResults.size)
            assertEquals("io.github.editvault.audio", keywordResults.first().id)
            assertEquals("EditVault", keywordResults.first().name)
            assertTrue(keywordResults.first().providesAudio)
            assertTrue(keywordResults.first().providesDownloads)

            // Direct owner/repo lookup resolves manifest via HEAD -> main fallback.
            val directResults = catalog.searchRemote("mehfooz/editvault")
            assertEquals(1, directResults.size)
            assertEquals("io.github.editvault.audio", directResults.first().id)
        } finally {
            catalog.close()
            host.close()
            server.stop(0)
        }
    }

    @Test
    fun rejectsPlainHttpEndpointsInProductionMode(@TempDir tempDir: Path) {
        val paths = testPaths(tempDir.toFile())
        val prodFetcher = DesktopExtensionCatalogFetcher(paths = paths, allowPlainHttpForTests = false)
        assertThrows(ExtensionException::class.java) {
            prodFetcher.validateEndpointUrl("http://example.com/index.json")
        }
        assertThrows(ExtensionException::class.java) {
            prodFetcher.validateEndpointUrl("not-a-url")
        }
    }
}
