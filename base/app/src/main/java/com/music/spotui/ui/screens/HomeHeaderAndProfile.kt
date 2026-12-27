package com.music.spotui.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.api.BadgeClient
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.HomeFacet
import com.music.spotui.data.entity.HomeSubChips
import com.music.spotui.data.preferences.HideAudiobooksPref
import com.music.spotui.di.Graph
import com.music.spotui.di.SessionActions
import com.music.spotui.di.YtmRuntime
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.components.AboutSheet
import com.music.spotui.ui.components.AccountsSheet
import com.music.spotui.ui.components.CommunityMenuButton
import com.music.spotui.ui.components.ProfileAvatar
import com.music.spotui.ui.components.SupporterSheet
import com.music.spotui.ui.components.UserBadgesRow
import com.music.spotui.ui.components.switchAccountDetail
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone

/** Spotify-style top row: profile avatar on the left (opens profile sheet), then the filter pills. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun HomeHeaderRow(
    navController: NavController,
    facet: String,
    facets: List<HomeFacet> = emptyList(),
    onFacet: (String) -> Unit,
) {
    var showProfile by remember { mutableStateOf(false) }
    if (showProfile) HomeProfileSheet(onOpen = { route -> showProfile = false; navController.navigate(route) }) { showProfile = false }
    val context = LocalContext.current
    LaunchedEffect(Unit) { ProfileCache.ensure(context) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val avatarUrl = ProfileCache.imageUrl
        val initial = ProfileCache.name?.trim()?.firstOrNull()?.uppercase() ?: "•"
        Box(
            modifier = Modifier
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { showProfile = true }
                .padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE8622C)),
            ) {
                if (avatarUrl != null) {
                    GlideImage(
                        model = avatarUrl,
                        contentScale = ContentScale.Crop,
                        contentDescription = stringResource(R.string.recently_played_user_profile),
                        modifier = Modifier.size(34.dp),
                    )
                } else {
                    Text(
                        text = initial,
                        color = Color.Black,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        WhatsNewBell { navController.navigate(Routes.WhatsNew.route) }
        Box(
            modifier = Modifier
                .padding(vertical = 10.dp)
                .size(width = 1.dp, height = 22.dp)
                .background(tone(0xFF3E3E3E)),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        ) {
            val labels = mapOf(
                "music-chip" to stringResource(R.string.recents_content_filter_music),
                "podcasts-chip" to stringResource(R.string.ad_category_title_podcasts),
                "audiobooks-chip" to stringResource(R.string.audiobooks_title),
            )
            if (YtmRuntime.chosen) {
                HomePill(stringResource(R.string.filter_chip_all_label), selected = facet.isEmpty()) { onFacet("") }
                facets.forEach { chip -> HomePill(chip.label, selected = chip.id == facet) { onFacet(chip.id) } }
            } else if (facet.isEmpty()) {
                HomePill(stringResource(R.string.filter_chip_all_label), selected = true) {}
                HomePill(labels.getValue("music-chip")) { onFacet("music-chip") }
                if (Features.PODCASTS && !YtmRuntime.chosen) {
                    HomePill(labels.getValue("podcasts-chip")) { onFacet("podcasts-chip") }
                }
                if (!HideAudiobooksPref.on) {
                    HomePill(labels.getValue("audiobooks-chip")) { onFacet("audiobooks-chip") }
                }
            } else {
                val parent = HomeSubChips.parentOf(facet) ?: facet
                val subs = HomeSubChips.byParent[parent].orEmpty()
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.clip(CircleShape).background(tone(0xFF2A2A2A)).clickable { onFacet("") }.padding(8.dp),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.filter_chip_all_label),
                        tint = AppText,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    HomePill(
                        labels[parent].orEmpty(),
                        selected = true,
                        shape = if (subs.isEmpty()) RoundedCornerShape(50) else JoinedStart,
                    ) { onFacet(parent) }
                    subs.forEachIndexed { i, (id, label) ->
                        val shown = remember(id) { MutableTransitionState(false).apply { targetState = true } }
                        AnimatedVisibility(
                            visibleState = shown,
                            enter = expandHorizontally(expandFrom = Alignment.Start) + fadeIn(),
                        ) {
                            HomePill(label, selected = facet == id, shape = if (i == subs.lastIndex) JoinedEnd else RoundedCornerShape(4.dp)) { onFacet(id) }
                        }
                    }
                }
            }
        }
        IconButton(onClick = { navController.navigate(Routes.Friends.route) }) {
            Icon(
                painterResource(R.drawable.ic_friends_big),
                contentDescription = stringResource(R.string.friends_title),
                tint = AppText,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

private val JoinedStart = RoundedCornerShape(topStartPercent = 50, bottomStartPercent = 50, topEndPercent = 15, bottomEndPercent = 15)
private val JoinedEnd = RoundedCornerShape(topStartPercent = 15, bottomStartPercent = 15, topEndPercent = 50, bottomEndPercent = 50)

@Composable
private fun HomePill(label: String, selected: Boolean = false, shape: Shape = RoundedCornerShape(50), onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) AppAccent else tone(0xFF2A2A2A))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(text = label, color = if (selected) Color.Black else AppText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

/** The bell beside the avatar: opens "What's New". */
@Composable
private fun WhatsNewBell(onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(end = 10.dp, top = 10.dp, bottom = 10.dp)
            .size(34.dp),
    ) {
        Icon(
            Icons.Outlined.Notifications,
            contentDescription = stringResource(R.string.whats_new_title),
            tint = AppText,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun ProfileMenuRow(title: String, detail: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(title, color = AppText, fontSize = 16.sp)
        Text(detail, color = AppMuted, fontSize = 12.sp)
    }
}

/** Profile sheet behind the avatar: account name and sign-out (in the Web Player). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeProfileSheet(onOpen: (route: String) -> Unit = {}, onDismiss: () -> Unit) {
    val name = ProfileCache.name.orEmpty()
    val avatar = ProfileCache.imageUrl
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = tone(0xFF282828),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
                .verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
        ) {
            val myId = ProfileCache.id
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
                    .clickable(enabled = myId != null) { myId?.let { onOpen(profileRoute(it, name)) } }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                ProfileAvatar(url = avatar, name = name, size = 48.dp)
                Text(
                    name.ifBlank { stringResource(R.string.spotify_account) },
                    color = AppText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 14.dp).weight(1f, fill = false),
                )
                UserBadgesRow(BadgeClient.myState, Modifier.padding(start = 10.dp))
            }
            if (myId != null) Text(
                stringResource(R.string.view_profile),
                color = AppMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(start = 82.dp, bottom = 4.dp),
            )
            HorizontalDivider(color = tone(0xFF3E3E3E), modifier = Modifier.padding(vertical = 8.dp))
            ProfileMenuRow(stringResource(R.string.settings_title), stringResource(R.string.settings_detail)) { onOpen(Routes.Settings.route) }
            ProfileMenuRow(stringResource(R.string.recap_title), stringResource(R.string.recap_detail)) { onOpen(Routes.Recap.route) }
            ProfileMenuRow(stringResource(R.string.recents_title), stringResource(R.string.recents_detail)) { onOpen(Routes.Recent.route) }
            val extRegistry by Extensions.registry.collectAsState()
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(Routes.Extensions.route) }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.extensions_title), color = AppText, fontSize = 16.sp)
                    val installed = extRegistry.extensions
                    Text(
                        if (installed.isEmpty()) stringResource(R.string.extensions_row_detail)
                        else stringResource(R.string.extensions_row_count, installed.size, installed.count { it.enabled }),
                        color = AppMuted,
                        fontSize = 12.sp,
                    )
                }
                Icon(Icons.Filled.Extension, null, tint = AppMuted, modifier = Modifier.padding(start = 12.dp).size(22.dp))
            }
            ProfileMenuRow(stringResource(R.string.account_page_title), stringResource(R.string.account_page_detail)) {
                onDismiss()
                AccountBrowser.open(Graph.app, AccountBrowser.ACCOUNT_URL)
            }
            CommunityMenuButton()
            var perks by remember { mutableStateOf(false) }
            if (perks) SupporterSheet(onDismiss = { perks = false })
            ProfileMenuRow(stringResource(R.string.badge_sheet_title), stringResource(R.string.badge_row_detail)) { perks = true }
            var about by remember { mutableStateOf(false) }
            if (about) AboutSheet(onDismiss = { about = false })
            ProfileMenuRow(stringResource(R.string.creator_biography_section_title), stringResource(R.string.about_detail)) { about = true }
            var accounts by remember { mutableStateOf(false) }
            if (accounts) AccountsSheet(onDismiss = { accounts = false }, onLeave = { accounts = false; onDismiss() })
            ProfileMenuRow(stringResource(R.string.accounts_switch_row), switchAccountDetail()) { accounts = true }
            Text(
                stringResource(R.string.connect_device_menu_logout),
                color = AppText,
                fontSize = 16.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onDismiss()
                        SessionActions.logout(Graph.app)
                    }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            )
        }
    }
}
