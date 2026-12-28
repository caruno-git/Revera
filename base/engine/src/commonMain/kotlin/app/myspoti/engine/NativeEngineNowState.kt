// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Publishes [NativeEngine.Now] snapshots and manages episode-only playback speed application
 * without requiring the engine's state mutex (so UI/mirror state reflects local player transitions
 * immediately even while a network state report is in flight).
 */
internal class NativeEngineNowState(
    private val player: DrmPlayer,
    private val env: Environment,
) {
    private val _now = MutableStateFlow<NativeEngine.Now?>(null)
    val now: StateFlow<NativeEngine.Now?> = _now

    @Volatile private var episodeSpeed: Double = 1.0
    private var appliedPlayerSpeed: Double = 1.0

    fun effectiveSpeed(uri: String?, contentType: String? = null): Double =
        if (contentType == "EPISODE" || uri?.startsWith("spotify:episode:") == true) episodeSpeed else 1.0

    fun applySpeedFor(uri: String?, contentType: String? = null): Double {
        val target = effectiveSpeed(uri, contentType)
        if (target != appliedPlayerSpeed) {
            appliedPlayerSpeed = target
            player.setSpeed(target)
        }
        return target
    }

    fun setSpeed(speed: Double, currentTrack: SmTrack?) {
        episodeSpeed = speed.coerceIn(0.5, 3.5)
        val uri = currentTrack?.metadata?.uri ?: _now.value?.uri
        val applied = applySpeedFor(uri, currentTrack?.contentType)
        _now.value?.let { n ->
            val nowMs = env.nowMs()
            val curPos = if (n.playing && !n.buffering) n.positionMs + ((nowMs - n.atMs) * n.speed).toLong() else n.positionMs
            val clampedPos = if (n.durationMs > 0) curPos.coerceAtMost(n.durationMs) else curPos
            _now.value = n.copy(positionMs = clampedPos, atMs = nowMs, speed = applied)
        }
    }

    fun publishPlayback(p: Playback?, positionMs: Long, playing: Boolean, buffering: Boolean = false) {
        if (p == null) {
            _now.value = null
            return
        }
        val m = p.track.metadata
        _now.value = NativeEngine.Now(
            m.uri, m.name.orEmpty(), p.artists, m.groupName.orEmpty(),
            p.imageUrl, m.duration, playing, positionMs, env.nowMs(), m.contextUri, buffering,
            p.authors, m.groupUri, effectiveSpeed(m.uri, p.track.contentType),
            p.media.bitrate, p.media.codec, p.trackProvider,
        )
    }

    fun publishTrack(
        track: SmTrack?,
        positionMs: Long,
        playing: Boolean,
        buffering: Boolean = false,
        bitrate: Int = 0,
        codec: String = "",
        provider: String? = null,
    ) {
        val m = track?.metadata
        _now.value = if (m == null) null else NativeEngine.Now(
            m.uri, m.name.orEmpty(), m.authors.mapNotNull { it.name }.joinToString(", "), m.groupName.orEmpty(),
            bestImageUrl(m.images),
            m.duration, playing, positionMs, env.nowMs(), m.contextUri, buffering,
            m.authors.mapNotNull { a -> a.name?.let { (a.uri ?: "") to it } }, m.groupUri,
            effectiveSpeed(m.uri, track.contentType), bitrate, codec, provider,
        )
    }

    fun publishPlayerEvent(p: Playback?, current: Playback?, e: PlayerEvent) {
        if (p == null || current !== p || p.decoderFailed) return
        when (e) {
            is PlayerEvent.Error -> {
                p.decoderFailed = true
                publishPlayback(null, 0, false)
            }
            is PlayerEvent.Playing -> publishPlayback(p, e.positionMs, true)
            is PlayerEvent.Paused -> publishPlayback(p, e.positionMs, false)
            is PlayerEvent.Seeked -> publishPlayback(p, e.positionMs, _now.value?.playing == true)
            is PlayerEvent.Buffering -> publishPlayback(p, e.positionMs, false, buffering = true)
            is PlayerEvent.Ended -> publishPlayback(p, e.positionMs, false)
            is PlayerEvent.Loaded, is PlayerEvent.Position -> {}
        }
    }
}
