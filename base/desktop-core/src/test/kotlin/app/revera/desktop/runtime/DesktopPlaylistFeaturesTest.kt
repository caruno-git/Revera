/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAuthState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.file.Path
import java.util.Random
import javax.imageio.ImageIO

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

    @Test
    fun playlistCoverEncoderCenterCropsToSquare640JpegUnder256KiB(@TempDir tempDir: Path) {
        val wideArgb = BufferedImage(1200, 800, BufferedImage.TYPE_INT_ARGB)
        val rng = Random(42L)
        for (y in 0 until wideArgb.height) {
            for (x in 0 until wideArgb.width) {
                val alpha = if (x < 40) 0 else 255
                val rgb = Color(rng.nextInt(256), rng.nextInt(256), rng.nextInt(256), alpha).rgb
                wideArgb.setRGB(x, y, rgb)
            }
        }
        val pngFile = tempDir.resolve("cover.png").toFile()
        ImageIO.write(wideArgb, "png", pngFile)

        val encoded = DesktopPlaylistCoverEncoder.encodeFile(pngFile)
        assertNotNull(encoded)
        val jpeg = requireNotNull(encoded)
        assertTrue(jpeg.size in 1_000..DesktopPlaylistCoverEncoder.MAX_JPEG_BYTES, "Expected JPEG <= 256 KiB, got ${jpeg.size}")
        assertEquals(0xFF.toByte(), jpeg[0])
        assertEquals(0xD8.toByte(), jpeg[1])

        val decoded = ImageIO.read(ByteArrayInputStream(jpeg))
        assertNotNull(decoded)
        assertEquals(DesktopPlaylistCoverEncoder.TARGET_SIZE_PX, decoded.width)
        assertEquals(DesktopPlaylistCoverEncoder.TARGET_SIZE_PX, decoded.height)

        assertNull(DesktopPlaylistCoverEncoder.encodeFile(tempDir.resolve("missing.png").toFile()))
    }
}
