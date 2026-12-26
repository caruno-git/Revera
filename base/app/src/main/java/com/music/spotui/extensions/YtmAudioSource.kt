package com.music.spotui.extensions

import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo

/** Resolves audio through the installed provider extension (app-owned web player transport). */
object YtmAudioSource {
    suspend fun audio(track: TrackInfo): AudioStream? {
        if (!com.music.spotui.data.preferences.YtmAudioSourcePref.on || com.music.spotui.data.DataSaver.active) return null
        val info = ProviderExtensions.byKey("ytmusic") ?: return null
        return ProviderExtensions.audioFrom(info, track)
    }
}
