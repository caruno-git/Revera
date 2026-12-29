package com.music.spotui.ui.screens

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Surface as ExtensionSurface
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.HomeSubChips
import com.music.spotui.data.entity.homeShortcuts
import com.music.spotui.data.entity.withoutDj
import com.music.spotui.data.entity.withoutPodcastShows
import com.music.spotui.data.preferences.HideAudiobooksPref
import com.music.spotui.data.preferences.HideDjPref
import com.music.spotui.extensions.ExtensionBlocks
import com.music.spotui.ui.components.HomeSpeedDial
import com.music.spotui.ui.components.LoadedFade
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.NewEpisodeDot
import com.music.spotui.ui.components.SkeletonKind
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.onHomeItemClick
import com.music.spotui.ui.components.prefetchHomeItem
import com.music.spotui.ui.components.prefetchHomeShortcuts
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.navigation.TabReselect
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.viewmodel.HomeViewModel

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun HomeScreen(navController: NavController) {
    val homeViewModel: HomeViewModel = viewModel()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { homeViewModel.refreshIfStale() }
    val home by homeViewModel.home.collectAsState()

    Surface(
        color = PageFill,
        modifier = Modifier
            .fillMaxSize()
            .background(PageFill),
    ) {
        val feed = (home as? Response.Success)?.data
        val hasFeed = feed != null && feed.sections.isNotEmpty()
        LoadedFade(!hasFeed) { waiting ->
            when {
                !waiting && feed != null -> {
                    HomeFeedContent(navController, feed, homeViewModel.facet.value) { homeViewModel.selectFacet(it) }
                }
                else -> Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                    HomeHeaderRow(navController, homeViewModel.facet.value) { homeViewModel.selectFacet(it) }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        when {
                            home is Response.Loading || hasFeed -> Loader(SkeletonKind.Home)
                            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = if (home is Response.Error) stringResource(R.string.home_error) else stringResource(R.string.home_empty),
                                    color = AppText,
                                    textAlign = TextAlign.Center,
                                )
                                if (home is Response.Error) TextButton(onClick = { homeViewModel.retry() }) {
                                    Text(stringResource(R.string.home_retry), color = AppAccent)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun HomeFeedContent(navController: NavController, feed: HomeFeedModel, facet: String = "", onFacet: (String) -> Unit = {}) {
    val hideDj = HideDjPref.hidden
    val audiobooksShown = !HideAudiobooksPref.on
    val podcastsShown = Features.PODCASTS
    LaunchedEffect(podcastsShown, audiobooksShown, facet) {
        val parent = HomeSubChips.parentOf(facet) ?: facet
        if ((!podcastsShown && parent == "podcasts-chip") || (!audiobooksShown && parent == "audiobooks-chip")) {
            onFacet("")
        }
    }
    val sections = remember(feed, hideDj, podcastsShown, audiobooksShown) {
        val all = feed.sections.withoutPodcastShows()
        if (hideDj && feed.provider == "spotify") all.withoutDj() else all
    }
    val gridSection = remember(sections) { sections.firstOrNull()?.takeIf { it.title.isBlank() && !it.speedDial } }
    val carousels = remember(sections, gridSection) { if (gridSection != null) sections.drop(1) else sections }
    val carouselKeys = remember(carousels) { uniqueKeys(carousels.map { it.title }) }
    val likedName = stringResource(R.string.collection_liked_songs_title)
    val shortcuts = remember(gridSection, sections, facet, likedName, feed.provider) {
        homeShortcuts(gridSection?.items, sections.isEmpty(), facet, likedName, includeLiked = feed.provider == "spotify")
    }
    LaunchedEffect(shortcuts) { prefetchHomeShortcuts(shortcuts) }

    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        TabReselect.home.collect {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.animateScrollToItem(0)
            }
        }
    }

    val headerScrim = remember(AppBackground) {
        val bg = Color(AppBackground.toArgb())
        Brush.verticalGradient(
            0f to bg,
            0.55f to bg.copy(alpha = 0.85f),
            1f to Color.Transparent,
        )
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = bottomBarsSpace()),
        modifier = Modifier
            .fillMaxSize()
            .background(PageFill),
    ) {
        stickyHeader(key = "home_header", contentType = "header") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerScrim)
                    .statusBarsPadding()
                    .padding(bottom = 10.dp),
            ) {
                HomeHeaderRow(navController, facet, feed.facets, onFacet)
            }
        }
        shortcuts?.let { tiles ->
            item(key = "home_shortcuts", contentType = "shortcuts") {
                HomeShortcutGrid(navController, tiles)
            }
        }
        items(
            count = carousels.size,
            key = { carouselKeys[it] },
            contentType = { if (carousels[it].speedDial) "speed_dial" else "carousel" },
        ) { i ->
            val section = carousels[i]
            if (section.speedDial) HomeSpeedDial(section, AppText) { onHomeItemClick(navController, it) }
            else HomeFeedSection(navController, section)
        }
        item(key = "home_extensions", contentType = "extensions") {
            ExtensionBlocks(Hook.HOME, ExtensionSurface.HOME, "{}")
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeShortcutGrid(navController: NavController, items: List<HomeItem>) {
    val cols = windowSize().columns(2, 280.dp)
    val rows = remember(items, cols) { items.chunked(cols) }
    Column(modifier = Modifier.padding(8.dp, 4.dp)) {
        rows.forEach { rowItems ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp, 4.dp),
            ) {
                rowItems.forEach { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.pressable(0.96f, onPressHint = { prefetchHomeItem(item) }) { onHomeItemClick(navController, item) }
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(GridBackground.toArgb())),
                    ) {
                        GlideImage(
                            modifier = Modifier.size(48.dp),
                            contentScale = ContentScale.Crop,
                            model = item.imageUrl,
                            loading = placeholder(R.drawable.placeholder),
                            failure = placeholder(R.drawable.placeholder),
                            contentDescription = "",
                        )
                        Text(
                            text = item.name,
                            color = AppText,
                            fontSize = 12.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(lineBreak = LineBreak.Heading),
                            modifier = Modifier.padding(8.dp, 4.dp),
                        )
                    }
                }
                repeat(cols - rowItems.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

private fun uniqueKeys(raw: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return raw.map { k ->
        val n = (seen[k] ?: 0) + 1
        seen[k] = n
        if (n == 1) k else "$k#$n"
    }
}

@Composable
private fun HomeFeedSection(navController: NavController, section: HomeSection) {
    Text(
        text = section.title,
        color = AppText,
        fontSize = 21.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp),
    )
    val keys = remember(section) { uniqueKeys(section.items.map { it.name + "|" + it.imageUrl }) }
    LazyRow(contentPadding = PaddingValues(10.dp, 0.dp)) {
        items(
            count = section.items.size,
            key = { keys[it] },
            contentType = { if (section.items[it] is HomeItem.Artist) "artist_card" else "media_card" },
        ) { i ->
            HomeFeedCard(section.items[i]) { onHomeItemClick(navController, section.items[i]) }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeFeedCard(item: HomeItem, onClick: () -> Unit) {
    val isArtist = item is HomeItem.Artist
    val subtitle = when (item) {
        is HomeItem.Song -> item.song.singer
        is HomeItem.Album -> item.subtitle
        is HomeItem.Playlist -> item.subtitle
        is HomeItem.Artist -> stringResource(R.string.artist_subtitle)
        is HomeItem.Show -> item.subtitle
    }
    Column(
        horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
        modifier = Modifier.pressable(0.96f, onPressHint = { prefetchHomeItem(item) }) { onClick() }
            .width(150.dp)
            .padding(6.dp),
    ) {
        Box {
            GlideImage(
                modifier = Modifier
                    .size(150.dp)
                    .clip(if (isArtist) CircleShape else RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Crop,
                model = item.imageUrl,
                loading = placeholder(R.drawable.placeholder),
                failure = placeholder(R.drawable.placeholder),
                contentDescription = "",
            )
            if (item is HomeItem.Show && !item.isEpisode) {
                NewEpisodeDot(item.id, AppAccent, Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = item.name,
            color = AppText,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
        )
        Text(
            text = subtitle,
            color = AppMuted,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
        )
    }
}
