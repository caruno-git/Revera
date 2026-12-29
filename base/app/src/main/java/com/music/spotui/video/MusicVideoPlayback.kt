package com.music.spotui.video

import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.VideoStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages the ExoPlayer instance, resolved MediaSource cache, stream warming/startup,
 * and video-mapped playback timeline for music videos.
 */
internal class MusicVideoPlayback(
    private val appProvider: () -> Context,
    private val scope: CoroutineScope,
    private val host: Host,
) {
    internal interface Host {
        val state: MutableState<MusicVideoController.State>
        val on: MutableState<Boolean>
        val aspect: MutableFloatState
        val clipSound: MutableState<Boolean>
        fun isAppVisible(): Boolean
        fun currentTrackId(): String
        fun surfaceCount(): Int
        fun onEnsureRefinement(ready: MusicVideoController.State.Ready)
        fun onPlaybackStopped()
    }

    private data class VideoSource(
        val source: MediaSource,
        val durationMs: Long,
        val at: Long,
        val maxHeight: Int,
        val audio: MediaSource? = null,
    )

    // Observable: a surface composed before the player exists attaches when it appears.
    private val playerState = mutableStateOf<ExoPlayer?>(null)
    val player: ExoPlayer? get() = playerState.value

    private val sources = ConcurrentHashMap<String, VideoSource>()
    private val resolving = Collections.synchronizedSet(HashSet<String>())

    // Callbacks waiting for a stream being resolved: a second request for the same
    // URL (warm-up, then "play it" on a track change) must not be dropped.
    private val waiting = HashMap<String, MutableList<() -> Unit>>()
    private val hwDecoders = HashMap<String, Boolean>()

    private var firstFrameListener: Player.Listener? = null
    private var errorRetryUsedFor: String? = null

    @Volatile private var warmedFor: String? = null
    @Volatile var videoDurationMs = 0L
        private set

    private val syncLoop = MusicVideoSyncLoop(
        scope = scope,
        host = object : MusicVideoSyncLoop.Host {
            override val state = host.state
            override val on = host.on
            override val clipSound = host.clipSound
            override fun isAppVisible(): Boolean = host.isAppVisible()
            override fun currentTrackId(): String = host.currentTrackId()
            override fun surfaceCount(): Int = host.surfaceCount()
            override fun isWarmedWithSound(): Boolean = warmedFor?.endsWith(SOUND_KEY) == true
            override fun currentPlayer(): ExoPlayer? = player
            override fun onVideoDurationObserved(durationMs: Long) {
                videoDurationMs = durationMs
            }
        },
    )

    fun isSyncActive(): Boolean = syncLoop.isRunning()

    fun cancelSync() = syncLoop.cancel()

    fun hush(enabled: Boolean) = syncLoop.hush(enabled)

    fun resetErrorRetry() {
        errorRetryUsedFor = null
    }

    fun invalidateWarm() {
        warmedFor = null
    }

    fun clearSources() {
        sources.clear()
    }

    fun stopPlayerMedia() {
        player?.stop()
    }

    fun resetForTrackChange() {
        warmedFor = null
        clearFirstFrameListener()
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
    }

    fun stop() {
        syncLoop.cancel()
        clearFirstFrameListener()
        syncLoop.hush(false)
        player?.let { it.playWhenReady = false }
        // Keep the buffered source: switching back on is instant.
    }

    fun releasePlayer() {
        clearFirstFrameListener()
        val existing = playerState.value ?: return
        playerState.value = null
        warmedFor = null
        existing.clearVideoSurface()
        existing.release()
    }

    private fun freshSource(url: String): VideoSource? =
        sources[url]?.takeIf {
            SystemClock.elapsedRealtime() - it.at < SOURCE_TTL_MS &&
                it.maxHeight == EnergySettings.state.value.policy.videoMaxHeight
        }

    private fun cacheSource(url: String, vs: VideoSource) =
        sources.putBounded(url, vs, SystemClock.elapsedRealtime(), SOURCE_TTL_MS, MAX_SOURCES) { it.at }

    private fun clearFirstFrameListener() {
        val listener = firstFrameListener ?: return
        firstFrameListener = null
        player?.removeListener(listener)
    }

    /** Resolve the playable stream of [url] in the background (no-op when cached). */
    fun preloadStream(url: String, fresh: Boolean = false, then: (() -> Unit)? = null) {
        if (!fresh && freshSource(url) != null) {
            then?.invoke()
            return
        }
        then?.let { waiting.getOrPut(url) { mutableListOf() }.add(it) }
        if (!resolving.add(url)) return
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            var vs: VideoSource? = null
            try {
                vs = withContext(Dispatchers.IO) {
                    try {
                        buildSource(url, fresh)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "video stream failed: ${e.message}")
                        null
                    }
                }
            } finally {
                resolving.remove(url)
                val callbacks = waiting.remove(url).orEmpty()
                val resolved = vs
                if (resolved != null) {
                    cacheSource(url, resolved)
                    Log.i(TAG, "stream ready in ${SystemClock.elapsedRealtime() - t0} ms")
                    callbacks.forEach { it() }
                }
            }
        }
    }

    /**
     * The Now Playing screen shows a track with a known video: resolve and buffer it
     * now (paused, muted, at the mapped time) so switching is immediate.
     */
    fun warm(ready: MusicVideoController.State.Ready) {
        if (SongPlayer.activeDevice.value != null || !EnergySettings.state.value.policy.allowBackgroundLookups) return
        preloadStream(ready.videoUrl) {
            if (
                !host.isAppVisible() ||
                !EnergySettings.state.value.policy.allowBackgroundLookups ||
                SongPlayer.activeDevice.value != null ||
                warmedFor == ready.videoUrl ||
                host.on.value ||
                ready.trackId != host.currentTrackId()
            ) {
                return@preloadStream
            }
            val vs = freshSource(ready.videoUrl) ?: return@preloadStream
            val p = ensurePlayer()
            p.setMediaSource(vs.source)
            p.prepare()
            p.seekTo(ready.map.toVideo(SongPlayer.getCurrentPosition() + 400 - syncLoop.outputLagMs()))
            p.playWhenReady = false
            warmedFor = ready.videoUrl
            videoDurationMs = vs.durationMs
        }
    }

    fun start(ready: MusicVideoController.State.Ready) {
        if (!host.isAppVisible() || !host.on.value || ready.trackId != host.currentTrackId() || SongPlayer.activeDevice.value != null) {
            return
        }
        val t0 = SystemClock.elapsedRealtime()
        val vs = freshSource(ready.videoUrl)
        if (vs == null) {
            preloadStream(ready.videoUrl) {
                if (host.on.value && ready.trackId == host.currentTrackId()) start(ready)
            }
            return
        }
        val p = ensurePlayer()
        val audioSource = if (host.clipSound.value) vs.audio else null
        val key = ready.videoUrl + if (audioSource != null) SOUND_KEY else ""
        if (warmedFor != key || p.playbackState == Player.STATE_IDLE) {
            val mediaSource = if (audioSource != null) {
                MergingMediaSource(true, vs.source, audioSource)
            } else {
                vs.source
            }
            p.setMediaSource(mediaSource)
            p.prepare()
            warmedFor = key
        }
        videoDurationMs = vs.durationMs
        p.seekTo(ready.map.toVideo((SongPlayer.getCurrentPosition() - syncLoop.outputLagMs()).coerceAtLeast(0)))
        p.playWhenReady = SongPlayer.isPlaying() && !SongPlayer.isBuffering
        clearFirstFrameListener()
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                Log.i(TAG, "first frame ${SystemClock.elapsedRealtime() - t0} ms after the switch")
                if (firstFrameListener === this) firstFrameListener = null
                p.removeListener(this)
            }
        }
        firstFrameListener = listener
        p.addListener(listener)
        syncLoop.start(p, ready.map)
        host.onEnsureRefinement(ready)
    }

    // ── Timeline shown while the video is on: the clip's time and length ──

    private fun activeMap(): AudioAlign.TimeMap? =
        if (host.on.value && SongPlayer.activeDevice.value == null) {
            (host.state.value as? MusicVideoController.State.Ready)?.map
        } else {
            null
        }

    fun position(): Long {
        val song = SongPlayer.getCurrentPosition()
        val map = activeMap() ?: return song
        val dur = videoDurationMs
        return map.toVideo(song).coerceIn(0, if (dur > 0) dur else Long.MAX_VALUE)
    }

    fun duration(): Long =
        if (activeMap() != null && videoDurationMs > 0) videoDurationMs else SongPlayer.getDuration()

    fun seekTo(ms: Long) {
        val map = activeMap()
        SongPlayer.seekTo(if (map == null) ms else map.toSong(ms).coerceIn(0, SongPlayer.getDuration()))
        // Move the clip now (not at the next sync tick), to the nearest keyframe:
        // decoding starts sooner; the sync loop absorbs the few ms of difference.
        if (map != null) {
            player?.let { p ->
                p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                p.seekTo(ms)
            }
        }
    }

    private fun ensurePlayer(): ExoPlayer = player ?: ExoPlayer.Builder(appProvider())
        .setLoadControl(
            DefaultLoadControl.Builder()
                // Start fast: half a second of video is enough to show frames.
                .setBufferDurationsMs(4_000, 20_000, 400, 1_000)
                .setBackBuffer(5_000, true)
                .build(),
        )
        .build()
        .also { np ->
            playerState.value = np
            np.volume = 0f
            np.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        host.aspect.floatValue = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    // Expired / refused URL (403): drop it and resolve again once.
                    Log.w(TAG, "playback error: ${error.message}")
                    val st = host.state.value as? MusicVideoController.State.Ready ?: return
                    sources.remove(st.videoUrl)
                    warmedFor = null
                    if (!host.on.value || errorRetryUsedFor == st.trackId) {
                        host.onPlaybackStopped()
                        host.on.value = false
                        return
                    }
                    errorRetryUsedFor = st.trackId
                    preloadStream(st.videoUrl, fresh = true) {
                        if (host.on.value && st.trackId == host.currentTrackId()) start(st)
                    }
                }
            })
        }

    /** Whether the phone has a hardware decoder for [mime] (software VP9 at 1080p drops frames). */
    private fun hardwareDecodes(mime: String): Boolean = synchronized(hwDecoders) {
        hwDecoders.getOrPut(mime) {
            if (Build.VERSION.SDK_INT < 29) return@getOrPut false
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                    !info.isEncoder && info.isHardwareAccelerated &&
                        info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                }
            }.getOrDefault(false)
        }
    }

    private fun createMediaSource(streamUrl: String, itagItem: ItagItem?, durationSec: Long): MediaSource {
        val headers = streamHeaders(streamUrl)
        val http = DefaultHttpDataSource.Factory()
            .apply { headers["User-Agent"]?.let { setUserAgent(it) } }
            .setDefaultRequestProperties(headers - "User-Agent")
            .setAllowCrossProtocolRedirects(true)
        return if (itagItem != null) {
            // As NewPipe: a DASH manifest over the progressive stream (ranged requests).
            val mpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(streamUrl, itagItem, durationSec)
            val manifest = mpd.byteInputStream().use { DashManifestParser().parse(Uri.parse(streamUrl), it) }
            DashMediaSource.Factory(http).createMediaSource(manifest, MediaItem.fromUri(streamUrl))
        } else {
            ProgressiveMediaSource.Factory(http).createMediaSource(MediaItem.fromUri(streamUrl))
        }
    }

    private fun buildSource(url: String, fresh: Boolean = false): VideoSource {
        val t0 = SystemClock.elapsedRealtime()
        val info = YouTubeSource.info(url, fresh = fresh)
        Log.i(TAG, "stream info in ${SystemClock.elapsedRealtime() - t0} ms")
        val maxHeight = EnergySettings.state.value.policy.videoMaxHeight
        val allStreams = info.videoOnlyStreams.filter { it.height in 1..1080 }
        val streams = allStreams.filter { it.height <= maxHeight }.ifEmpty {
            val lowestHeight = allStreams.minOfOrNull { it.height }
            allStreams.filter { it.height == lowestHeight }
        }
        // The sharpest picture the network allows (reported: "rather mediocre" at 720p H.264):
        // 1080p on Wi-Fi, 720p on mobile data, the saver cap below both. At a height, VP9 when the
        // phone decodes it in hardware (sharper than H.264 at the same size), else H.264.
        val preferredHeight = minOf(if (DataSaver.metered) 720 else 1080, maxHeight)
        val fits = streams.filter { it.height <= preferredHeight }.ifEmpty {
            val lowestFit = streams.minOfOrNull { it.height }
            streams.filter { it.height == lowestFit }
        }
        val vp9 = hardwareDecodes("video/x-vnd.on2.vp9")
        fun rank(st: VideoStream): Int {
            val codec = st.codec.orEmpty()
            return when {
                codec.startsWith("avc") && st.format == MediaFormat.MPEG_4 -> 1
                vp9 && (codec == "vp9" || codec.startsWith("vp09.00")) && st.format == MediaFormat.WEBM -> 2
                else -> 0
            }
        }
        val video = fits.filter { rank(it) > 0 }.maxWithOrNull(compareBy({ it.height }, { rank(it) }))
            ?: fits.maxByOrNull { it.height }
            ?: error("no video stream")
        Log.i(TAG, "video ${video.height}p ${video.codec}")
        val source = createMediaSource(video.content, video.itagItem, info.duration)
        // The clip's soundtrack, for "clip sound" only (nothing is fetched until it is played).
        val chosenAudio = info.audioStreams.filter { it.format == MediaFormat.M4A }.ifEmpty { info.audioStreams }
            .let { list ->
                list.filter { it.averageBitrate in 1..160 }.maxByOrNull { it.averageBitrate }
                    ?: list.minByOrNull { it.averageBitrate }
            }
        val audio = chosenAudio?.let { st ->
            runCatching { createMediaSource(st.content, st.itagItem, info.duration) }.getOrNull()
        }
        return VideoSource(source, info.duration * 1000, SystemClock.elapsedRealtime(), maxHeight, audio)
    }

    companion object {
        private const val TAG = "MusicVideo"
        private const val MAX_SOURCES = 16
        private const val SOURCE_TTL_MS = 4 * 3_600_000L
        private const val SOUND_KEY = "#sound"

        /** Headers googlevideo expects for the client the URL was made for (else 403). */
        fun streamHeaders(url: String): Map<String, String> {
            val loc = Localization.DEFAULT
            return when {
                YoutubeParsingHelper.isAndroidStreamingUrl(url) ->
                    mapOf("User-Agent" to YoutubeParsingHelper.getAndroidUserAgent(loc))
                YoutubeParsingHelper.isIosStreamingUrl(url) ->
                    mapOf("User-Agent" to YoutubeParsingHelper.getIosUserAgent(loc))
                YoutubeParsingHelper.isVisionOsStreamingUrl(url) ->
                    mapOf("User-Agent" to YoutubeParsingHelper.getVisionOsUserAgent(loc))
                // Web client URLs: plain requests (a browser User-Agent gets empty answers).
                else -> emptyMap()
            }
        }
    }
}
