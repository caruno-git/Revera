package com.music.spotui.di

import android.app.Application
import app.myspoti.api.account.AccountProviders
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import com.music.spotui.data.DataSaverGlide
import com.music.spotui.data.NetworkStatus
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.BadgeClient
import com.music.spotui.data.api.SupportReminder
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.MediaLibrary
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.PodcastDownloader
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.LocalFilesPref
import com.music.spotui.data.preferences.SpotifyAudioSourcePref
import com.music.spotui.data.preferences.applyCrossfade
import com.music.spotui.data.preferences.applyStreamingQuality
import com.music.spotui.data.preferences.getCrossfadeSeconds
import com.music.spotui.extensions.Extensions
import com.music.spotui.podcast.SponsorSkip
import com.music.spotui.radio.RadioFavoritesStore
import com.music.spotui.radio.RadioFeaturePref
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.wear.WatchLan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Manual replacement for Spotui's Hilt graph: app-wide singletons and ordered startup phases. */
object Graph {
    lateinit var app: Application
        private set

    internal fun setAppForTest(application: Application) {
        app = application
    }

    fun init(application: Application) {
        app = application
        initNetworkGuards(application)
        initAccountRuntimes(application)
        initPlaybackAndBranding(application)
        initStorageAndQueues(application)
        initExtensionsAndFeatures(application)
    }

    /** Phase 1: Data saver and connectivity state before any network or WebView work starts. */
    private fun initNetworkGuards(application: Application) {
        DataSaver.init(application)
        NetworkStatus.init(application)
    }

    /** Phase 2: Account runtimes (Spotify Web Player/API, metadata catalog, YouTube Music). */
    private fun initAccountRuntimes(application: Application) {
        val saver = DataSaver.active
        val loadSpotifyPage = !saver &&
            (AccountProviderPref.id == AccountProviders.SPOTIFY || SpotifyAudioSourcePref.on)
        MyspotiRuntime.start(application, loadPage = loadSpotifyPage, held = saver)
        CatalogRuntime.install()
        YtmRuntime.startIfChosen()
    }

    /** Phase 3: Playback defaults, listen history, and supporter accents before any screen draws. */
    private fun initPlaybackAndBranding(application: Application) {
        applyStreamingQuality(application)
        applyCrossfade(getCrossfadeSeconds(application))
        ListenHistory.init(application)
        SupportReminder.init(application)
        BadgeClient.init(application)
    }

    /** Phase 4: Local library stores, offline collections, outbox, Glide guard, and pending downloads. */
    private fun initStorageAndQueues(application: Application) {
        OfflineStore.init(application)
        MediaLibrary.start(application)
        OfflineCollections.init(application)
        SongPlayer.startLibraryOutbox(application)
        OfflineCollections.refreshAll(application)
        LocalPlaylists.init(application)
        LibraryOrder.init(application)
        runCatching { DataSaverGlide.install(application) }
        OfflineDownloader.resumePending()
        // Podcast pending queue reads JSON synchronously; run off the main thread.
        MyspotiRuntime.scope.launch(Dispatchers.IO) {
            PodcastDownloader.resumePending()
        }
    }

    /** Phase 5: Sandboxed extensions and optional features (Live Radio, Local Files, Watch LAN, SponsorBlock). */
    private fun initExtensionsAndFeatures(application: Application) {
        Extensions.init(application)
        RadioFeaturePref.init(application)
        LocalFilesPref.init(application)
        WatchLan.startIfLinked(application)
        RadioFavoritesStore.init(application)
        SponsorSkip.init()
    }

    val api: Api by lazy { Api(app) }
    val repository: AppRepository by lazy { AppRepository(api) }
    val currentSongState: CurrentSongState by lazy { CurrentSongState() }
}
