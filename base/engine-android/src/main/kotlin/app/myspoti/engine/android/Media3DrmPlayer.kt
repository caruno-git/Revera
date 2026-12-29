// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import app.myspoti.engine.DrmPlayer
import app.myspoti.engine.Http
import app.myspoti.engine.HttpRequest
import app.myspoti.engine.LicenceChannel
import app.myspoti.engine.PlayableMedia
import app.myspoti.engine.PlaybackMetrics
import app.myspoti.engine.PlayerEvent
import app.myspoti.engine.VolumeLevel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The engine's [DrmPlayer] on Media3 ExoPlayer: one Widevine-protected AAC file at a time, read from
 * the CDN through [SegmentDataSource] (the Web Player's range pattern) and FragmentedMp4Extractor
 * (the init chunk's `sidx` makes it seekable), decrypted by the phone's CDM.
 *
 * DRM: one [DefaultDrmSessionManager] in multi-session mode for the player's life. Its
 * [MediaDrmCallback] hands the CDM challenge to the engine's [LicenceChannel] and returns the raw
 * licence (blocking on Media3's DRM request thread, as the seam allows). Init data comes from the
 * file's moov `pssh`, which the extractor attaches to the format. Privacy mode as in the browser
 * (EME setServerCertificate): the application certificate is set on the CDM before its first
 * session, fetched once through the channel (the core caches it too).
 *
 * Preload: the next item's init chunk and first segment are fetched into memory, and a DRM session
 * is acquired with the moov's own `pssh` box (not the seektable's: the moov one carries an extra
 * field 1, algorithm AES-CTR, so the bytes differ and Media3 would not match them). When the item
 * is loaded, the manager finds that session by equal init data and reuses it: no licence round
 * trip, no CDN round trip for the first 10 s.
 *
 * Every call is posted, in order, to the player's own looper (a background thread unless one is
 * given), so the engine may call from any coroutine. Events go to the listener from that thread.
 */
@OptIn(UnstableApi::class)
class Media3DrmPlayer(
    context: Context,
    private val http: Http,
    /** Where the player's steps go. */
    private val log: (String) -> Unit = {},
    /** Sets the application certificate on the CDM, as the browser's EME did. */
    private val privacyMode: Boolean = true,
    /** Asks MediaDrm for L3 even on an L1 phone: a diagnostic for licences refused on L1. */
    private val forceL3: Boolean = false,
    looper: Looper? = null,
    /** The phone app's call-scoped policy. Read on the player thread; Wear keeps normal focus. */
    private val relaxAudioFocus: () -> Boolean = { false },
    /** Optional stages for decoded PCM. Each player owns its processor state. */
    private val audioProcessors: Array<AudioProcessor> = emptyArray(),
    private val volumeLevel: () -> VolumeLevel? = { null },
) : DrmPlayer {
    /**
     * The player paused itself (audio focus lost for good, headphones unplugged): the caller should
     * send a pause command so Spotify's state follows. Called on the player's thread.
     */
    var onPlayerPause: ((reason: String) -> Unit)? = null
    /** The caller wants sound (a load that plays, a resume): only then is a pause of the player's own told, and once. */
    @Volatile private var wantsPlay = false

    private val app = context.applicationContext
    private val thread = if (looper == null) {
        HandlerThread("engine-player", Process.THREAD_PRIORITY_MORE_FAVORABLE).apply { start() }
    } else {
        null
    }
    private val handler = Handler(looper ?: checkNotNull(thread) { "looper or thread required" }.looper)
    private val appDispatcher = handler.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Calls in the order the engine made them; a load may first wait for the certificate. */
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    @Volatile private var listener: (PlayerEvent) -> Unit = {}
    @Volatile private var licence: LicenceChannel? = null
    @Volatile private var certificate: ByteArray? = null
    private val items = ConcurrentHashMap<String, CdnItem>()
    private val drmStore = Media3DrmPreloadStore()

    // Player-thread state.
    private lateinit var exo: ExoPlayer
    private lateinit var playbackHandler: Handler
    private lateinit var playbackDispatcher: CoroutineDispatcher
    private lateinit var drm: DefaultDrmSessionManager
    private lateinit var sources: ProgressiveMediaSource.Factory
    @Volatile private var current: CdnItem? = null
    private var volume = 1f
    private var lastAppliedVolume = 1f
    private var playbackSpeed = 1f
    private var muted = false
    private var lastManagedAudioFocus = false
    private var released = false
    private val releaseRequested = AtomicBoolean(false)
    private val managesAudioFocus: Boolean get() = !muted && !relaxAudioFocus()
    /** The audio renderer, decoding or silent (see [MirrorAudioRenderer]); set when the player is built. */
    private var audioRenderer: MirrorAudioRenderer? = null

    /**
     * Loads asked for and not yet given to the player (a load waits for the certificate and the
     * player's thread): meanwhile the song going out still plays and reports, and its positions
     * were taken for the new song's (log seen: a song finalized at 3:22 a second after it was
     * loaded, the old song's place). Only an error goes out then.
     */
    private val loadsPending = AtomicInteger(0)

    private val tracker = Media3PlaybackTracker(
        handler = handler,
        exoProvider = { exo },
        currentItem = { current },
        hasPendingLoads = { loadsPending.get() != 0 },
        wantsPlay = { wantsPlay },
        clearWantsPlay = { wantsPlay = false },
        onPlayerPause = { onPlayerPause },
        emit = ::emit,
        log = log,
    )

    init {
        handler.post { build() }
        scope.launch { for (c in commands) runCatching { c() }.onFailure { log("player: ${it.message}") } }
    }

    private fun build() {
        val provider = buildWidevineMediaDrmProvider(forceL3, privacyMode, { certificate }, log)
        drm = DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, provider)
            .setMultiSession(true)
            .build(LicenceCallback())
        sources = ProgressiveMediaSource.Factory(
            SegmentDataSource.Factory { items[it.toString()] },
            ExtractorsFactory { arrayOf(FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED, 0)) },
        )
            .setDrmSessionManagerProvider(DrmSessionManagerProvider { drm })
            // About one segment (165 KB) between load-control checks instead of 1 MiB, so the CDN
            // sees one range at a time as from the Web Player rather than six back to back.
            .setContinueLoadingCheckIntervalBytes(128 * 1024)
        lastManagedAudioFocus = managesAudioFocus
        exo = ExoPlayer.Builder(app, Renderers())
            .setLooper(handler.looper)
            .setAudioAttributes(MUSIC_AUDIO_ATTRIBUTES, lastManagedAudioFocus)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Start playback after 250 ms buffered (down from 1000 ms) while keeping the 15-25 s steady-state window.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 25_000, 250, 500).build())
            .build()
        playbackHandler = Handler(exo.playbackLooper)
        playbackDispatcher = playbackHandler.asCoroutineDispatcher()
        exo.addListener(tracker)
    }

    /** Media3's renderers, the audio one wrapped so a muted mirror is played without being decoded. */
    private inner class Renderers : DefaultRenderersFactory(app) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink? {
            if (audioProcessors.isEmpty()) return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
            return buildCustomAudioSink(context, audioProcessors, enableAudioTrackPlaybackParams)
        }

        override fun buildAudioRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<Renderer>,
        ) {
            val built = ArrayList<Renderer>()
            super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, built)
            built.mapTo(out) { r -> if (r is MediaCodecAudioRenderer) MirrorAudioRenderer(r).also { audioRenderer = it } else r }
        }
    }

    private suspend fun ensureCertificate(channel: LicenceChannel) {
        if (!privacyMode || certificate != null) return
        runCatching { certificate = channel.serviceCertificate() }
            .onFailure { log("widevine: application certificate unavailable, privacy mode off: ${it.message}") }
    }

    private fun enqueue(block: suspend () -> Unit) {
        if (!releaseRequested.get()) commands.trySend(block)
    }

    private fun onPlayer(block: () -> Unit) = enqueue { withContext(appDispatcher) { block() } }
    private fun emit(e: PlayerEvent) { if (e is PlayerEvent.Error || loadsPending.get() == 0) listener(e) }

    override fun setListener(listener: (PlayerEvent) -> Unit) { this.listener = listener }

    override fun load(media: PlayableMedia, positionMs: Long, playWhenReady: Boolean, licence: LicenceChannel) {
        if (releaseRequested.get()) return
        loadsPending.incrementAndGet()
        val accepted = commands.trySend {
            var installed = false
            try {
                loadNow(media, positionMs, playWhenReady, licence)
                installed = true
            } finally {
                // A cached item may reach READY before loadNow returns. Do not mark a suppressed
                // event as sent; sample the current item once the final pending load has drained.
                if (loadsPending.decrementAndGet() == 0 && installed && !releaseRequested.get()) {
                    withContext(appDispatcher) { tracker.samplePlaybackState() }
                }
            }
        }
        if (accepted.isFailure) loadsPending.decrementAndGet()
    }

    private suspend fun loadNow(media: PlayableMedia, positionMs: Long, playWhenReady: Boolean, licence: LicenceChannel) {
        this.licence = licence
        val item = items.getOrPut(uriOf(media)) { CdnItem(media, http, log) }
        // For a cold item, let the data source own the startup request. Starting a competing
        // prefetch here can leave the loader stuck on a redundant request for the same bytes.
        ensureCertificate(licence)
        withContext(appDispatcher) {
            drmStore.holdDrm(drm, exo, playbackDispatcher)
            val preloaded = drmStore.contains(media.fileId)
            val keepUri = item.uri.toString()
            if (drmStore.isEmpty()) {
                items.keys.removeIf { it != keepUri }
            } else {
                items.entries.removeIf { (uri, cdnItem) -> uri != keepUri && !drmStore.contains(cdnItem.media.fileId) }
            }
            current = item
            val mediaId = tracker.beginLoad(item, System.currentTimeMillis())
            exo.setMediaSource(sources.createMediaSource(MediaItem.Builder().setUri(item.uri).setMediaId(mediaId).build()), positionMs)
            exo.setPlaybackSpeed(playbackSpeed)
            applyVolume()
            wantsPlay = playWhenReady
            exo.playWhenReady = playWhenReady
            exo.prepare()
            log("load ${media.trackUri} @$positionMs play=$playWhenReady${if (preloaded) " (preloaded: session and first segment ready)" else ""}")
            // The player acquires its own reference to the same session; the preload's is released
            // into the manager's keep-alive (5 min), which the held prepare() keeps across switches.
            drmStore.consumePreload(media.fileId, playbackHandler)
        }
    }

    override fun preload(media: PlayableMedia, licence: LicenceChannel) {
        this.licence = licence
        scope.launch {
            val item = items.getOrPut(uriOf(media)) { CdnItem(media, http, log) }
            val job = item.prefetchJob?.takeIf { it.isActive } ?: async { item.prefetch() }.also { item.prefetchJob = it }
            ensureCertificate(licence)
            runCatching { job.await() }.onFailure { log("preload ${media.trackUri}: CDN failed: ${it.message}") }
            val pssh = item.widevinePsshFromPrefix() ?: media.widevinePssh
            if (pssh == null) return@launch log("preload ${media.trackUri}: no pssh, licence at load")
            withContext(appDispatcher) {
                drmStore.holdDrm(drm, exo, playbackDispatcher)
                if (drmStore.acquirePreloadSession(media.fileId, pssh, drm, playbackDispatcher)) {
                    log("preload ${media.trackUri}: first segment in memory, licence requested")
                }
            }
        }
    }

    override fun pause() = onPlayer {
        wantsPlay = false
        // Already paused (by itself, or before the engine's command came back): confirm it.
        if (!exo.playWhenReady) tracker.markPausedConfirmed() else exo.pause()
    }

    override fun resume() = onPlayer {
        wantsPlay = true
        if (exo.isPlaying) tracker.markPlayingConfirmed() else exo.play()
    }

    override fun seekTo(positionMs: Long) = onPlayer {
        tracker.markSeekStarted(System.currentTimeMillis())
        exo.seekTo(positionMs)
    }

    override fun stop() = onPlayer {
        current = null
        tracker.clearOnStop()
        exo.stop()
        exo.clearMediaItems()
        drmStore.releaseAllPreloads(playbackHandler)
        items.clear()
    }

    override fun setVolume(volume: Int) = onPlayer {
        this.volume = volume.coerceIn(0, 65535) / 65535f
        applyVolume()
    }

    private fun applyVolume() {
        val multiplier = volumeLevel()?.multiplier(current?.media?.gainDb) ?: 1.0
        val target = if (muted) 0f else (volume * multiplier).toFloat()
        if (target != lastAppliedVolume) {
            lastAppliedVolume = target
            exo.volume = target
        }
    }

    fun refreshVolumeNormalization() {
        handler.post { if (!released && ::exo.isInitialized) applyVolume() }
    }

    override fun setSpeed(speed: Double) = onPlayer {
        this.playbackSpeed = speed.toFloat().coerceIn(0.5f, 3.5f)
        exo.setPlaybackSpeed(this.playbackSpeed)
    }

    /**
     * Muted (a listen mirror: another player is heard): silent, without the audio focus, and an
     * unplugged headset does not pause it (the heard player decides). It still fetches the song,
     * asks its licence and plays it through at its pace, but decrypts and decodes nothing (see
     * [MirrorAudioRenderer]): that was about a sixth of a core for every song the app played itself.
     */
    override fun setMuted(muted: Boolean) = onPlayer {
        if (this.muted == muted) return@onPlayer
        this.muted = muted
        applyAudioFocus()
        exo.setHandleAudioBecomingNoisy(!muted)
        applyVolume()
        audioRenderer?.let { exo.createMessage(it).setType(MirrorAudioRenderer.MSG_SET_SILENT).setPayload(muted).send() }
        log("player: ${if (muted) "silent (mirror, not decoded)" else "decoded and heard"}")
    }

    private fun applyAudioFocus() {
        val handleFocus = managesAudioFocus
        if (handleFocus == lastManagedAudioFocus) return
        lastManagedAudioFocus = handleFocus
        exo.setAudioAttributes(MUSIC_AUDIO_ATTRIBUTES, handleFocus)
    }

    /** Focus updates shouldn't wait behind a load's network/DRM work. Read the latest policy here. */
    fun refreshAudioFocus() {
        handler.post { if (!released && ::exo.isInitialized) applyAudioFocus() }
    }

    override fun metrics(): PlaybackMetrics = tracker.metrics(current)

    /** Frees the player and its thread; the object is unusable afterwards. */
    fun release() {
        if (!releaseRequested.compareAndSet(false, true)) return
        // A load can be waiting for network/DRM work. Releasing behind it in commands left the
        // old decoder, focus and thread alive while the replacement player was already starting.
        wantsPlay = false
        listener = {}
        onPlayerPause = null
        commands.cancel()
        scope.cancel()
        handler.post {
            try {
                tracker.stopTicker()
                if (::exo.isInitialized) {
                    drmStore.releaseSyncOnShutdown(exo.playbackLooper, playbackHandler, drm)
                    released = true
                    exo.release()
                } else {
                    released = true
                }
                items.clear()
                log("player: released")
            } finally {
                thread?.quitSafely()
            }
        }
    }

    private fun uriOf(media: PlayableMedia) = "myspoti-cdn://audio/${media.fileId}"

    /** Media3's DRM requests, run on its DRM request thread: blocking there is what it expects. */
    private inner class LicenceCallback : MediaDrmCallback {
        override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): ByteArray {
            val channel = licence ?: throw failure("no licence channel", null)
            val t0 = System.currentTimeMillis()
            return try {
                runBlocking { channel.licence(request.data) }.also {
                    log("licence: challenge ${request.data.size} B -> licence ${it.size} B in ${System.currentTimeMillis() - t0} ms")
                }
            } catch (e: Exception) {
                log("licence refused after ${System.currentTimeMillis() - t0} ms: ${e.message}")
                throw failure("licence", e)
            }
        }

        /** Device provisioning goes to Google's server named by the CDM, as Media3's HttpMediaDrmCallback does it. */
        override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): ByteArray {
            val url = request.defaultUrl + "&signedRequest=" + String(request.data, Charsets.UTF_8)
            log("widevine: provisioning the device")
            return try {
                val r = runBlocking { http.request(HttpRequest("POST", url, emptyMap())) }
                if (r.status !in 200..299) throw IOException("HTTP ${r.status}")
                r.body
            } catch (e: Exception) {
                log("widevine: provisioning failed: ${e.message}")
                throw failure("provisioning", e)
            }
        }

        private fun failure(what: String, cause: Throwable?) =
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0, cause ?: IOException(what))
    }
}
