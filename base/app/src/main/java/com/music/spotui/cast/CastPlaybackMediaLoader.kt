package com.music.spotui.cast

import android.net.Uri
import app.myspoti.engine.R
import app.myspoti.host.android.Covers
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.LocalPlayer
import com.music.spotui.extensions.ExtensionAudio
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Cast media loading and source resolution: probes local/offline/extension tracks through
 * [CastServer], chooses direct URLs when safe or falls back to phone-proxied streaming,
 * publishes local cover art, and handles consecutive load failures.
 */
internal class CastPlaybackMediaLoader(
    private val state: CastPlaybackState,
    private val currentPositionMs: () -> Long,
) {
    /** Songs whose direct address the device could not play: proxied by the phone instead. */
    private val directFailed = Collections.newSetFromMap(IdentityHashMap<LocalTrack, Boolean>())
    private var lastLoadDirect = false

    fun load(gen: Int, t: LocalTrack) {
        if (gen != state.generation || state.currentTrack() !== t || state.phase != CastPhase.READY) return
        val a = state.session ?: return
        val entry = try {
            CastServer.probe(t.uri, t.uri.lastPathSegment.orEmpty())
        } catch (e: Exception) {
            state.log("could not open the song for the device: ${e.javaClass.simpleName}")
            if (state.currentTrack() === t) loadFailed(gen, "song not readable")
            return
        }
        // Skipped again while the song was opened (an extension may take seconds).
        if (gen != state.generation || state.currentTrack() !== t || state.phase != CastPhase.READY) return
        val direct = directUrl(t)
        val url = direct ?: CastServer.publish(entry)
        val cover = coverUrl(t)
        val req = state.nextRequestId()
        state.loadRequest = req
        state.mediaSessionId = -1
        state.settleAfterLoad = true
        state.loaded = t
        lastLoadDirect = direct != null
        val at = state.startMs
        val wantPlaying = state.wantPlaying
        state.send(
            CastProtocol.NS_MEDIA,
            CastProtocol.load(
                req,
                a.sessionId,
                url,
                entry.mime,
                t.durationMs,
                t.title,
                t.artist,
                t.album,
                cover,
                at,
                wantPlaying,
            ),
        )
        val sizeText = if (entry.length >= 0) "${entry.length / 1024} KB" else "length unknown"
        val viaText = if (direct != null) "direct address" else "through the phone"
        val pausedSuffix = if (wantPlaying) "" else ", paused"
        state.log("load sent: ${entry.mime}, $sizeText, $viaText, from ${at / 1000} s$pausedSuffix")
    }

    fun loadFailed(gen: Int, why: String) {
        val t = state.loaded ?: state.currentTrack() ?: return
        if (lastLoadDirect && t === state.currentTrack()) {
            state.log("$why from its direct address: through the phone instead")
            directFailed += t
            state.loaded = null
            state.startMs = currentPositionMs()
            load(gen, t)
            return
        }
        val failureCount = ++state.failures
        state.playerState = "IDLE"
        state.log("$why (failure $failureCount in a row)")
        state.main.post {
            if (gen != state.generation || !state.isActive()) return@post
            if (failureCount < MAX_CONSECUTIVE_FAILURES) {
                LocalPlayer.next()
            } else {
                state.wantPlaying = false
                LocalPlayer.castChanged()
                state.onToast(R.string.cast_failed)
            }
        }
    }

    fun reset() {
        directFailed.clear()
        lastLoadDirect = false
    }

    /** An extension's plain address (no headers, no DASH) the device can fetch itself, or null. */
    private fun directUrl(t: LocalTrack): String? {
        if (t.uri.scheme != ExtensionAudio.SCHEME || t in directFailed) return null
        val s = runCatching { ExtensionAudio.resolve(t.uri) }.getOrNull() ?: return null
        return s.url.takeIf { s.manifest == null && s.headers.isEmpty() && (it.startsWith("https://") || it.startsWith("http://")) }
    }

    private fun coverUrl(t: LocalTrack): String? {
        val art = t.artUri.toString().takeIf { it.isNotBlank() } ?: return null
        val large = runCatching { Covers.large(art) }.getOrDefault(art)
        if (large.startsWith("https://") || large.startsWith("http://")) return large
        val u = Uri.parse(large)
        return if (u.scheme == "content" || u.scheme == "file" || u.scheme == "android.resource") {
            runCatching { CastServer.publish(CastServer.Entry(u, "", -1, cover = true)) }.getOrNull()
        } else {
            null
        }
    }

    private companion object {
        const val MAX_CONSECUTIVE_FAILURES = 3
    }
}
