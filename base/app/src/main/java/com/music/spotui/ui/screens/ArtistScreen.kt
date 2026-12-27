package com.music.spotui.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Artwork
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.ArtistOptionsSheet
import com.music.spotui.ui.components.ErrorRetry
import com.music.spotui.ui.components.LoadedFade
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.SkeletonKind
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SwipeToQueue
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.rememberPageArtwork
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.viewmodel.ArtistViewModel
import kotlinx.coroutines.delay

@Composable
fun ArtistScreen(navController: NavController, artistName: String, artistId: String = "") {
    val artistViewModel: ArtistViewModel = viewModel()
    val overview by artistViewModel.overview.collectAsState()

    LaunchedEffect(artistName, artistId) { artistViewModel.loadArtistOverview(artistName, artistId) }

    Surface(
        color = PageFill,
        modifier = Modifier
            .fillMaxSize()
            .background(PageFill),
    ) {
        LoadedFade(overview is Response.Loading) { loading ->
            if (loading) Loader(SkeletonKind.Header)
            else when (val state = overview) {
                is Response.Loading -> Loader(SkeletonKind.Header)
                is Response.Error -> Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        stringResource(R.string.accessibility_navigate_back),
                        tint = AppText,
                        modifier = Modifier.pressable(0.96f) { navController.navigateUp() }.padding(16.dp).size(26.dp),
                    )
                    ErrorRetry(stringResource(R.string.page_load_failed)) {
                        artistViewModel.loadArtistOverview(artistName, artistId)
                    }
                }
                is Response.Success -> ArtistOverviewContent(
                    navController,
                    artistViewModel,
                    state.data,
                    artistName,
                )
            }
        }
    }
}

@Composable
private fun ArtistOverviewContent(
    navController: NavController,
    artistViewModel: ArtistViewModel,
    overview: ArtistOverviewModel,
    artistName: String,
) {
    val context = LocalContext.current
    val tracks = overview.topTracks
    val displayName = overview.name.ifBlank { artistName }
    val artworkUri = overview.id.let { if (it.contains(':')) it else "spotify:artist:$it" }
    val artistLogo = rememberPageArtwork(Artwork.ARTIST_LOGO, artworkUri, displayName)
    val originalHeader = overview.headerImage.ifBlank { overview.avatarImage }
    val artistHeader = rememberPageArtwork(Artwork.ARTIST_HEADER, artworkUri, displayName, originalUrl = originalHeader)

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    var showArtistMenu by remember { mutableStateOf(false) }
    if (showArtistMenu) ArtistOptionsSheet(
        artistId = overview.id,
        artistName = displayName,
        artistImage = overview.avatarImage.ifBlank { overview.headerImage },
        onDismiss = { showArtistMenu = false },
    )

    var following by remember(overview.id) { mutableStateOf(false) }
    var saved by remember(overview.id) { mutableStateOf<Set<String>>(emptySet()) }
    val onSpotify = !overview.id.contains(':')
    LaunchedEffect(overview.id) {
        if (!onSpotify) return@LaunchedEffect
        val uris = tracks.map { "spotify:track:${it.song.spotifyTrackId}" } + "spotify:artist:${overview.id}"
        val res = SongPlayer.libraryContains(uris)
        saved = res
        following = "spotify:artist:${overview.id}" in res
    }
    var showAllPopular by remember { mutableStateOf(false) }
    var likedByArtist by remember(overview.id) { mutableStateOf<List<SongsModel>>(emptyList()) }
    LaunchedEffect(overview.id) {
        val all = Api.LikedCache.tracks
            ?: run { delay(800); Api.LikedCache.loadOnce().await() }
            ?: return@LaunchedEffect
        likedByArtist = all.filter { s ->
            if (s.artistIds.isNotEmpty()) overview.id in s.artistIds
            else displayName.isNotBlank() && s.singer.split(", ").any { it.equals(displayName, ignoreCase = true) }
        }
    }
    val np by SongPlayer.nowPlaying
    val isThisArtist = np.contextUri == "spotify:artist:${overview.id}"
    val playingNow = artistViewModel.currentSongPlayingState.value
    val listState = rememberLazyListState()
    val headerScrim = remember(AppBackground) {
        Brush.verticalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.35f),
                Color.Transparent,
                Color(AppBackground.toArgb()),
            ),
        )
    }
    val popular = remember(tracks, showAllPopular) { tracks.take(if (showAllPopular) 10 else 5) }
    val popularKeys = remember(popular) { artistRowKeys("pop", popular) { it.song.spotifyTrackId.ifBlank { it.song.title } } }
    val popularReleases = remember(overview.popularReleases) { overview.popularReleases.take(4) }
    val popularReleaseKeys = remember(popularReleases) { artistRowKeys("release", popularReleases) { it.spotifyId.ifBlank { it.name } } }
    val relatedKeys = remember(overview.relatedArtists) { artistRowKeys("related", overview.relatedArtists) { it.id.ifBlank { it.name } } }
    val appearsOnKeys = remember(overview.appearsOn) { artistRowKeys("appears", overview.appearsOn) { it.spotifyId.ifBlank { it.name } } }

    fun playTrackAt(index: Int) {
        if (index !in tracks.indices) return
        val songs = tracks.map { it.song }
        artistViewModel.updateQueue(songs)
        val s = songs[index]
        SongPlayer.playSong(s.url, context, contextUri = "spotify:artist:${overview.id}", songs = songs)
        artistViewModel.updateSongState(s.coverUri, s.title, s.singer, true, s.id, index)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = bottomBarsSpace()),
            modifier = Modifier
                .fillMaxSize()
                .background(PageFill),
        ) {
            item(key = "artist_header", contentType = "header") {
                ArtistHeaderHero(
                    navController = navController,
                    displayName = displayName,
                    verified = overview.verified,
                    artistHeader = artistHeader,
                    originalHeader = originalHeader,
                    artistLogo = artistLogo,
                    headerScrim = headerScrim,
                )
            }
            item(key = "monthly_listeners", contentType = "meta") {
                ArtistMonthlyListeners(overview.monthlyListeners)
            }
            if (onSpotify) item(key = "top_badge", contentType = "badge") { ArtistTopBadge(overview.id) }
            item(key = "action_row", contentType = "actions") {
                ArtistActionRow(
                    navController = navController,
                    overview = overview,
                    displayName = displayName,
                    onSpotify = onSpotify,
                    following = following,
                    onFollowingChange = { following = it },
                    onOpenMenu = { showArtistMenu = true },
                    isThisArtist = isThisArtist,
                    playingNow = playingNow,
                    onPlayFirst = { playTrackAt(0) },
                )
            }
            if (likedByArtist.isNotEmpty()) {
                item(key = "liked-by-artist", contentType = "liked_row") {
                    ArtistLikedSongsRow(navController, overview.id, displayName, likedByArtist.size)
                }
            }
            if (tracks.isNotEmpty()) {
                item(key = "popular_header", contentType = "section_header") {
                    Text(
                        text = stringResource(R.string.artist_popular_tracks),
                        color = AppText,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(16.dp, 8.dp, 16.dp, 4.dp),
                    )
                }
                itemsIndexed(popular, key = { i, _ -> popularKeys[i] }, contentType = { _, _ -> "popular_track" }) { index, item ->
                    SwipeToQueue(item.song) {
                        ArtistPopularTrackRow(
                            item = item,
                            index = index,
                            artistViewModel = artistViewModel,
                            saved = SongPlayer.library["spotify:track:${item.song.spotifyTrackId}"] ?: ("spotify:track:${item.song.spotifyTrackId}" in saved),
                            onToggleSaved = { on -> SongPlayer.setTrackSaved(item.song.spotifyTrackId, on) },
                            onMore = { menuSong = item.song },
                            onPlay = { playTrackAt(index) },
                        )
                    }
                }
                if (tracks.size > 5) item(key = "popular_more", contentType = "button") {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .border(1.dp, AppText.copy(alpha = 0.5f), RoundedCornerShape(50))
                                .clickable { showAllPopular = !showAllPopular }
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            Text(
                                if (showAllPopular) stringResource(R.string.profile_bio_show_less) else stringResource(R.string.audiobook_series_see_more_button),
                                color = AppText,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
            if (overview.popularReleases.isNotEmpty()) {
                item(key = "releases_header", contentType = "section_header") {
                    ArtistSectionHeader(stringResource(R.string.popular_releases_section_title))
                }
                itemsIndexed(popularReleases, key = { i, _ -> popularReleaseKeys[i] }, contentType = { _, _ -> "release_row" }) { _, album ->
                    ArtistReleaseRow(album) {
                        navController.navigate(albumRoute(album.name, album.artists.ifBlank { displayName }, album.spotifyId))
                    }
                }
                if (overview.popularReleases.size > 4) {
                    item(key = "releases_show_all", contentType = "button") {
                        ArtistShowAllButton {
                            navController.navigate("${Routes.ArtistReleases.route}/${Uri.encode(artistName)}?id=${Uri.encode(overview.id)}")
                        }
                    }
                }
            }
            if (!overview.biography.isNullOrBlank()) {
                item(key = "about_header", contentType = "section_header") {
                    ArtistSectionHeader(stringResource(R.string.creator_biography_section_title))
                }
                item(key = "about_card", contentType = "about") {
                    ArtistAboutCard(overview)
                }
            }
            if (overview.relatedArtists.isNotEmpty()) {
                item(key = "related_header", contentType = "section_header") {
                    ArtistSectionHeader(stringResource(R.string.fans_also_like_section_title))
                }
                item(key = "related_row", contentType = "horizontal_row") {
                    LazyRow(contentPadding = PaddingValues(12.dp, 0.dp)) {
                        items(overview.relatedArtists.size, key = { relatedKeys[it] }, contentType = { "related_artist" }) { i ->
                            RelatedArtistCard(overview.relatedArtists[i]) {
                                navController.navigate(artistRoute(overview.relatedArtists[i].name, overview.relatedArtists[i].id))
                            }
                        }
                    }
                }
            }
            if (overview.appearsOn.isNotEmpty()) {
                item(key = "appears_header", contentType = "section_header") {
                    ArtistSectionHeader(stringResource(R.string.appears_on_section_title))
                }
                item(key = "appears_row", contentType = "horizontal_row") {
                    LazyRow(contentPadding = PaddingValues(12.dp, 0.dp)) {
                        items(overview.appearsOn.size, key = { appearsOnKeys[it] }, contentType = { "release_card" }) { i ->
                            ArtistReleaseCard(overview.appearsOn[i]) {
                                navController.navigate(albumRoute(overview.appearsOn[i].name, overview.appearsOn[i].artists, overview.appearsOn[i].spotifyId))
                            }
                        }
                    }
                }
            }
        }
        val collapsed by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
        AnimatedVisibility(
            visible = collapsed,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tone(0xFF2A2A2A))
                    .statusBarsPadding()
                    .height(56.dp)
                    .padding(horizontal = 12.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.accessibility_navigate_back),
                    tint = AppText,
                    modifier = Modifier.wideClickable(horizontal = 12.dp, vertical = 15.dp) { navController.navigateUp() }.size(26.dp),
                )
                Text(
                    displayName,
                    color = AppText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(end = 26.dp).titleMarquee(iterations = 3),
                )
            }
        }
    }
}
