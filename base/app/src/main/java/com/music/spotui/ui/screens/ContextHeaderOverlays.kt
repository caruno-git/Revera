package com.music.spotui.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.PlaylistMember
import app.myspoti.engine.R
import com.music.spotui.data.api.InviteLinks
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.LookSheet
import com.music.spotui.ui.components.ProfileAvatar
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.navigation.profileRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.headerTint
import com.music.spotui.ui.theme.tone

@Composable
internal fun ContextPinnedTopBar(
    listState: LazyListState,
    tint: Color,
    title: String,
    navController: NavController,
) {
    val barAlpha = remember(listState) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f else {
                val h = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: return@derivedStateOf 0f
                ((listState.firstVisibleItemScrollOffset - h * 0.6f) / (h * 0.2f)).coerceIn(0f, 1f)
            }
        }
    }
    val barShown by remember(listState) { derivedStateOf { barAlpha.value > 0f } }
    if (barShown) Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = barAlpha.value }
            .background(headerTint(tint, 0.45f))
            .statusBarsPadding()
            .height(56.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp).wideClickable(horizontal = 8.dp, vertical = 8.dp) { navController.navigateUp() }.size(40.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.accessibility_navigate_back), tint = AppText)
        }
        Text(
            title,
            color = AppText,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).padding(end = 56.dp).titleMarquee(iterations = 3),
        )
    }
}

@Composable
internal fun BoxScope.ContextInviteBanner(
    p: ContextPageModel,
    vm: ContextViewModel,
    context: Context,
) {
    val invite by InviteLinks.pending.collectAsState()
    var joining by remember { mutableStateOf(false) }
    val offered = invite?.takeIf { p.type == "playlist" && it.uri == p.uri && !vm.editableContext.value }
    if (offered != null) Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(start = 16.dp, end = 16.dp, bottom = bottomBarsSpace())
            .clip(RoundedCornerShape(12.dp))
            .background(tone(0xFF282828))
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Text(stringResource(R.string.playlist_invite_banner), color = AppText, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Button(
            enabled = !joining,
            colors = ButtonDefaults.buttonColors(containerColor = AppAccent, contentColor = Color.Black),
            onClick = {
                joining = true
                InviteLinks.join(context, offered, p) { ok ->
                    joining = false
                    if (ok) {
                        vm.editableContext.value = true
                        vm.contextSaved.value = true
                        SongPlayer.library[p.uri] = true
                        vm.reload()
                        Toast.makeText(context, context.getString(R.string.playlist_invite_joined), Toast.LENGTH_SHORT).show()
                    }
                }
            },
        ) { Text(stringResource(R.string.playlist_invite_join), fontWeight = FontWeight.Bold) }
    }
}

/** The people of a collaborative playlist: owner first, then collaborators; a tap opens a profile. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MembersSheet(
    members: List<PlaylistMember>,
    navController: NavController,
    ownPlaylist: Boolean,
    me: String?,
    canLeave: Boolean,
    /** Owner: [collaborator] true/false changes the member's level, null removes the member. */
    onChange: (PlaylistMember, Boolean?) -> Unit,
    onLeave: () -> Unit,
    onDismiss: () -> Unit,
) {
    LookSheet(onDismissRequest = onDismiss, containerColor = tone(0xFF282828)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                stringResource(R.string.playlist_members_title),
                color = AppText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 12.dp),
            )
            members.forEach { m ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable {
                        onDismiss()
                        navController.navigate(profileRoute(m.username, m.name))
                    }.padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    ProfileAvatar(m.imageUrl, m.name, 44.dp)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(m.name, color = AppText, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            stringResource(
                                when {
                                    m.isOwner -> R.string.playlist_member_owner
                                    m.isCollaborator -> R.string.playlist_member_collab
                                    else -> R.string.playlist_member_listener
                                },
                            ),
                            color = AppMuted,
                            fontSize = 13.sp,
                        )
                    }
                    val ownRow = canLeave && me != null && m.username == me
                    if (!m.isOwner && (ownPlaylist || ownRow)) {
                        var open by remember { mutableStateOf(false) }
                        Box {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = null,
                                tint = AppText,
                                modifier = Modifier.size(40.dp).clip(CircleShape).clickable { open = true }.padding(8.dp),
                            )
                            DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = tone(0xFF282828)) {
                                @Composable
                                fun item(label: Int, action: () -> Unit) = DropdownMenuItem(
                                    text = { Text(stringResource(label), color = AppText) },
                                    onClick = { open = false; action() },
                                )
                                if (ownPlaylist) {
                                    if (m.isCollaborator) item(R.string.playlist_member_remove_collab) { onChange(m, false) }
                                    else item(R.string.playlist_member_make_collab) { onChange(m, true) }
                                    item(R.string.playlist_member_remove) { onChange(m, null) }
                                } else item(R.string.playlist_leave) { onLeave() }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val LIKED_COVER_BRUSH = Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9)))

/** The Liked Songs artwork: purple-to-blue gradient with a white heart. */
@Composable
internal fun LikedCover(modifier: Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(LIKED_COVER_BRUSH),
    ) {
        Icon(Icons.Default.Favorite, contentDescription = null, tint = AppText, modifier = Modifier.fillMaxWidth(0.4f).aspectRatio(1f))
    }
}
