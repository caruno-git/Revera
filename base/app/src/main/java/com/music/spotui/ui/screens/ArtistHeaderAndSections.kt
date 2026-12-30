package com.music.spotui.ui.screens

import android.icu.text.CompactDecimalFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.preferences.HeaderFontPref
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.FitText
import com.music.spotui.ui.components.PageArtworkTitle
import com.music.spotui.ui.components.PlayPauseIcon
import com.music.spotui.ui.components.WidthClass
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.components.rememberLinkedText
import com.music.spotui.ui.components.secondaryClick
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.components.windowSize
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.likedByArtistRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.viewmodel.ArtistViewModel
import java.io.File
import java.text.NumberFormat
import java.util.Locale

private val LIKED_ICON_BRUSH = Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9)))

internal fun groupedCount(n: Long): String = NumberFormat.getIntegerInstance(Locale.getDefault()).format(n)

/**
 * A key per row of a lazy list, so a row keeps its place (and its state) when the list around it
 * changes: [prefix] and the entry's [id], with a counter on repeats. The prefix keeps the lists
 * of one page apart.
 */
internal fun <T> artistRowKeys(prefix: String, list: List<T>, id: (T) -> String): List<String> {
    val seen = HashMap<String, Int>()
    return list.map { e ->
        val k = "$prefix:${id(e)}"
        val n = (seen[k] ?: 0) + 1
        seen[k] = n
        if (n == 1) k else "$k#$n"
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ArtistHeaderHero(
    navController: NavController,
    displayName: String,
    verified: Boolean,
    artistHeader: File?,
    originalHeader: String,
    artistLogo: File?,
    headerScrim: Brush,
) {
    val window = windowSize()
    val headerHeight = if (window.width == WidthClass.COMPACT) 340.dp
    else 340.dp.coerceAtMost((window.heightDp * 0.45f).dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(headerHeight),
    ) {
        GlideImage(
            modifier = Modifier.fillMaxSize(),
            model = artistHeader ?: originalHeader,
            contentScale = ContentScale.Crop,
            failure = placeholder { GlideImage(model = originalHeader, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) },
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Box(modifier = Modifier.fillMaxSize().background(headerScrim))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .statusBarsPadding()
                .padding(12.dp)
                .wideClickable { navController.navigateUp() }
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.35f)),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.accessibility_navigate_back), tint = Color.White)
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(16.dp, 0.dp, 16.dp, 12.dp),
        ) {
            PageArtworkTitle(artistLogo, displayName) {
                FitText(
                    text = displayName,
                    fontFamily = HeaderFontPref.family(HeaderFontPref.Kind.ARTIST),
                    fontSize = 44.sp,
                    minSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                )
            }
            if (verified) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(18.dp).clip(CircleShape).background(AppAccent),
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, tint = Color.Black, modifier = Modifier.size(13.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.verified_artist), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun ArtistMonthlyListeners(monthlyListeners: Long?) {
    monthlyListeners?.let { count ->
        val compact = remember(count) {
            CompactDecimalFormat
                .getInstance(Locale.US, CompactDecimalFormat.CompactStyle.SHORT)
                .format(count)
        }
        Text(
            text = stringResource(R.string.monthly_listeners_text, compact),
            color = AppText.copy(alpha = 0.7f),
            fontSize = 14.sp,
            modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp),
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ArtistActionRow(
    navController: NavController,
    overview: ArtistOverviewModel,
    displayName: String,
    onSpotify: Boolean,
    following: Boolean,
    onFollowingChange: (Boolean) -> Unit,
    onOpenMenu: () -> Unit,
    isThisArtist: Boolean,
    playingNow: Boolean,
    onPlayFirst: () -> Unit,
) {
    val tracks = overview.topTracks
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            overview.popularReleases.firstOrNull()?.let { latest ->
                GlideImage(
                    model = latest.coverUri,
                    contentDescription = latest.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 36.dp, height = 48.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { navController.navigate(albumRoute(latest.name, displayName, latest.spotifyId)) },
                )
                Spacer(Modifier.width(16.dp))
            }
            if (onSpotify) Box(
                modifier = Modifier.pressable(0.96f) {
                    val on = !(SongPlayer.library["spotify:artist:${overview.id}"] ?: following)
                    onFollowingChange(on)
                    Haptics.toggle(on)
                    SongPlayer.setSaved("spotify:artist:${overview.id}", on)
                }
                    .clip(RoundedCornerShape(20.dp))
                    .border(1.dp, Color.Gray, RoundedCornerShape(20.dp))
                    .padding(16.dp, 7.dp),
            ) {
                Text(
                    text = stringResource(
                        if (SongPlayer.library["spotify:artist:${overview.id}"] ?: following) R.string.curation_button_following_state_text
                        else R.string.curation_button_follow_state_text,
                    ),
                    color = AppText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (onSpotify) Spacer(Modifier.width(16.dp))
            if (onSpotify) Icon(
                Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.content_description_context_menu),
                tint = AppText.copy(alpha = 0.7f),
                modifier = Modifier
                    .pressable(0.96f) { onOpenMenu() }
                    .size(24.dp),
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(id = R.drawable.ic_player_shuffle),
                contentDescription = stringResource(R.string.play_mode_item_shuffle_title),
                tint = if (isThisArtist && Graph.currentSongState.shuffle.value) AppAccent else AppText,
                modifier = Modifier.pressable(0.96f) {
                    if (tracks.isNotEmpty()) Graph.currentSongState.startShuffled(tracks.map { it.song })
                }.size(26.dp),
            )
            Spacer(Modifier.width(20.dp))
            Box(
                modifier = Modifier.pressable(0.96f) {
                    when {
                        isThisArtist && playingNow -> SongPlayer.pause()
                        isThisArtist -> SongPlayer.play()
                        else -> onPlayFirst()
                    }
                }
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(AppAccent),
                contentAlignment = Alignment.Center,
            ) {
                PlayPauseIcon(
                    playing = isThisArtist && playingNow,
                    contentDescription = if (isThisArtist && playingNow) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                    tint = Color.Black,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

@Composable
internal fun ArtistLikedSongsRow(
    navController: NavController,
    artistId: String,
    displayName: String,
    likedCount: Int,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
            .clickable { navController.navigate(likedByArtistRoute(artistId, displayName)) }
            .padding(16.dp, 8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(4.dp)).background(LIKED_ICON_BRUSH),
        ) {
            Icon(Icons.Default.Favorite, contentDescription = null, tint = AppText, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.artist_liked_songs), color = AppText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                pluralStringResource(R.plurals.artist_liked_songs_count, likedCount, likedCount, displayName),
                color = AppText.copy(alpha = 0.7f),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun ArtistPopularTrackRow(
    item: ArtistTrackUi,
    index: Int,
    artistViewModel: ArtistViewModel,
    saved: Boolean,
    onToggleSaved: (Boolean) -> Unit,
    onMore: () -> Unit,
    onPlay: () -> Unit,
) {
    val song = item.song
    val titleColor = if (song.id == artistViewModel.currentSongId.value) AppAccent else AppText
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .secondaryClick(onMore)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClick = onMore,
                onClick = onPlay,
            )
            .padding(16.dp, 6.dp),
    ) {
        Text(
            text = "${index + 1}",
            color = AppText.copy(alpha = 0.7f),
            fontSize = 15.sp,
            modifier = Modifier.width(24.dp),
        )
        GlideImage(
            modifier = Modifier
                .padding(8.dp, 0.dp, 12.dp, 0.dp)
                .size(48.dp)
                .clip(RoundedCornerShape(4.dp)),
            model = song.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = song.title, color = titleColor, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (song.explicit) { ExplicitBadge(); Spacer(Modifier.width(6.dp)) }
                Text(
                    text = item.playcount?.let { groupedCount(it) } ?: song.singer,
                    color = AppText.copy(alpha = 0.7f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (saved) {
            LikeButton(liked = true, size = 22.dp) { onToggleSaved(false) }
            Spacer(Modifier.width(16.dp))
        }
        Icon(
            Icons.Default.MoreVert,
            contentDescription = stringResource(R.string.content_description_context_menu),
            tint = AppText.copy(alpha = 0.7f),
            modifier = Modifier.pressable(0.96f) { onMore() }.size(24.dp),
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ArtistAboutCard(overview: ArtistOverviewModel) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(AppText.copy(alpha = 0.06f)),
    ) {
        Column {
            if (overview.avatarImage.isNotBlank()) {
                GlideImage(
                    modifier = Modifier.fillMaxWidth().height(200.dp),
                    model = overview.avatarImage,
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    contentDescription = "",
                )
            }
            overview.monthlyListeners?.let {
                Text(
                    text = stringResource(R.string.monthly_listeners_text, groupedCount(it)),
                    color = AppText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(14.dp, 12.dp, 14.dp, 4.dp),
                )
            }
            Text(
                text = rememberLinkedText(overview.biography.orEmpty(), AppAccent),
                color = AppMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(14.dp, 4.dp, 14.dp, 16.dp),
            )
        }
    }
}

@Composable
internal fun ArtistSectionHeader(title: String) {
    Text(
        text = title,
        color = AppText,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 8.dp),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ArtistReleaseCard(album: AlbumsModel, onClick: () -> Unit) {
    Column(
        modifier = Modifier.pressable(0.96f) { onClick() }.width(140.dp).padding(4.dp),
    ) {
        GlideImage(
            modifier = Modifier.size(132.dp).clip(RoundedCornerShape(6.dp)),
            model = album.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Spacer(Modifier.height(6.dp))
        Text(text = album.name, color = AppText, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = album.year.ifBlank { album.artists }.let { if (album.year.isNotBlank()) "${album.year} • Album" else it },
            color = AppMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ArtistReleaseRow(album: AlbumsModel, showFullDate: Boolean = false, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.pressable(0.96f) { onClick() }.fillMaxWidth().padding(16.dp, 6.dp),
    ) {
        GlideImage(
            modifier = Modifier.size(88.dp).clip(RoundedCornerShape(4.dp)),
            model = album.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = album.name, color = AppText, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val kind = when (album.type.uppercase()) {
                "SINGLE" -> stringResource(R.string.album_type_single)
                "EP" -> stringResource(R.string.album_type_ep)
                "COMPILATION" -> stringResource(R.string.album_type_compilation)
                "" -> ""
                else -> stringResource(R.string.album_type_album)
            }
            val dateText = if (showFullDate) album.formattedReleaseDate() else album.year
            Text(
                text = listOf(dateText, kind).filter { it.isNotBlank() }.joinToString(" • "),
                color = AppMuted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
internal fun ArtistShowAllButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier.pressable(0.96f) { onClick() }
            .padding(16.dp, 10.dp, 16.dp, 4.dp)
            .clip(RoundedCornerShape(20.dp))
            .border(1.dp, Color.Gray, RoundedCornerShape(20.dp))
            .padding(20.dp, 8.dp),
    ) {
        Text(text = stringResource(R.string.composer_section_button_show_all), color = AppText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun RelatedArtistCard(artist: ArtistsModel, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.pressable(0.96f) { onClick() }.width(130.dp).padding(4.dp),
    ) {
        GlideImage(
            modifier = Modifier.size(122.dp).clip(CircleShape),
            model = artist.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Spacer(Modifier.height(6.dp))
        Text(text = artist.name, color = AppText, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text = stringResource(R.string.artist_subtitle), color = AppMuted, fontSize = 11.sp)
    }
}
