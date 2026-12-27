package com.music.spotui.ui.immersive.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.YtmScreens
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.appendPage
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.components.HomeItemMenu
import com.music.spotui.ui.components.onHomeItemClick
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveChromeScroll
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import kotlinx.coroutines.flow.drop

/** A shelf's complete server browse page; its opaque link is carried unchanged. */
@Composable
fun YtmBrowseScreen(nav: NavController, id: String, params: String?, title: String) {
    var feed by remember(id, params) { mutableStateOf<HomeFeedModel?>(null) }
    var loading by remember(id, params) { mutableStateOf(false) }
    var error by remember(id, params) { mutableStateOf(false) }
    var request by remember(id, params) { mutableIntStateOf(0) }
    val consumed = remember(id, params) { mutableSetOf<String>() }
    var menu by remember { mutableStateOf<HomeItem?>(null) }
    val state = rememberLazyListState()
    val playing = remember { mutableStateOf("") }
    LaunchedEffect(id, params) {
        YtmRuntime.account.home.version.drop(1).collect {
            feed = null
            consumed.clear()
            request++
        }
    }
    LaunchedEffect(id, params, request) {
        loading = true
        error = false
        val token = feed?.continuation
        try {
            YtmScreens.browse(id, params, token).collect { result ->
                when (result) {
                    is Response.Success -> {
                        token?.let { consumed += it }
                        val page = result.data.let { if (it.continuation in consumed) it.copy(continuation = null) else it }
                        feed = feed?.appendPage(page) ?: page
                    }
                    is Response.Error -> error = true
                    else -> {}
                }
            }
        } finally {
            loading = false
        }
    }
    LaunchedEffect(state, feed?.continuation, loading, error) {
        if (loading || error || feed?.continuation == null) return@LaunchedEffect
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index to state.layoutInfo.totalItemsCount }
            .collect { (last, count) -> if (!loading && !error && last != null && last >= count - 3) { loading = true; request++ } }
    }
    menu?.let { item -> HomeItemMenu(item, nav, { menu = null }, { onHomeItemClick(nav, item) }) }
    Box(Modifier.fillMaxSize().background(Immersive.PageFill)) {
        LazyColumn(
            state = state,
            contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
            modifier = Modifier.fillMaxSize().immersiveHazeSource().immersiveChromeScroll(),
        ) {
            feed?.sections?.forEachIndexed { index, section ->
                if (section.title.isNotBlank()) {
                    item(key = "header:$index") {
                        SectionHeader(section.title, subtitle = section.subtitle)
                    }
                }
                section.items.chunked(8).forEachIndexed { chunk, items ->
                    item(key = "$index:$chunk") { ShortcutGrid(nav, items, playing, section.pinnedUris) { menu = it } }
                }
            }
            if (loading) item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Immersive.Accent)
                }
            }
            if (error) item {
                ImmersiveMessageState(
                    stringResource(R.string.ytm_browse_error),
                    actionLabel = stringResource(R.string.home_retry),
                    onAction = { request++ },
                )
            }
        }
        ImmersiveTopBar(title, state, onBack = { nav.popBackStack() })
    }
}
