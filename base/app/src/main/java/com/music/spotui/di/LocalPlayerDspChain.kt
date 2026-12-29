package com.music.spotui.di

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import com.music.spotui.automix.AutoMix
import com.music.spotui.automix.SegueProcessor
import com.music.spotui.automix.SegueSink
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.data.preferences.EqualizerPref
import java.util.WeakHashMap

/**
 * Half a second of decoded audio ahead in the AudioTrack (Media3 defaults to a quarter second).
 * Screen-off execution runs on slower cores and wakes late; with EQ, spatial, reverb, or AutoMix
 * active (no offload), a quarter second underruns. Latency is non-critical for music playback.
 */
@OptIn(UnstableApi::class)
private val LOCAL_PCM_BUFFER = DefaultAudioTrackBufferSizeProvider.Builder()
    .setMinPcmBufferDurationUs(500_000)
    .setMaxPcmBufferDurationUs(1_000_000)
    .build()

/**
 * Default renderers with segue, equalizer, spatial, and stereo reverb stages ahead of Media3's
 * silence skipping and Sonic speed/pitch stage. Subclassed by [LocalPlayerDeckRenderers] to keep
 * AudioTrack PlaybackParams enabled for click-free AutoMix speed ramps.
 */
@OptIn(UnstableApi::class)
internal open class LocalPlayerAudioRenderers(
    private val onSegueStage: (SegueProcessor) -> Unit,
) : DefaultRenderersFactory(Graph.app) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val builder = DefaultAudioSink.Builder(context)
            // Media3's float-output path bypasses custom audio processors.
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioTrackBufferSizeProvider(LOCAL_PCM_BUFFER)
        val stage = SegueProcessor()
        val reverb = ReverbProcessor()
        onSegueStage(stage)
        return SegueSink(
            builder.setAudioProcessors(arrayOf(stage, EqualizerProcessor(), SpatialProcessor(), reverb)).build(),
            stage,
            reverb,
        )
    }
}

/**
 * AutoMix deck renderers: speed is applied through AudioTrack PlaybackParams (in-place and
 * click-free) rather than Sonic, which drains and restarts on every nudge.
 */
@OptIn(UnstableApi::class)
internal class LocalPlayerDeckRenderers(
    onSegueStage: (SegueProcessor) -> Unit,
) : LocalPlayerAudioRenderers(onSegueStage) {
    init {
        setEnableAudioTrackPlaybackParams(true)
    }
}

/**
 * Audio processing chain, volume/ReplayGain normalization, audio focus, playback rate/pitch,
 * and DSP offload coordinator for [LocalPlayer].
 */
internal class LocalPlayerDspChain(
    private val mainHandler: Handler,
    private val currentTrack: () -> LocalTrack?,
    private val mainPlayer: () -> ExoPlayer?,
    private val activePlayers: () -> List<ExoPlayer>,
    private val onApplyPlayback: () -> Unit,
    private val log: (String) -> Unit,
) {
    private class DeckVolume(
        var mix: Float = 1f,
        var trackGainDb: Double? = null,
        var normalization: Float = 1f,
    )

    val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    @OptIn(UnstableApi::class)
    val deckRenderers: LocalPlayerDeckRenderers by lazy { LocalPlayerDeckRenderers(::recordSegueStage) }

    /**
     * When an extension mirrors playback in the hidden Web Player, that page also requests audio
     * focus. While the mirror is active, this player yields automatic focus loss so mirroring does
     * not pause local playback.
     */
    @Volatile
    private var mirrorActive = false

    val managesAudioFocus: Boolean
        get() = !mirrorActive && !SongPlayer.relaxCallFocus

    @OptIn(UnstableApi::class)
    private val segueStages = WeakHashMap<ExoPlayer, SegueProcessor>()

    @OptIn(UnstableApi::class)
    private var lastSegueStage: SegueProcessor? = null

    private val deckVolumes = WeakHashMap<ExoPlayer, DeckVolume>()

    @Volatile
    private var episodeSpeed: Float? = null

    fun setMirrorFocus(on: Boolean) {
        mirrorActive = on
        mainHandler.post { refreshAudioFocus() }
    }

    fun refreshAudioFocus() {
        mainPlayer()?.setAudioAttributes(audioAttributes, managesAudioFocus)
    }

    @OptIn(UnstableApi::class)
    fun clearPendingSegueStage() {
        lastSegueStage = null
    }

    @OptIn(UnstableApi::class)
    fun recordSegueStage(stage: SegueProcessor) {
        lastSegueStage = stage
    }

    @OptIn(UnstableApi::class)
    fun bindLastSegueStage(player: ExoPlayer) {
        val stage = lastSegueStage ?: return
        lastSegueStage = null
        segueStages[player] = stage
    }

    @OptIn(UnstableApi::class)
    fun segueStageOf(player: ExoPlayer): SegueProcessor? = segueStages[player]

    /** Fades work in their original gain scale; loudness normalization is applied once at output. */
    fun mixVolumeOf(player: ExoPlayer): Float = deckVolumes.getOrPut(player) { DeckVolume() }.mix

    fun setMixVolume(player: ExoPlayer, value: Float) {
        val state = deckVolumes.getOrPut(player) { DeckVolume() }
        state.mix = value
        player.volume = value * state.normalization
    }

    fun attachVolumeState(player: ExoPlayer) {
        val state = DeckVolume()
        deckVolumes[player] = state
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (!events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) return
                val audio = p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                val format = audio?.let { group ->
                    (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat)
                }
                state.trackGainDb = localTrackGainDb(format?.metadata)
                updateVolumeNormalization(player)
            }
        })
    }

    fun updateVolumeNormalization(player: ExoPlayer) {
        val state = deckVolumes.getOrPut(player) { DeckVolume() }
        state.normalization = NativeAudio.normalizationLevel?.multiplier(state.trackGainDb)?.toFloat() ?: 1f
        player.volume = state.mix * state.normalization
    }

    fun refreshVolumeNormalization() {
        mainHandler.post {
            activePlayers().forEach(::updateVolumeNormalization)
        }
    }

    fun setEpisodeSpeed(value: Float?) {
        episodeSpeed = value?.coerceIn(0.5f, 3.5f)
        mainHandler.post { onApplyPlayback() }
    }

    fun rate(track: LocalTrack? = currentTrack()): Float {
        val ep = episodeSpeed
        return if (track?.speech == true && ep != null) ep else EqualizerPref.speed
    }

    fun pitch(speed: Float = rate(), track: LocalTrack? = currentTrack()): Float =
        PlaybackPitch.effective(
            speed = speed,
            pitch = EqualizerPref.pitch,
            linkPitchToSpeed = EqualizerPref.linkPitchToSpeed,
            isSpeech = track?.speech == true,
            episodeSpeed = episodeSpeed,
        )

    /**
     * AutoMix speed parameters keeping pitch steady. Resampling on small speed nudges would make
     * pitch slide audibly during beat-lock corrections and tempo restoration.
     */
    fun mixParameters(speed: Float): PlaybackParameters = PlaybackParameters(speed, pitch())

    @OptIn(UnstableApi::class)
    fun tune(player: ExoPlayer, track: LocalTrack? = currentTrack()) {
        val spd = rate(track)
        val pit = pitch(spd, track)
        val cur = player.playbackParameters
        if (cur.speed != spd || cur.pitch != pit) {
            player.playbackParameters = PlaybackParameters(spd, pit)
        }
        if (player.skipSilenceEnabled != EqualizerPref.skipSilence) {
            player.skipSilenceEnabled = EqualizerPref.skipSilence
        }
        offload(player, track)
    }

    /**
     * Allows hardware audio DSP offload when no custom processor needs to modify PCM samples.
     * Media3 bypasses audio processors in offload mode, so offload is only enabled when EQ is off
     * or flat, spatial width is neutral, reverb is off, AutoMix and crossfade are off, speed and
     * pitch are 1x, and silence skipping is off.
     */
    @OptIn(UnstableApi::class)
    fun offload(player: ExoPlayer, track: LocalTrack? = currentTrack(), trackBoundary: Boolean = false) {
        val spd = rate(track)
        val allowed = LocalOffload.allowed(
            eqFlat = Equalizer.current?.flat ?: true,
            spatialWidth = Spatial.current,
            autoMix = AutoMix.on,
            crossfadeSeconds = CrossfadePref.seconds,
            speed = spd,
            skipSilence = EqualizerPref.skipSilence,
            pitch = pitch(spd, track),
            reverbEnabled = Reverb.current?.active == true,
        )
        val enabledMode = AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        val currentMode = player.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode
        val on = LocalOffload.enabledForTrack(allowed, currentMode == enabledMode, player.playWhenReady, trackBoundary)
        val mode = if (on) enabledMode else AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        if (currentMode == mode) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(
                AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(mode)
                    .setIsGaplessSupportRequired(true)
                    .build(),
            )
            .build()
        log("audio offload ${if (on) "allowed" else "off"}")
    }
}
