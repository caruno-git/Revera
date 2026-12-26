/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.pass.PassCookie
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.os.AtomicFileStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

class DesktopSessionCookieVault(
    private val file: File,
    private val logger: DesktopLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    constructor(
        paths: DesktopPaths,
        logger: DesktopLogger,
        clockMs: () -> Long = System::currentTimeMillis,
    ) : this(
        file = File(paths.dataDir, SPOTIFY_SESSION_FILE_NAME),
        logger = logger,
        clockMs = clockMs,
    )

    private val lock = Any()

    fun saveSpotifyCookies(cookies: List<PassCookie>) {
        val sanitized = sanitizeCookies(cookies)
        val envelope = StoredCookieEnvelope(
            version = SCHEMA_VERSION,
            savedAtMs = clockMs(),
            cookies = sanitized,
        )
        val encoded = json.encodeToString(StoredCookieEnvelope.serializer(), envelope)
        synchronized(lock) {
            try {
                AtomicFileStore.writeTextAtomically(file, encoded)
                restrictPosixPermissionsIfSupported(file)
            } catch (e: IOException) {
                logger.warn(TAG, "Failed to persist Spotify session cookies: ${e.message}", e)
            }
        }
    }

    fun loadSpotifyCookies(): List<PassCookie> = synchronized(lock) {
        val raw = try {
            AtomicFileStore.readTextOrNull(file)
        } catch (e: IOException) {
            logger.warn(TAG, "Failed to read Spotify session cookie vault: ${e.message}", e)
            return emptyList()
        } ?: return emptyList()

        if (raw.isBlank()) return emptyList()

        return try {
            val envelope = json.decodeFromString(StoredCookieEnvelope.serializer(), raw)
            sanitizeCookies(envelope.cookies)
        } catch (e: SerializationException) {
            logger.warn(TAG, "Spotify session cookie vault is corrupt: ${e.message}")
            emptyList()
        } catch (e: IllegalArgumentException) {
            logger.warn(TAG, "Spotify session cookie vault contains invalid data: ${e.message}")
            emptyList()
        }
    }

    fun loadMergedSpotifyCookies(primary: List<PassCookie>): List<PassCookie> =
        mergeCookies(primary = primary, fallback = loadSpotifyCookies())

    fun mergeAndSaveSpotifyCookies(primary: List<PassCookie>) {
        val merged = mergeCookies(primary = primary, fallback = loadSpotifyCookies())
        if (merged.isNotEmpty()) {
            saveSpotifyCookies(merged)
        }
    }

    fun clearSpotifyCookies() {
        synchronized(lock) {
            try {
                Files.deleteIfExists(file.toPath())
            } catch (e: IOException) {
                logger.warn(TAG, "Failed to clear Spotify session cookie vault: ${e.message}", e)
            }
        }
    }

    private fun restrictPosixPermissionsIfSupported(target: File) {
        val path = target.toPath()
        if (!path.fileSystem.supportedFileAttributeViews().contains("posix")) return
        try {
            Files.setPosixFilePermissions(
                path,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        } catch (e: IOException) {
            logger.debug(TAG, "Unable to tighten POSIX permissions on cookie vault: ${e.message}")
        }
    }

    @Serializable
    private data class StoredCookieEnvelope(
        val version: Int = SCHEMA_VERSION,
        val savedAtMs: Long = 0L,
        val cookies: List<PassCookie> = emptyList(),
    )

    companion object {
        const val SPOTIFY_SESSION_FILE_NAME = "spotify-session.json"
        private const val SCHEMA_VERSION = 1
        private const val TAG = "SessionCookieVault"

        private val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private val IGNORED_COOKIE_NAMES = setOf(
            "optanonconsent",
            "optanonalertboxclosed",
            "eupubconsent-v2",
            "_ga",
            "_gid",
            "_gcl_au",
            "_fbp",
            "sp_adid",
        )

        private fun isPersistableCookie(name: String, value: String): Boolean {
            if (name.isEmpty()) return false
            if (name.lowercase() in IGNORED_COOKIE_NAMES) return false
            for (ch in name) {
                val code = ch.code
                if (code <= 0x20 || code >= 0x7F || ch == ';' || ch == '=') return false
            }
            for (ch in value) {
                if (ch == '\r' || ch == '\n' || ch == '\u0000' || ch == ';') return false
            }
            return true
        }

        fun sanitizeCookies(cookies: List<PassCookie>): List<PassCookie> {
            val merged = LinkedHashMap<String, String>(cookies.size)
            for (cookie in cookies) {
                val name = cookie.name.trim()
                if (!isPersistableCookie(name, cookie.value)) continue
                if (cookie.value.isNotEmpty() || name !in merged) {
                    merged[name] = cookie.value
                }
            }
            return merged.entries.map { PassCookie(name = it.key, value = it.value) }
        }

        fun mergeCookies(
            primary: List<PassCookie>,
            fallback: List<PassCookie>,
        ): List<PassCookie> {
            val merged = LinkedHashMap<String, String>(fallback.size + primary.size)
            for (cookie in fallback) {
                val name = cookie.name.trim()
                if (isPersistableCookie(name, cookie.value) && (cookie.value.isNotEmpty() || name !in merged)) {
                    merged[name] = cookie.value
                }
            }
            for (cookie in primary) {
                val name = cookie.name.trim()
                if (isPersistableCookie(name, cookie.value) && (cookie.value.isNotEmpty() || name !in merged)) {
                    merged[name] = cookie.value
                }
            }
            return merged.entries.map { PassCookie(name = it.key, value = it.value) }
        }
    }
}
