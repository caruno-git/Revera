// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.InviteLinks
import com.music.spotui.di.AutoBrowser
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.Extensions
import com.music.spotui.pass.PassLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Routes incoming [MainActivity] intents: pass QR links (`orpheon://pass`, `orpheon-pass:`),
 * collaborative playlist and Blend invites, Spotify web URLs, and voice search queries.
 */
internal object MainActivityDeeplinks {
    private val SPOTIFY_URL = Regex(
        "(?:(?:open|www|play)\\.)?spotify\\.com/(?:intl-[a-z-]+/)?(track|album|playlist|artist|show|episode|audiobook)/([A-Za-z0-9]{22})",
    )
    private val PAGE_KINDS = setOf("playlist", "album", "artist", "show", "audiobook")

    /**
     * Spotify links (open.spotify.com/...) play or open their item; a pass QR code
     * (orpheon://pass?..., orpheon-pass:...) asks whether to send this phone's setup;
     * voice search plays its best match.
     */
    fun handle(
        context: Context,
        intent: Intent?,
        signedIn: Boolean,
        scope: CoroutineScope,
    ) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_VIEW -> handleViewIntent(context, intent, signedIn, scope)
            MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH -> {
                val query = intent.getStringExtra(SearchManager.QUERY).orEmpty()
                if (query.isNotBlank()) {
                    scope.launch { AutoBrowser.playFromSearch(query) }
                }
            }
        }
    }

    private fun handleViewIntent(
        context: Context,
        intent: Intent,
        signedIn: Boolean,
        scope: CoroutineScope,
    ) {
        val link = intent.data?.toString() ?: return
        // A pass QR code opened by the camera (orpheon://pass?..., orpheon-pass:...):
        // asks for confirmation and never sends on its own.
        if (PassLinks.offer(context, link, signedIn)) return
        // A collaborative-playlist invitation (...pt=...), Blend link, or spotify.link / spoti.fi short link.
        if (InviteLinks.handle(link)) return
        val uri = spotifyUri(link) ?: return
        // A shared list, artist, podcast, or audiobook opens on its page rather than auto-playing;
        // a track or episode plays immediately.
        if (uri.split(':').getOrNull(1) in PAGE_KINDS) {
            InviteLinks.page.value = uri
            return
        }
        // A track with an audio-source extension active goes through SongPlayer first, like any play.
        if (uri.startsWith("spotify:track:") && Extensions.hasAudioSource()) {
            SongPlayer.playSong(uri, alone = true)
            return
        }
        scope.launch {
            MyspotiRuntime.api.ready.first { it }
            try {
                MyspotiRuntime.api.player.play(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("deeplink play failed for $uri: ${e.message}")
            }
        }
    }

    /** `https://open.spotify.com/intl-fr/album/{id}?si=...` -> `spotify:album:{id}`. */
    fun spotifyUri(link: String): String? {
        val match = SPOTIFY_URL.find(link) ?: return null
        return "spotify:${match.groupValues[1]}:${match.groupValues[2]}"
    }
}
