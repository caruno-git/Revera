/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopPlaybackErrorFormatterTest {

    @Test
    fun classifiesNetworkTimeoutClearlyForUser() {
        val ru = formatUserFriendlyPlaybackError("Spotify media request timed out (network)", isRussian = true)
        val en = formatUserFriendlyPlaybackError("java.net.UnknownHostException: api-partner.spotify.com", isRussian = false)
        assertTrue(ru.contains("интернет", ignoreCase = true))
        assertTrue(en.contains("internet", ignoreCase = true))
    }

    @Test
    fun classifiesUnavailableStreamAndRateLimitSeparately() {
        val unavailableRu = formatUserFriendlyPlaybackError("HLS HTTP 403", isRussian = true)
        val rateLimitedEn = formatUserFriendlyPlaybackError("HTTP 429 too many requests", isRussian = false)
        val authEn = formatUserFriendlyPlaybackError("HTTP 401 Unauthorized", isRussian = false)
        assertTrue(unavailableRu.contains("трек", ignoreCase = true))
        assertTrue(rateLimitedEn.contains("rate-limited", ignoreCase = true))
        assertTrue(authEn.contains("sign in", ignoreCase = true))
    }
}
