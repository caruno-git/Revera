package com.music.spotui.tvsync

import kotlinx.serialization.Serializable

/**
 * Wire models for LAN Phone <-> Android TV pairing, playback state sync,
 * remote control commands, and local phone-to-TV stream relay.
 */
@Serializable
data class PairingQrPayload(
    val version: Int = 1,
    val host: String,
    val port: Int,
    val deviceName: String,
    val secretBase64: String,
    val saltBase64: String,
) {
    override fun toString(): String =
        "PairingQrPayload(version=$version, host=$host, port=$port, deviceName=$deviceName, secretBase64=(hidden), saltBase64=(hidden))"
}

@Serializable
data class PlaybackSyncSnapshot(
    val trackId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val queueTrackIds: List<String> = emptyList(),
    val updatedAtMs: Long,
)

@Serializable
data class RemoteCommand(
    val action: Action,
    val trackId: String? = null,
    val seekPositionMs: Long? = null,
    val volumeDelta: Float? = null,
) {
    enum class Action {
        PLAY,
        PAUSE,
        NEXT,
        PREVIOUS,
        SEEK,
        PLAY_TRACK,
        SET_VOLUME,
    }
}

@Serializable
data class RelayStreamOffer(
    val trackId: String,
    val relayUrl: String,
    val mimeType: String,
    val contentLength: Long,
    val expiresAtMs: Long,
)
