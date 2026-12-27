// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti

import android.app.Application
import android.content.Context
import android.support.v4.media.MediaBrowserCompat
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.DiagnosticReport
import app.myspoti.host.android.LastExit
import app.myspoti.host.android.MediaLibrary
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.PlaybackService
import app.myspoti.power.EnergySettings
import com.music.spotui.data.MediaCacheStartup
import com.music.spotui.data.NewReleaseNotifier
import com.music.spotui.data.api.Api
import com.music.spotui.data.preferences.applyStreamingQuality
import com.music.spotui.data.preferences.preloadEqualizerPreferences
import com.music.spotui.di.AutoBrowser
import com.music.spotui.di.Graph
import com.music.spotui.di.NativeAudio
import com.music.spotui.di.NoisyAudio
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.VolumePlayback
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.tv.TvCaps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/** Starts the Spotify session, the UI singletons and the playback service bindings. */
class MyspotiApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        preloadEqualizerPreferences(this)
        LastExit.install(this)
        EnergySettings.init(this)
        MediaCacheStartup.prepareSession(this)
        Graph.init(this)
        SongPlayer.attachEngine(Graph.currentSongState)
        NoisyAudio.register(this)
        VolumePlayback.register(this)
        // Drop the legacy wrapped report queue whose replays hijacked Web Player playback.
        runCatching { File(filesDir, "wrapped_queue.json").delete() }
        PlaybackService.library = object : MediaLibrary {
            override suspend fun children(context: Context, parentId: String): List<MediaBrowserCompat.MediaItem> =
                AutoBrowser.children(context, parentId)
            override suspend fun search(query: String): List<MediaBrowserCompat.MediaItem> = AutoBrowser.search(query)
        }
        DiagnosticReport.headerExtras = {
            val all = Extensions.registry.value.extensions
            listOf("extensions" to all.joinToString { "${it.id} ${it.version}${if (it.enabled) "" else " (off)"}" }.ifEmpty { "none" }) +
                NativeAudio.diagnosticDetails() +
                Extensions.attempts.last().map { "play attempt" to it.summary() }
        }
        prefetch()
        NewReleaseNotifier.start(this)
        followAccount()
        TvCaps.apply(this)
    }

    /** Re-applies per-profile streaming quality and extension settings when the active account changes. */
    private fun followAccount() {
        if (!MyspotiRuntime.isStarted) return
        val ctx = this
        MyspotiRuntime.scope.launch {
            MyspotiRuntime.host.accounts.list.map { it.active }.distinctUntilChanged().drop(1).collect {
                AppLog.d("account: settings of the account now in use (quality, extensions)")
                applyStreamingQuality(ctx)
                Extensions.profileChanged()
            }
        }
    }

    /** Warms library and Liked Songs once the Web Player is signed in. */
    private fun prefetch() {
        appScope.launch {
            MyspotiRuntime.api.ready.first { it }
            if (!getSharedPreferences("myspoti_prefs", MODE_PRIVATE).getBoolean("LoggedIn", false)) return@launch
            val api = Api()
            launch { runPrefetch("library root") { api.getLibraryRoot().collect {} } }
            launch { runPrefetch("liked songs") { api.getLikedPage().collect {} } }
        }
    }

    private suspend fun runPrefetch(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.d("prefetch $label failed: ${e.message}")
        }
    }
}
