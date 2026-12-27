/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.jam

import app.myspoti.api.Jam
import app.myspoti.api.JamAvailability
import app.myspoti.api.JamSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopJamMember
import app.revera.desktop.contracts.DesktopJamMode
import app.revera.desktop.contracts.DesktopJamSnapshot
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlaybackState
import kotlinx.coroutines.CancellationException
import java.util.Locale
import kotlin.math.abs

/**
 * Tracks host playback deltas to emit room state updates immediately on track, play/pause,
 * queue, or seek changes and periodically while playing.
 */
internal class JamHostBroadcastTracker {
    private var lastTrackUri: String? = null
    private var lastIsPlaying: Boolean = false
    private var lastPositionMs: Long = 0L
    private var lastBroadcastAtMs: Long = 0L
    private var lastQueueSig: String = ""

    fun record(uri: String, playing: Boolean, posMs: Long, atMs: Long, queueSig: String) = synchronized(this) {
        lastTrackUri = uri
        lastIsPlaying = playing
        lastPositionMs = posMs
        lastBroadcastAtMs = atMs
        lastQueueSig = queueSig
    }

    fun reset() = synchronized(this) {
        lastTrackUri = null
        lastIsPlaying = false
        lastPositionMs = 0L
        lastBroadcastAtMs = 0L
        lastQueueSig = ""
    }

    fun nextRoomStateIfDue(playbackState: DesktopPlaybackState, nowMs: Long = System.currentTimeMillis()): JamRoomState? {
        return synchronized(this) {
            val track = playbackState.currentTrack ?: return null
            val elapsed = (nowMs - lastBroadcastAtMs).coerceAtLeast(0L)
            val projected = if (lastIsPlaying) lastPositionMs + elapsed else lastPositionMs
            val upcoming = playbackState.toUpcomingJamQueue()
            val queueSig = upcoming.joinToString("|") { it.trackUri }

            val shouldSend = track.uri != lastTrackUri ||
                playbackState.isPlaying != lastIsPlaying ||
                abs(playbackState.positionMs - projected) > HOST_SEEK_JUMP_THRESHOLD_MS ||
                queueSig != lastQueueSig ||
                (playbackState.isPlaying && elapsed >= HOST_HEARTBEAT_INTERVAL_MS)
            if (!shouldSend) return null

            record(track.uri, playbackState.isPlaying, playbackState.positionMs, nowMs, queueSig)
            playbackState.toJamRoomState(nowMs, upcoming)
        }
    }

    companion object {
        private const val HOST_SEEK_JUMP_THRESHOLD_MS = 1_200L
        private const val HOST_HEARTBEAT_INTERVAL_MS = 2_000L
    }
}

/**
 * Caches resolved Spotify Jam invite links per session id.
 */
internal class SpotifyJamInviteCache {
    @Volatile private var cached: Pair<String, String?>? = null

    fun clear() { cached = null }

    suspend fun resolve(jam: Jam, session: JamSession): String? {
        session.inviteLink?.takeIf { it.isNotBlank() }?.let { return it }
        cached?.takeIf { it.first == session.id && !it.second.isNullOrBlank() }?.let { return it.second }
        val fetched = try {
            jam.inviteLink()?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val resolved = fetched ?: session.joinToken?.takeIf { it.isNotBlank() }?.let {
            "https://open.spotify.com/socialsession/$it"
        }
        cached = session.id to resolved
        return resolved
    }
}

/**
 * Stateless Jam snapshot mappers, Spotify Jam helpers, and guest command execution shared by
 * [DesktopJamController].
 */
internal object DesktopJamStateMapper {
    fun idleSnapshot(canHostSpotify: Boolean, error: String? = null): DesktopJamSnapshot = DesktopJamSnapshot(
        available = true,
        active = false,
        busy = false,
        mode = DesktopJamMode.NONE,
        canHostSpotifyJam = canHostSpotify,
        error = error,
    )

    fun mapSpotifySnapshot(
        session: JamSession,
        inviteUrl: String?,
        mirroring: Boolean,
        canHostSpotify: Boolean,
        syncStatus: JamSyncStatusSnapshot,
    ): DesktopJamSnapshot = DesktopJamSnapshot(
        available = true,
        active = true,
        busy = false,
        sessionId = session.id,
        inviteUrl = inviteUrl ?: session.inviteLink,
        isHost = session.isHost,
        members = session.members.map { DesktopJamMember(it.userUri, it.name, it.imageUrl, it.host) },
        mode = if (mirroring) DesktopJamMode.SPOTIFY_MIRROR else DesktopJamMode.SPOTIFY_JAM,
        canHostSpotifyJam = canHostSpotify,
        mirroringLocally = mirroring,
        allowGuestControl = true,
        syncDriftMs = if (mirroring) syncStatus.driftMs else 0L,
        syncStatus = if (mirroring) syncStatus.statusText ?: "Mirroring..." else null,
    )

    fun resolveProfileIdentity(authState: DesktopAuthState): Pair<String, String?> = when (authState) {
        is DesktopAuthState.Connected -> {
            val name = authState.accountName.trim().ifBlank { authState.accountHandle.trim() }.ifBlank { "Revera User" }
            name to authState.avatarUrl
        }
        else -> "Revera Desktop" to null
    }

    suspend fun probeSpotifyAvailability(jam: Jam, logger: DesktopLogger, tag: String): Boolean = try {
        jam.availability() == JamAvailability.AVAILABLE
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.debug(tag, "Spotify Jam availability check failed: ${e.message}")
        false
    }

    fun executeGuestCommand(
        msg: JamWireMessage,
        playbackBridge: DesktopJamPlaybackBridge,
        logger: DesktopLogger,
        tag: String,
    ) {
        val action = msg.action?.lowercase(Locale.ROOT) ?: return
        try {
            when (action) {
                ReveraJamMessageTypes.CMD_PLAY -> msg.track?.toDesktopAudioTrack()?.let {
                    playbackBridge.playTrack(it, listOf(it), (msg.positionMs ?: 0L).coerceAtLeast(0L))
                }
                ReveraJamMessageTypes.CMD_PAUSE -> playbackBridge.pause()
                ReveraJamMessageTypes.CMD_RESUME -> playbackBridge.resume()
                ReveraJamMessageTypes.CMD_SEEK -> msg.positionMs?.let { playbackBridge.seekTo(it.coerceAtLeast(0L)) }
                ReveraJamMessageTypes.CMD_NEXT -> playbackBridge.next()
                ReveraJamMessageTypes.CMD_PREVIOUS -> playbackBridge.previous()
                ReveraJamMessageTypes.CMD_ENQUEUE -> msg.track?.toDesktopAudioTrack()?.let { playbackBridge.enqueue(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(tag, "Guest command $action failed: ${e.message}", e)
        }
    }
}
