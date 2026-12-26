/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DesktopPlaylistFeaturesTest {

    @Test
    fun buildDesktopShareUrlMapsSpotifyYoutubeAndFiltersLocalUris() {
        assertEquals(
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
            buildDesktopShareUrl("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"),
        )
        assertEquals(
            "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
            buildDesktopShareUrl("spotify:track:4cOdK2wGLETKBW3PvgPWqT"),
        )
        assertEquals(
            "https://open.spotify.com/album/1DFixLWuPkv3KT3TnV35m3",
            buildDesktopShareUrl("spotify:album:1DFixLWuPkv3KT3TnV35m3"),
        )
        assertEquals(
            "https://open.spotify.com/artist/0OdUWJ0sBjDrqHygGUXeCF",
            buildDesktopShareUrl("spotify:artist:0OdUWJ0sBjDrqHygGUXeCF"),
        )
        assertEquals(
            "https://open.spotify.com/show/4rOoJ6Egrf8K2IrywzwOMk",
            buildDesktopShareUrl("spotify:show:4rOoJ6Egrf8K2IrywzwOMk"),
        )
        assertEquals(
            "https://open.spotify.com/episode/512ojhOuo1ktJprKbVcKyQ",
            buildDesktopShareUrl("spotify:episode:512ojhOuo1ktJprKbVcKyQ"),
        )
        assertEquals(
            "https://open.spotify.com/user/revera",
            buildDesktopShareUrl("spotify:user:revera"),
        )
        assertEquals(
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            buildDesktopShareUrl("ytmusic:track:dQw4w9WgXcQ"),
        )
        assertEquals(
            "https://music.youtube.com/playlist?list=PL12345",
            buildDesktopShareUrl("ytmusic:playlist:PL12345"),
        )
        assertEquals(
            "https://music.youtube.com/browse/MPREb_abc123",
            buildDesktopShareUrl("ytmusic:album:MPREb_abc123"),
        )
        assertEquals(
            "https://open.spotify.com/playlist/direct",
            buildDesktopShareUrl("https://open.spotify.com/playlist/direct"),
        )

        assertNull(buildDesktopShareUrl(""))
        assertNull(buildDesktopShareUrl("   "))
        assertNull(buildDesktopShareUrl("spotify:collection:tracks"))
        assertNull(buildDesktopShareUrl("local:track:abc"))
        assertNull(buildDesktopShareUrl("revera:local:folder"))
        assertNull(buildDesktopShareUrl("spotify:playlist:"))
    }

    @Test
    fun connectedAuthResolvesSpotifyUserUriFromUriOrHandle() {
        assertEquals(
            "spotify:user:komarov42",
            DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Komarov",
                accountHandle = "komarov42",
                accountUri = "spotify:user:komarov42",
            ).resolvedUserUri(),
        )
        assertEquals(
            "spotify:user:komarov42",
            DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Komarov",
                accountHandle = "komarov42",
            ).resolvedUserUri(),
        )
        assertNull(
            DesktopAuthState.Connected(
                mode = DesktopAccountMode.SPOTIFY,
                accountName = "Spotify Account",
                accountHandle = "spotify",
            ).resolvedUserUri(),
        )
        assertNull(
            DesktopAuthState.Connected(
                mode = DesktopAccountMode.YTMUSIC,
                accountName = "YouTube Music",
                accountHandle = "ytmusic",
            ).resolvedUserUri(),
        )
    }
}
