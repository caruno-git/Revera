// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.DummyExoMediaDrm
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.UnsupportedDrmException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal val MUSIC_AUDIO_ATTRIBUTES: AudioAttributes =
    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

@OptIn(UnstableApi::class)
internal fun buildWidevineMediaDrmProvider(
    forceL3: Boolean,
    privacyMode: Boolean,
    certificateProvider: () -> ByteArray?,
    log: (String) -> Unit,
): ExoMediaDrm.Provider = ExoMediaDrm.Provider { uuid ->
    try {
        FrameworkMediaDrm.newInstance(uuid).also { d ->
            if (forceL3) {
                runCatching { d.setPropertyString("securityLevel", "L3") }
                    .onSuccess { log("widevine: L3 forced") }
                    .onFailure { log("widevine: L3 refused: ${it.message}") }
            }
            if (privacyMode) {
                certificateProvider()?.let { cert ->
                    runCatching { d.setPropertyByteArray("serviceCertificate", cert) }
                        .onSuccess { log("widevine: privacy mode on (${cert.size} B certificate)") }
                        .onFailure { log("widevine: certificate refused by the CDM: ${it.message}") }
                }
            }
        }
    } catch (e: UnsupportedDrmException) {
        log("widevine: unsupported (${e.reason})")
        DummyExoMediaDrm()
    }
}

@OptIn(UnstableApi::class)
internal fun buildCustomAudioSink(
    context: Context,
    audioProcessors: Array<AudioProcessor>,
    enableAudioTrackPlaybackParams: Boolean,
): AudioSink {
    val sink = DefaultAudioSink.Builder(context)
        // Media3 skips custom processors in its float-output pipeline.
        .setEnableFloatOutput(false)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(audioProcessors)
        .build()
    return object : ForwardingAudioSink(sink) {
        override fun supportsFormat(format: Format): Boolean =
            getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatSupport(format: Format): Int =
            if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
            else AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
            AudioOffloadSupport.DEFAULT_UNSUPPORTED
    }
}

/**
 * Owns DRM manager preparation and preloaded [DrmSession] references on the player thread so
 * keep-alive sessions survive item switches and are released safely on the playback looper.
 */
@OptIn(UnstableApi::class)
internal class Media3DrmPreloadStore {
    private var drmHeld = false
    private val preloads = HashMap<String, DrmSession>()

    fun contains(fileId: String): Boolean = preloads.containsKey(fileId)
    fun isEmpty(): Boolean = preloads.isEmpty()

    /** Holds the DRM manager for the player's life (keep-alive sessions survive item switches). */
    suspend fun holdDrm(drm: DefaultDrmSessionManager, exo: ExoPlayer, playbackDispatcher: CoroutineDispatcher) {
        if (drmHeld) return
        drmHeld = true
        withContext(playbackDispatcher) {
            drm.setPlayer(exo.playbackLooper, PlayerId.UNSET)
            drm.prepare()
        }
    }

    suspend fun acquirePreloadSession(
        fileId: String,
        pssh: ByteArray,
        drm: DefaultDrmSessionManager,
        playbackDispatcher: CoroutineDispatcher,
    ): Boolean {
        if (preloads.containsKey(fileId)) return false
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setDrmInitData(DrmInitData(DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, pssh)))
            .build()
        val session = withContext(playbackDispatcher) { drm.acquireSession(null, format) }
        if (session != null) preloads[fileId] = session
        return true
    }

    /** Releases the preload's reference into Media3's keep-alive pool once the player owns the item. */
    fun consumePreload(fileId: String, playbackHandler: Handler) {
        preloads.remove(fileId)?.let { s -> playbackHandler.post { s.release(null) } }
    }

    fun releaseAllPreloads(playbackHandler: Handler) {
        preloads.values.forEach { s -> playbackHandler.post { s.release(null) } }
        preloads.clear()
    }

    fun releaseSyncOnShutdown(playbackLooper: Looper, playbackHandler: Handler, drm: DefaultDrmSessionManager) {
        val toRelease = preloads.values.toList()
        preloads.clear()
        val needDrmRelease = drmHeld
        drmHeld = false
        if (toRelease.isEmpty() && !needDrmRelease) return
        if (Looper.myLooper() == playbackLooper) {
            toRelease.forEach { runCatching { it.release(null) } }
            if (needDrmRelease) runCatching { drm.release() }
        } else {
            val latch = CountDownLatch(1)
            val posted = playbackHandler.post {
                try {
                    toRelease.forEach { runCatching { it.release(null) } }
                    if (needDrmRelease) runCatching { drm.release() }
                } finally {
                    latch.countDown()
                }
            }
            if (posted) runCatching { latch.await(2, TimeUnit.SECONDS) }
        }
    }
}
