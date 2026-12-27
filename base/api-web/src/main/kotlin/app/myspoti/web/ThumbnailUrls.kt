/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.web

import java.net.URI
import java.net.URISyntaxException

/** Google image CDN size parameters describe a rendition, not the resolution of its source. */
object ThumbnailUrls {
    private val hosts = Regex("(?:lh|yt)\\d+\\.(?:googleusercontent\\.com|ggpht\\.com)")

    private fun parseDimensionSize(part: String): Int? {
        if (part.length < 2) return null
        val kind = part[0]
        if (kind != 'w' && kind != 'h' && kind != 's') return null
        var value = 0
        for (i in 1 until part.length) {
            val c = part[i]
            if (c !in '0'..'9') return null
            val d = c - '0'
            if (value > (Int.MAX_VALUE - d) / 10) return null
            value = value * 10 + d
        }
        return value
    }

    /** Requests a larger rendition without changing the crop, format, query or aspect ratio. */
    fun google(url: String, minPx: Int): String {
        if (minPx <= 0 || !url.startsWith("https://")) return url
        if (!url.contains("googleusercontent.com", ignoreCase = true) && !url.contains("ggpht.com", ignoreCase = true)) return url
        val uri = try { URI(url) } catch (_: URISyntaxException) { return url }
        if (uri.scheme != "https" || !hosts.matches(uri.host.orEmpty().lowercase()) || uri.rawUserInfo != null) return url
        val path = uri.rawPath.orEmpty()
        val eq = path.lastIndexOf('=')
        if (eq < 0) return url
        val parts = path.substring(eq + 1).split('-')
        val sizes = IntArray(parts.size)
        var edge = 0
        for (i in parts.indices) {
            val size = parseDimensionSize(parts[i]) ?: 0
            sizes[i] = size
            if (size > edge) edge = size
        }
        if (edge <= 0 || edge >= minPx) return url
        val resized = StringBuilder(path.length - eq)
        for (i in parts.indices) {
            if (i > 0) resized.append('-')
            val size = sizes[i]
            if (size <= 0) {
                resized.append(parts[i])
            } else {
                resized.append(parts[i][0]).append((size.toLong() * minPx + edge - 1) / edge)
            }
        }
        val pathStart = url.indexOf("://") + 3 + uri.rawAuthority.length
        return url.replaceRange(pathStart + eq + 1, pathStart + path.length, resized.toString())
    }
}
