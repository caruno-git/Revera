// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.music.spotui.di

import android.content.Context
import app.myspoti.engine.VolumeLevel
import app.myspoti.host.android.MyspotiRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Persisted native audio settings and stale Connect device registration cleanup. */
internal object NativeAudioDeviceStore {
    private const val PREFS = "native_audio"
    private const val KEY_ON = "on"
    private const val KEY_LAST_DEVICE = "last_device_id"
    private const val KEY_LAST_SPCLIENT = "last_spclient"
    private const val KEY_NORMALIZE_VOLUME = "normalize_volume"
    private const val KEY_NORMALIZE_LEVEL = "normalize_volume_level"
    private const val MAX_STALE_IDS = 4

    @Volatile
    var staleDeviceIds: Set<String> = loadInitialStaleIds()
        private set

    fun loadEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, 0).getBoolean(KEY_ON, false)

    fun saveEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_ON, value).apply()
    }

    fun loadNormalizationLevel(context: Context): VolumeLevel? =
        context.getSharedPreferences(PREFS, 0).let { prefs ->
            if (!prefs.getBoolean(KEY_NORMALIZE_VOLUME, false)) {
                null
            } else {
                val stored = prefs.getString(KEY_NORMALIZE_LEVEL, null)
                VolumeLevel.entries.firstOrNull { it.name == stored } ?: VolumeLevel.NORMAL
            }
        }

    fun saveNormalizationLevel(context: Context, level: VolumeLevel?) {
        context.getSharedPreferences(PREFS, 0).edit().apply {
            putBoolean(KEY_NORMALIZE_VOLUME, level != null)
            if (level != null) putString(KEY_NORMALIZE_LEVEL, level.name)
        }.apply()
    }

    fun rememberDevice(id: String, spclient: String) {
        staleDeviceIds = (staleDeviceIds + id).toList().takeLast(MAX_STALE_IDS).toSet()
        runCatching {
            Graph.app.getSharedPreferences(PREFS, 0).edit()
                .putString(KEY_LAST_DEVICE, id)
                .putString(KEY_LAST_SPCLIENT, spclient)
                .apply()
        }
    }

    fun clearRememberedDevice(id: String) {
        runCatching {
            val prefs = Graph.app.getSharedPreferences(PREFS, 0)
            if (prefs.getString(KEY_LAST_DEVICE, null) == id) {
                prefs.edit().remove(KEY_LAST_DEVICE).remove(KEY_LAST_SPCLIENT).apply()
            }
        }
    }

    fun deregisterPreviousDevice(
        scope: CoroutineScope,
        activeDeviceId: () -> String?,
        log: (String) -> Unit,
    ) {
        val prefs = runCatching { Graph.app.getSharedPreferences(PREFS, 0) }.getOrNull() ?: return
        val oldId = prefs.getString(KEY_LAST_DEVICE, null)?.takeIf { it.isNotBlank() } ?: return
        val oldSpclient = prefs.getString(KEY_LAST_SPCLIENT, null)?.takeIf { it.isNotBlank() } ?: return
        if (oldId == activeDeviceId()) return
        scope.launch {
            try {
                val spotify = MyspotiRuntime.spotify
                spotify.ready.first { it }
                if (oldId == activeDeviceId()) return@launch
                val (code1, _) = spotify.http.send(
                    "DELETE",
                    "$oldSpclient/track-playback/v1/devices/$oldId",
                    """{"seq_num":1,"state_ref":null,"sub_state":{},"previous_position":0,"debug_source":"deregister"}""",
                )
                val (code2, _) = spotify.http.send(
                    "DELETE",
                    "$oldSpclient/connect-state/v1/devices/hobs_${oldId.take(35)}",
                )
                log("previous native device taken off -> $code1 / $code2")
                if (code1 in 200..299 || code1 == 404) {
                    clearRememberedDevice(oldId)
                    staleDeviceIds = staleDeviceIds - oldId
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("previous native device deregister failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun loadInitialStaleIds(): Set<String> = runCatching {
        Graph.app.getSharedPreferences(PREFS, 0).getString(KEY_LAST_DEVICE, null)
            ?.takeIf { it.isNotBlank() }?.let { setOf(it) }.orEmpty()
    }.getOrDefault(emptySet())
}
