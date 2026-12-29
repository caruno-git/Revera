package com.music.spotui.di

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Headphones unplugged or Bluetooth headset disconnected: pause local playback rather than
 * moving audio to the phone's speaker. Playback on a remote Connect device is left alone.
 */
object NoisyAudio {
    private val registered = AtomicBoolean(false)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            if (SongPlayer.activeDevice.value == null && SongPlayer.isPlaying()) SongPlayer.pause(by = "headphones unplugged")
        }
    }

    fun register(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }
}
