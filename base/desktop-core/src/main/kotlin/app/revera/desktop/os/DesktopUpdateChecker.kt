/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Properties
import java.util.concurrent.TimeUnit

data class DesktopSemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null,
) : Comparable<DesktopSemVer> {
    override fun compareTo(other: DesktopSemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        return when {
            preRelease == null && other.preRelease == null -> 0
            preRelease == null -> 1
            other.preRelease == null -> -1
            else -> comparePreRelease(preRelease, other.preRelease)
        }
    }

    override fun toString(): String =
        if (preRelease.isNullOrBlank()) "$major.$minor.$patch" else "$major.$minor.$patch-$preRelease"

    companion object {
        private val SEMVER_REGEX = Regex("""^[vV]?(\d+)\.(\d+)(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+.*)?$""")

        fun parse(raw: String): DesktopSemVer? {
            val match = SEMVER_REGEX.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].ifBlank { "0" }.toIntOrNull() ?: return null
            val pre = match.groupValues[4].takeIf { it.isNotBlank() }
            return DesktopSemVer(major, minor, patch, pre)
        }

        private fun comparePreRelease(a: String, b: String): Int {
            val aParts = a.split('.')
            val bParts = b.split('.')
            val count = minOf(aParts.size, bParts.size)
            for (i in 0 until count) {
                val ai = aParts[i]
                val bi = bParts[i]
                if (ai == bi) continue
                val an = ai.toIntOrNull()
                val bn = bi.toIntOrNull()
                if (an != null && bn != null) return an.compareTo(bn)
                if (an != null) return -1
                if (bn != null) return 1
                return ai.compareTo(bi)
            }
            return aParts.size.compareTo(bParts.size)
        }
    }
}

sealed interface DesktopUpdateCheckResult {
    val currentVersion: String

    data class UpToDate(
        override val currentVersion: String,
    ) : DesktopUpdateCheckResult

    data class UpdateAvailable(
        override val currentVersion: String,
        val latestVersion: String,
        val releaseUrl: String,
        val releaseNotes: String = "",
    ) : DesktopUpdateCheckResult

    data class Offline(
        override val currentVersion: String,
        val reason: String,
    ) : DesktopUpdateCheckResult
}

object DesktopUpdateChecker {
    const val DEFAULT_RELEASES_API_URL = "https://api.github.com/repos/caruno-git/Revera/releases/latest"
    const val DEFAULT_RELEASES_PAGE_URL = "https://github.com/caruno-git/Revera/releases"
    private const val VERSION_RESOURCE = "revera-version.properties"
    private const val FALLBACK_VERSION = "1.1.0"

    private val json = Json { ignoreUnknownKeys = true }
    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun installedVersion(classLoader: ClassLoader = DesktopUpdateChecker::class.java.classLoader): String {
        val stream = classLoader.getResourceAsStream(VERSION_RESOURCE) ?: return FALLBACK_VERSION
        return try {
            stream.use { input ->
                val props = Properties().apply { load(input) }
                props.getProperty("version")?.trim()?.takeIf { it.isNotEmpty() } ?: FALLBACK_VERSION
            }
        } catch (_: IOException) {
            FALLBACK_VERSION
        }
    }

    fun checkForUpdates(
        currentVersion: String = installedVersion(),
        endpointUrl: String = DEFAULT_RELEASES_API_URL,
        httpClient: OkHttpClient = defaultClient,
    ): DesktopUpdateCheckResult {
        val currentSemVer = DesktopSemVer.parse(currentVersion)
            ?: return DesktopUpdateCheckResult.Offline(currentVersion, "Unrecognized installed version")

        val request = try {
            Request.Builder()
                .url(endpointUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Revera-Desktop/$currentVersion")
                .get()
                .build()
        } catch (e: IllegalArgumentException) {
            return DesktopUpdateCheckResult.Offline(currentVersion, e.message ?: "Invalid endpoint")
        }

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use DesktopUpdateCheckResult.Offline(currentVersion, "HTTP ${response.code}")
                }
                val body = response.body.string()
                val obj = json.parseToJsonElement(body) as? JsonObject
                    ?: return@use DesktopUpdateCheckResult.Offline(currentVersion, "Invalid release payload")
                val tagName = (obj["tag_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val htmlUrl = (obj["html_url"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    ?: DEFAULT_RELEASES_PAGE_URL
                val notes = (obj["body"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val latestSemVer = DesktopSemVer.parse(tagName)
                    ?: return@use DesktopUpdateCheckResult.Offline(currentVersion, "Invalid release tag")

                if (latestSemVer > currentSemVer) {
                    DesktopUpdateCheckResult.UpdateAvailable(
                        currentVersion = currentVersion,
                        latestVersion = latestSemVer.toString(),
                        releaseUrl = htmlUrl,
                        releaseNotes = notes,
                    )
                } else {
                    DesktopUpdateCheckResult.UpToDate(currentVersion = currentVersion)
                }
            }
        } catch (e: IOException) {
            DesktopUpdateCheckResult.Offline(currentVersion, e.message ?: "Network unavailable")
        } catch (e: Exception) {
            DesktopUpdateCheckResult.Offline(currentVersion, e.message ?: "Release check failed")
        }
    }
}
