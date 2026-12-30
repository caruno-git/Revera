package com.music.spotui.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.widePressable
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.PageFill
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.viewmodel.ArtistViewModel

@Composable
fun ArtistReleasesScreen(navController: NavController, artistName: String, artistId: String = "") {
    val artistViewModel: ArtistViewModel = viewModel()
    val overview by artistViewModel.overview.collectAsState()

    LaunchedEffect(artistName, artistId) { artistViewModel.loadArtistOverview(artistName, artistId) }

    Surface(
        color = PageFill,
        modifier = Modifier
            .fillMaxSize()
            .background(PageFill),
    ) {
        val data = (overview as? Response.Success)?.data
        val releases = data?.popularReleases ?: emptyList()
        val featuredOn = data?.appearsOn ?: emptyList()
        val albums = remember(releases) { releases.filter { it.type.equals("album", ignoreCase = true) || it.type.equals("compilation", ignoreCase = true) } }
        val singles = remember(releases) { releases.filter { it.type.equals("single", ignoreCase = true) || it.type.equals("ep", ignoreCase = true) } }
        val untyped = remember(releases) {
            releases.filter {
                !it.type.equals("album", ignoreCase = true) &&
                    !it.type.equals("compilation", ignoreCase = true) &&
                    !it.type.equals("single", ignoreCase = true) &&
                    !it.type.equals("ep", ignoreCase = true)
            }
        }
        val latest = remember(releases) { releases.maxByOrNull { it.time } }
        val albumKeys = remember(albums) { artistRowKeys("album", albums) { it.spotifyId.ifBlank { it.name } } }
        val singleKeys = remember(singles) { artistRowKeys("single", singles) { it.spotifyId.ifBlank { it.name } } }
        val featuredKeys = remember(featuredOn) { artistRowKeys("featured", featuredOn) { it.spotifyId.ifBlank { it.name } } }
        val untypedKeys = remember(untyped) { artistRowKeys("untyped", untyped) { it.spotifyId.ifBlank { it.name } } }
        var filter by remember { mutableStateOf("") }

        fun openAlbum(album: AlbumsModel) {
            navController.navigate(albumRoute(album.name, album.artists.ifBlank { artistName }, album.spotifyId))
        }

        LazyColumn(
            contentPadding = PaddingValues(bottom = bottomBarsSpace()),
            modifier = Modifier
                .fillMaxSize()
                .background(PageFill),
        ) {
            item(key = "releases_topbar", contentType = "topbar") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(16.dp, 12.dp, 16.dp, 12.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.accessibility_navigate_back),
                        tint = AppText,
                        modifier = Modifier.widePressable(horizontal = 16.dp, vertical = 12.dp, pressedScale = 0.96f) { navController.navigateUp() }
                            .size(26.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = stringResource(R.string.releases_title),
                        color = AppText,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            item(key = "releases_chips", contentType = "chips") {
                Row(modifier = Modifier.padding(12.dp, 0.dp, 12.dp, 8.dp)) {
                    ReleaseFilterChip(stringResource(R.string.artist_releases_albums), filter == "albums") {
                        filter = if (filter == "albums") "" else "albums"
                    }
                    Spacer(Modifier.width(8.dp))
                    ReleaseFilterChip(stringResource(R.string.artist_releases_singles), filter == "singles") {
                        filter = if (filter == "singles") "" else "singles"
                    }
                    if (featuredOn.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        ReleaseFilterChip("Featured on", filter == "featured") {
                            filter = if (filter == "featured") "" else "featured"
                        }
                    }
                }
            }
            if (overview is Response.Loading) {
                item(key = "releases_loader", contentType = "loader") { Loader() }
            }
            when (filter) {
                "albums" -> items(albums.size, key = { albumKeys[it] }, contentType = { "release_row" }) { i -> ArtistReleaseRow(albums[i], showFullDate = true) { openAlbum(albums[i]) } }
                "singles" -> items(singles.size, key = { singleKeys[it] }, contentType = { "release_row" }) { i -> ArtistReleaseRow(singles[i], showFullDate = true) { openAlbum(singles[i]) } }
                "featured" -> items(featuredOn.size, key = { featuredKeys[it] }, contentType = { "release_row" }) { i -> ArtistReleaseRow(featuredOn[i], showFullDate = true) { openAlbum(featuredOn[i]) } }
                else -> {
                    latest?.let {
                        item(key = "latest_header", contentType = "section_header") { ReleaseSectionHeader(stringResource(R.string.latest_release_title)) }
                        item(key = "latest", contentType = "release_row") { ArtistReleaseRow(it, showFullDate = true) { openAlbum(it) } }
                    }
                    if (albums.isNotEmpty()) {
                        item(key = "albums_header", contentType = "section_header") { ReleaseSectionHeader(stringResource(R.string.artist_releases_albums)) }
                        items(albums.size, key = { albumKeys[it] }, contentType = { "release_row" }) { i -> ArtistReleaseRow(albums[i], showFullDate = true) { openAlbum(albums[i]) } }
                    }
                    if (singles.isNotEmpty()) {
                        item(key = "singles_header", contentType = "section_header") { ReleaseSectionHeader(stringResource(R.string.artist_releases_singles)) }
                        items(singles.size, key = { singleKeys[it] }, contentType = { "release_row" }) { i -> ArtistReleaseRow(singles[i], showFullDate = true) { openAlbum(singles[i]) } }
                    }
                    if (untyped.isNotEmpty()) {
                        if (albums.isEmpty() && singles.isEmpty()) {
                            item(key = "untyped_header", contentType = "section_header") { ReleaseSectionHeader(stringResource(R.string.popular_releases_section_title)) }
                        }
                        items(untyped.size, key = { untypedKeys[it] }, contentType = { "release_row" }) { i -> ArtistReleaseRow(untyped[i], showFullDate = true) { openAlbum(untyped[i]) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseSectionHeader(title: String) {
    Text(
        text = title,
        color = AppText,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(16.dp, 18.dp, 16.dp, 8.dp),
    )
}

@Composable
private fun ReleaseFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.pressable(0.96f) { onClick() }
            .clip(RoundedCornerShape(50))
            .background(if (selected) AppAccent else tone(0xFF2A2A2A))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else AppText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
