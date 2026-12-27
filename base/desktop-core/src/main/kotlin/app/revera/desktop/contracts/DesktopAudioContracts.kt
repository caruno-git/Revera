/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

enum class DesktopTrackSource(val badgeLabel: String) {
    SPOTIFY_WEB("Spotify"),
    YTMUSIC("YouTube Music"),
    EXTENSION("Extension"),
    DOWNLOAD("Offline"),
    LOCAL_FILE("Local"),
    LIVE_RADIO("Live Radio"),
}

data class DesktopAudioTrack(
    val id: String,
    val uri: Uri,
    val title: String,
    val artist: String,
    val artists: List<String> = if (artist.isBlank()) emptyList() else listOf(artist),
    val primaryArtistUri: Uri? = null,
    val album: String = "",
    val albumUri: Uri? = null,
    val durationMs: Long = 0L,
    val coverUrl: String? = null,
    val source: DesktopTrackSource = DesktopTrackSource.LOCAL_FILE,
    val sourceExtensionId: String? = null,
    val localPath: String? = null,
    val streamUrl: String? = null,
    val streamHeaders: Map<String, String> = emptyMap(),
    val dashManifest: String? = null,
    val mimeType: String? = null,
    val codec: String? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val bitrateKbps: Int? = null,
    val replayGainDb: Double? = null,
    val isLive: Boolean = false,
    val isSpeech: Boolean = false,
    val isrc: String? = null,
    val addedAt: String? = null,
) {
    fun qualityBadge(): String {
        val parts = buildList {
            codec?.uppercase()?.takeIf { it.isNotBlank() }?.let { add(it) }
            bitDepth?.takeIf { it > 0 }?.let { add("${it}-bit") }
            sampleRateHz?.takeIf { it > 0 }?.let { hz ->
                val khz = if (hz % 1000 == 0) {
                    "${hz / 1000} kHz"
                } else {
                    String.format(java.util.Locale.ROOT, "%.1f kHz", hz / 1000.0)
                }
                add(khz)
            }
            if (isEmpty()) {
                bitrateKbps?.takeIf { it > 0 }?.let { add("$it kbps") }
            }
        }
        return if (parts.isEmpty()) source.badgeLabel else parts.joinToString(" · ")
    }
}

enum class DesktopEqPreset(
    val displayName: String,
    val gainsDb: FloatArray,
    val preampDb: Float,
) {
    FLAT("Flat", floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), 0f),
    BASS_BOOST("Bass Boost", floatArrayOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f), -5f),
    BASS_CUT("Bass Cut", floatArrayOf(-6f, -5f, -4f, -2f, 0f, 0f, 0f, 0f, 0f, 0f), 0f),
    TREBLE_BOOST("Treble Boost", floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 5f, 6f), -5f),
    TREBLE_CUT("Treble Cut", floatArrayOf(0f, 0f, 0f, 0f, 0f, -1f, -2f, -4f, -5f, -6f), 0f),
    VOCAL("Vocal", floatArrayOf(-2f, -2f, -1f, 0f, 2f, 4f, 4f, 2f, 0f, -1f), -3f),
    ROCK("Rock", floatArrayOf(5f, 4f, 2f, -1f, -2f, -1f, 1f, 3f, 4f, 5f), -4f),
    POP("Pop", floatArrayOf(-1f, 1f, 3f, 4f, 3f, 0f, -1f, -1f, 1f, 2f), -3f),
    JAZZ("Jazz", floatArrayOf(3f, 2f, 1f, 2f, -1f, -1f, 0f, 1f, 2f, 3f), -2f),
    CLASSICAL("Classical", floatArrayOf(3f, 2f, 1f, 0f, 0f, 0f, -1f, -1f, 1f, 2f), -2f),
    ELECTRONIC("Electronic", floatArrayOf(5f, 4f, 1f, 0f, -2f, 1f, 0f, 1f, 4f, 5f), -4f),
    HIP_HOP("Hip-Hop", floatArrayOf(5f, 4f, 2f, 3f, -1f, -1f, 1f, -1f, 2f, 3f), -4f),
    ACOUSTIC("Acoustic", floatArrayOf(4f, 4f, 3f, 1f, 2f, 1f, 3f, 3f, 3f, 2f), -4f),
    SPOKEN_WORD("Spoken Word", floatArrayOf(-4f, -3f, 0f, 1f, 3f, 4f, 4f, 3f, 1f, -2f), -3f),
    CUSTOM("Custom", FloatArray(10), 0f);

    companion object {
        fun fromName(name: String): DesktopEqPreset =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: FLAT
    }
}

enum class DesktopReverbPreset(
    val displayName: String,
    val mix: Float,
    val roomSize: Float,
    val damping: Float,
) {
    OFF("Off", 0f, 0.40f, 0.50f),
    ROOM("Room", 0.22f, 0.42f, 0.45f),
    HALL("Hall", 0.38f, 0.72f, 0.35f),
    SLOWED("Slowed + Reverb", 0.48f, 0.86f, 0.62f),
    CUSTOM("Custom", 0.30f, 0.60f, 0.50f);

    companion object {
        fun fromName(name: String): DesktopReverbPreset =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OFF
    }
}

data class DesktopAutoEqProfile(
    val name: String,
    val source: String,
    val gainsDb: List<Float>,
    val preampDb: Float,
    val fixedBands: Boolean = true,
)

data class DesktopDspConfig(
    val eqEnabled: Boolean = false,
    val eqPreset: DesktopEqPreset = DesktopEqPreset.FLAT,
    val bandGainsDb: List<Float> = List(10) { 0f },
    val preampDb: Float = 0f,
    val fixedBands: Boolean = false,
    val autoEqName: String? = null,
    val autoEqEnabled: Boolean = false,
    val spatialEnabled: Boolean = false,
    val spatialWidth: Float = 1.6f,
    val reverbEnabled: Boolean = false,
    val reverbPreset: DesktopReverbPreset = DesktopReverbPreset.OFF,
    val reverbMix: Float = 0f,
    val reverbRoomSize: Float = 0.42f,
    val reverbDamping: Float = 0.45f,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val linkPitchToSpeed: Boolean = false,
    val normalizeVolume: Boolean = false,
    val normalizeTargetLufs: Float = -14.0f,
    val crossfadeSeconds: Int = 0,
    val autoMixEnabled: Boolean = false,
    val bitPerfectBypass: Boolean = true,
) {
    val isBypassEligible: Boolean
        get() {
            val eqFlat = !eqEnabled || (kotlin.math.abs(preampDb) < 0.01f && bandGainsDb.all { kotlin.math.abs(it) < 0.01f })
            val spatialFlat = !spatialEnabled || spatialWidth <= 1.001f
            val reverbFlat = !reverbEnabled || reverbMix <= 0.001f
            val rateFlat = kotlin.math.abs(speed - 1.0f) < 0.001f && kotlin.math.abs(pitch - 1.0f) < 0.001f
            return bitPerfectBypass && eqFlat && spatialFlat && reverbFlat && rateFlat && !normalizeVolume
        }
}

data class DesktopAudioStats(
    val sourceLabel: String = "Idle",
    val codec: String = "",
    val container: String = "",
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val bitrateKbps: Int = 0,
    val channels: Int = 0,
    val decoderBackend: String = "",
    val outputDevice: String = "System Default",
    val dspBypassActive: Boolean = true,
    val eqActive: Boolean = false,
    val spatialActive: Boolean = false,
    val reverbActive: Boolean = false,
    val pitchFactor: Float = 1.0f,
    val speedFactor: Float = 1.0f,
    val normalizationGainDb: Float = 0f,
    val bufferFilledMs: Long = 0L,
    val prefetchedCount: Int = 0,
    val underrunCount: Int = 0,
    val automixActive: Boolean = false,
    val automixNote: String? = null,
)

data class DesktopPlaybackState(
    val currentTrack: DesktopAudioTrack? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 0.85f,
    val muted: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Repeat = Repeat.OFF,
    val queue: List<DesktopAudioTrack> = emptyList(),
    val queueIndex: Int = -1,
    val error: String? = null,
    val stats: DesktopAudioStats = DesktopAudioStats(),
)

interface DesktopAudioEngine : Closeable {
    val state: StateFlow<DesktopPlaybackState>
    val dspConfig: StateFlow<DesktopDspConfig>

    suspend fun playTrack(track: DesktopAudioTrack, positionMs: Long = 0L)

    suspend fun setQueue(tracks: List<DesktopAudioTrack>, startIndex: Int = 0, play: Boolean = true)

    suspend fun setQueue(
        tracks: List<DesktopAudioTrack>,
        startIndex: Int = 0,
        play: Boolean = true,
        initialPositionMs: Long,
    ) {
        setQueue(tracks, startIndex, play)
        if (initialPositionMs > 0L) seekTo(initialPositionMs)
    }

    suspend fun enqueue(tracks: List<DesktopAudioTrack>, playNext: Boolean = false)

    suspend fun removeFromQueue(index: Int)

    suspend fun moveInQueue(fromIndex: Int, toIndex: Int)

    suspend fun clearQueue()

    suspend fun skipToIndex(index: Int)

    suspend fun pause()

    suspend fun resume()

    suspend fun togglePlayPause()

    suspend fun seekTo(positionMs: Long)

    suspend fun next()

    suspend fun previous()

    suspend fun setVolume(volume: Float)

    suspend fun setMuted(muted: Boolean)

    suspend fun setShuffle(enabled: Boolean)

    suspend fun setRepeat(mode: Repeat)

    fun updateDsp(config: DesktopDspConfig)

    fun setSyncRateMultiplier(multiplier: Float) = Unit

    fun setAutoplaySuppressed(suppressed: Boolean) = Unit
}
