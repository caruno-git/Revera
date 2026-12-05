/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.cast

import android.app.Application
import android.media.AudioManager
import android.os.Looper
import androidx.media.VolumeProviderCompat
import app.myspoti.host.android.PlaybackControls
import app.myspoti.host.android.PlaybackService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CastMediaVolumeTest {
    private lateinit var service: ServiceController<PlaybackService>
    private val cast = mutableListOf<Int>()
    private val spotify = mutableListOf<Int>()

    @Before fun startService() {
        PlaybackService.controls = object : PlaybackControls {
            override fun setCastVolume(volume: Int) { cast += volume }
            override fun setRemoteVolume(volume: Int) { spotify += volume }
            override fun play() = Unit
            override fun pause() = Unit
            override fun next() = Unit
            override fun previous() = Unit
            override fun seekTo(ms: Long) = Unit
            override fun setLiked(liked: Boolean) = Unit
            override fun playFromMediaId(mediaId: String) = Unit
            override fun playFromSearch(query: String) = Unit
        }
        service = Robolectric.buildService(PlaybackService::class.java).create()
    }

    @After fun stopService() {
        PlaybackService.setCastPlaybackVolume(null)
        service.destroy()
        PlaybackService.controls = null
    }

    // Invoke the framework's provider entry points without depending on system key dispatch.
    private fun provider(): VolumeProviderCompat? =
        ReflectionHelpers.getField(service.get(), "remoteVolumeProvider")
    private fun drain() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun castUsesTheReportedVolumeAndHandlesRelativeAndAbsoluteChanges() {
        PlaybackService.setCastPlaybackVolume(30)
        val route = provider()!!
        route.onAdjustVolume(AudioManager.ADJUST_RAISE)
        route.onAdjustVolume(AudioManager.ADJUST_RAISE)
        route.onAdjustVolume(AudioManager.ADJUST_LOWER)
        drain()
        assertEquals(listOf(35, 40, 35), cast)
        assertEquals(emptyList<Int>(), spotify)

        PlaybackService.setCastPlaybackVolume(77) // Cast slider or receiver reports a new level.
        assertSame(route, provider())
        assertEquals(77, route.currentVolume)
        route.onSetVolumeTo(98)
        route.onAdjustVolume(AudioManager.ADJUST_RAISE)
        route.onAdjustVolume(AudioManager.ADJUST_SAME)
        drain()
        assertEquals(listOf(35, 40, 35, 98, 100), cast)
    }

    @Test fun spotifyRefreshDoesNotReplaceCastAndItsRouteReturnsAfterCast() {
        PlaybackService.setPlaybackDevice(true, 60)
        val originalSpotify = provider()!!
        PlaybackService.setCastPlaybackVolume(25)
        val castRoute = provider()!!
        PlaybackService.setPlaybackDevice(false, 32)
        PlaybackService.setPlaybackDevice(true, 64)
        assertSame(castRoute, provider())
        assertEquals(25, castRoute.currentVolume)
        originalSpotify.onSetVolumeTo(90)
        PlaybackService.setCastPlaybackVolume(null)
        val spotifyRoute = provider()!!
        assertEquals(64, spotifyRoute.currentVolume)
        spotifyRoute.onAdjustVolume(AudioManager.ADJUST_LOWER)
        drain()
        assertEquals(emptyList<Int>(), cast)
        assertEquals(listOf(59), spotify)
    }

    @Test fun disconnectReturnsToLocalAndIgnoresQueuedCastCommands() {
        PlaybackService.setCastPlaybackVolume(25)
        provider()!!.onAdjustVolume(AudioManager.ADJUST_RAISE)
        PlaybackService.setCastPlaybackVolume(null)
        drain()
        assertNull(provider())
        assertEquals(emptyList<Int>(), cast)
        assertEquals(emptyList<Int>(), spotify)
    }

    @Test fun activeCastRouteSurvivesServiceRecreation() {
        PlaybackService.setCastPlaybackVolume(48)
        service.destroy()
        service = Robolectric.buildService(PlaybackService::class.java).create()
        assertEquals(48, provider()!!.currentVolume)
        provider()!!.onAdjustVolume(AudioManager.ADJUST_LOWER)
        drain()
        assertEquals(listOf(43), cast)
    }
}
