package com.music.spotui.ui.viewmodel

import androidx.compose.runtime.snapshotFlow
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.di.YtmRuntime
import com.music.spotui.extensions.ProviderExtensions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Snapshot key for the active account provider and its sign-in status, shared by
 * [HomeViewModel] and [LibraryViewModel] to reload when the user switches providers or signs in.
 */
internal fun providerSessionKeyFlow(): Flow<Triple<String, Boolean, Map<String, Boolean>>> = snapshotFlow {
    Triple(AccountProviderPref.id, YtmRuntime.signedIn, ProviderExtensions.signedInState.value)
}

/**
 * Starts observing content-version invalidations for whichever non-Spotify provider is active
 * (an installed provider extension or YouTube Music), returning null for Spotify.
 */
internal fun CoroutineScope.launchProviderContentObserver(onChange: () -> Unit): Job? = when {
    ProviderExtensions.active() != null -> launch {
        ProviderExtensions.contentVersion.drop(1).conflate().collect { onChange() }
    }
    YtmRuntime.chosen -> launch {
        YtmRuntime.account.home.version.drop(1).conflate().collect { onChange() }
    }
    else -> null
}
