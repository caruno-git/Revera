package com.music.spotui.ui.viewmodel

import com.music.spotui.di.Graph
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import com.music.spotui.data.entity.appendPage
import kotlinx.coroutines.launch

class HomeViewModel constructor(private val repository: AppRepository = Graph.repository)  : ViewModel() {

    private val _home : MutableStateFlow<Response<HomeFeedModel>> = MutableStateFlow(Response.Loading())
    val home : StateFlow<Response<HomeFeedModel>> = _home

    /** Selected home chip ("" = All). */
    val facet = androidx.compose.runtime.mutableStateOf("")
    private var homeJob: kotlinx.coroutines.Job? = null
    /** When the feed was last asked for. */
    private var fetchedAt = 0L
    private var moreJob: kotlinx.coroutines.Job? = null
    private var changesJob: kotlinx.coroutines.Job? = null
    @Volatile private var requestVersion = 0L
    private val consumed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing
    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore
    private val _moreError = MutableStateFlow(false)
    val moreError: StateFlow<Boolean> = _moreError

    init {
        viewModelScope.launch {
            var first = true
            androidx.compose.runtime.snapshotFlow {
                Triple(com.music.spotui.data.preferences.AccountProviderPref.id, com.music.spotui.di.YtmRuntime.signedIn, com.music.spotui.extensions.ProviderExtensions.signedInState.value)
            }.collect {
                facet.value = ""
                if (!first && _home.value !is Response.Loading) _home.value = Response.Loading()
                first = false
                fetchHome()
                changesJob?.cancel()
                changesJob = if (com.music.spotui.extensions.ProviderExtensions.active() != null) viewModelScope.launch {
                    com.music.spotui.extensions.ProviderExtensions.contentVersion.drop(1).conflate().collect { refresh() }
                } else if (com.music.spotui.di.YtmRuntime.chosen) viewModelScope.launch {
                    com.music.spotui.di.YtmRuntime.account.home.version.drop(1).conflate().collect { refresh() }
                } else null
            }
        }
        viewModelScope.launch {
            com.music.spotui.data.NetworkStatus.available.collect { online ->
                if (online == true && _home.value is Response.Error) fetchHome()
            }
        }
        // A Home that failed (player still signing in, network back) loads again by itself:
        // when the player is ready again, then a few times with growing pauses.
        viewModelScope.launch {
            app.myspoti.host.android.MyspotiRuntime.api.ready.collect { ready ->
                if (ready && _home.value is Response.Error) fetchHome()
            }
        }
        viewModelScope.launch {
            var tries = 0
            _home.collectLatest { state ->
                if (state is Response.Success) tries = 0
                if (state is Response.Error && tries < RETRY_DELAYS_MS.size) {
                    kotlinx.coroutines.delay(RETRY_DELAYS_MS[tries++])
                    if (_home.value is Response.Error) fetchHome()
                }
            }
        }
    }

    /** Tries again now (the Home error's button). */
    fun retry() {
        if (_home.value !is Response.Loading) _home.value = Response.Loading()
        fetchHome()
    }

    /**
     * Home shown again (back on its tab, the app reopened): read again once it is older than
     * [STALE_MS], behind the feed shown. It was read once per launch, and an app kept open for
     * days showed the same releases and picks (reported: nothing new to discover).
     */
    fun refreshIfStale() {
        if (System.currentTimeMillis() - fetchedAt >= STALE_MS) refresh()
    }

    /**
     * The chip [f] tapped: it is picked, or unpicked when it already was: a sub-chip (Following) goes
     * back to its parent (Music), a top chip back to everything.
     */
    fun selectFacet(f: String) {
        facet.value = if (facet.value != f) f
            else com.music.spotui.data.entity.HomeSubChips.parentOf(f)?.takeIf { it != f } ?: ""
        fetchHome()
    }

    private companion object {
        val RETRY_DELAYS_MS = longArrayOf(2_000, 5_000, 15_000, 30_000)
        const val STALE_MS = 30 * 60_000L
    }

    /** Fetch another server page only for the feed generation that requested it. */
    fun loadMore(retry: Boolean = false) {
        val feed = (_home.value as? Response.Success)?.data ?: return
        val token = feed.continuation ?: return
        if (feed.provider != "ytmusic" || _refreshing.value || _loadingMore.value || (_moreError.value && !retry) || token in consumed) return
        val version = requestVersion
        _loadingMore.value = true
        _moreError.value = false
        moreJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.provideMoreHome(token).collect { response ->
                    if (version != requestVersion) return@collect
                    when (response) {
                        is Response.Success -> {
                            val current = (_home.value as? Response.Success)?.data ?: return@collect
                            if (current.continuation != token) return@collect
                            consumed += token
                            _home.value = Response.Success(current.appendPage(response.data, consumed))
                        }
                        is Response.Error -> _moreError.value = true
                        else -> {}
                    }
                }
            } finally { if (version == requestVersion) _loadingMore.value = false }
        }
    }

    fun refresh() = fetchHome(preserve = true)

    private fun fetchHome(preserve: Boolean = false) {
        requestVersion++
        moreJob?.cancel()
        _loadingMore.value = false
        _moreError.value = false
        consumed.clear()
        homeJob?.cancel()
        val previous = (_home.value as? Response.Success)?.takeIf { preserve }
        val version = requestVersion
        _refreshing.value = previous != null
        val f = facet.value
        fetchedAt = System.currentTimeMillis()
        homeJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.provideHomeFeed(f).collect { feed ->
                    if (version != requestVersion) return@collect
                    if (previous == null || feed is Response.Success) {
                        if (feed !is Response.Loading || _home.value !is Response.Loading) _home.value = feed
                    }
                    if (feed is Response.Success) fetchedAt = System.currentTimeMillis()
                    if (previous != null && feed is Response.Error) _moreError.value = true
                }
            } finally { if (version == requestVersion) _refreshing.value = false }
        }
    }
}
