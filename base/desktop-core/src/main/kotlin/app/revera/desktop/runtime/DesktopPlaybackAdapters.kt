/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Repeat
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.SyncTrack
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopDspSettings
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopTrackSource

internal object DesktopPlaybackAdapters {
    fun toLocalNow(state: DesktopPlaybackState, speed: Float): LocalNow? {
        val current = state.currentTrack ?: return null
        if (current.source != DesktopTrackSource.EXTENSION) return null
        return LocalNow(
            track = toSyncTrack(current),
            live = true,
            playing = state.isPlaying,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            buffering = state.isBuffering,
            audible = state.isPlaying && !state.muted,
            rate = speed,
            repeatsCurrent = state.repeat == Repeat.TRACK,
        )
    }

    fun toSyncTrack(track: DesktopAudioTrack): SyncTrack {
        val ids = buildMap {
            if (track.uri.startsWith("spotify:track:")) {
                put("spotify", track.uri.removePrefix("spotify:track:"))
            } else if (track.uri.startsWith("ytmusic:track:")) {
                put("ytmusic", track.uri.removePrefix("ytmusic:track:"))
            }
        }
        return SyncTrack(
            ids = ids,
            isrc = track.isrc,
            title = track.title,
            artists = track.artists.ifEmpty { listOfNotNull(track.artist.takeIf { it.isNotBlank() }) },
            durationMs = track.durationMs,
        )
    }

    fun toOsMediaMetadata(state: DesktopPlaybackState, usingRemoteSpotify: Boolean): DesktopMediaMetadata? {
        val track = state.currentTrack ?: return null
        return DesktopMediaMetadata(
            trackId = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            coverUrl = track.coverUrl,
            coverLocalPath = track.localPath,
            durationMs = state.durationMs,
            positionMs = state.positionMs,
            isPlaying = state.isPlaying,
            canNext = state.queue.size > 1 || usingRemoteSpotify,
            canPrevious = state.queue.size > 1 || state.positionMs > 0L || usingRemoteSpotify,
        )
    }

    fun toPersistedSettings(config: DesktopDspConfig, previous: DesktopDspSettings): DesktopDspSettings =
        previous.copy(
            eqEnabled = config.eqEnabled,
            eqPresetName = config.eqPreset.name,
            customBandGainsDb = if (config.eqPreset.name == "CUSTOM") config.bandGainsDb else previous.customBandGainsDb,
            customPreampDb = if (config.eqPreset.name == "CUSTOM") config.preampDb else previous.customPreampDb,
            autoEqEnabled = config.autoEqEnabled,
            autoEqName = config.autoEqName,
            autoEqGainsDb = if (config.autoEqEnabled) config.bandGainsDb else previous.autoEqGainsDb,
            autoEqPreampDb = if (config.autoEqEnabled) config.preampDb else previous.autoEqPreampDb,
            autoEqFixedBands = config.fixedBands,
            spatialEnabled = config.spatialEnabled,
            spatialWidth = config.spatialWidth,
            reverbEnabled = config.reverbEnabled,
            reverbPresetName = config.reverbPreset.name,
            reverbMix = config.reverbMix,
            reverbRoomSize = config.reverbRoomSize,
            reverbDamping = config.reverbDamping,
            speed = config.speed,
            pitch = config.pitch,
            linkPitchToSpeed = config.linkPitchToSpeed,
            normalizeVolume = config.normalizeVolume,
            normalizeTargetLufs = config.normalizeTargetLufs,
            crossfadeSeconds = config.crossfadeSeconds,
            autoMixEnabled = config.autoMixEnabled,
            bitPerfectBypass = config.bitPerfectBypass,
        )
}
