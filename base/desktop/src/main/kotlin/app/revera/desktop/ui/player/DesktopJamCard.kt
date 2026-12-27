/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopJamMember
import app.revera.desktop.contracts.DesktopJamMode
import app.revera.desktop.contracts.DesktopJamSnapshot
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import kotlin.math.abs

@Composable
internal fun DesktopJamCard(
    jam: DesktopJamSnapshot,
    services: DesktopAppServices,
    busy: Boolean,
    onStartReveraRoom: () -> Unit,
    onStartSpotifyJam: () -> Unit,
    onJoinJam: (String) -> Unit,
    onLeaveJam: () -> Unit,
    onEndJam: () -> Unit,
    onSetMirrorEnabled: (Boolean) -> Unit,
    onSetGuestControl: (Boolean) -> Unit,
    onCopyInvite: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    var joinInput by remember { mutableStateOf("") }
    val cardTitle = when {
        !jam.active -> "Jam & Revera Rooms"
        jam.mode == DesktopJamMode.REVERA_ROOM -> "Revera Room"
        jam.mode == DesktopJamMode.SPOTIFY_MIRROR -> "Spotify Mirror"
        else -> "Spotify Jam"
    }
    val modeBadge = when (jam.mode) {
        DesktopJamMode.REVERA_ROOM -> "Revera Room"
        DesktopJamMode.SPOTIFY_MIRROR -> "Spotify Mirror"
        DesktopJamMode.SPOTIFY_JAM -> "Spotify Jam"
        DesktopJamMode.NONE -> null
    }
    val statusLabel = when {
        jam.active && jam.isHost -> "Hosting"
        jam.active -> "Joined"
        else -> "Ready"
    }

    Surface(
        color = palette.surfaceRaised.copy(alpha = 0.78f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, if (jam.active) palette.accent.copy(alpha = 0.6f) else palette.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Group, contentDescription = null, tint = if (jam.active) palette.accent else palette.textSecondary, modifier = Modifier.size(16.dp))
                    Text(cardTitle, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (jam.active && modeBadge != null) JamBadge(label = modeBadge)
                    Text(statusLabel, color = if (jam.active) palette.accent else palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            val jamError = jam.error
            if (!jamError.isNullOrBlank()) {
                Text(jamError, color = palette.destructive, fontSize = 11.sp, lineHeight = 16.sp)
            }

            if (jam.active) {
                ActiveJamSection(jam, services, busy, onLeaveJam, onEndJam, onSetMirrorEnabled, onSetGuestControl, onCopyInvite)
            } else {
                IdleJamSection(
                    canHostSpotifyJam = jam.canHostSpotifyJam,
                    busy = busy,
                    joinInput = joinInput,
                    onJoinInputChange = { joinInput = it },
                    onStartReveraRoom = onStartReveraRoom,
                    onStartSpotifyJam = onStartSpotifyJam,
                    onSubmitJoin = {
                        val trimmed = joinInput.trim()
                        if (trimmed.isNotEmpty()) {
                            onJoinJam(trimmed)
                            joinInput = ""
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ActiveJamSection(
    jam: DesktopJamSnapshot,
    services: DesktopAppServices,
    busy: Boolean,
    onLeaveJam: () -> Unit,
    onEndJam: () -> Unit,
    onSetMirrorEnabled: (Boolean) -> Unit,
    onSetGuestControl: (Boolean) -> Unit,
    onCopyInvite: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val showSyncRow = !jam.syncStatus.isNullOrBlank() ||
        jam.mode == DesktopJamMode.SPOTIFY_MIRROR ||
        (jam.mode == DesktopJamMode.REVERA_ROOM && !jam.isHost)

    if (showSyncRow) {
        val showDrift = !jam.isHost && (jam.mirroringLocally || jam.mode == DesktopJamMode.REVERA_ROOM)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .background(palette.page)
                .border(1.dp, palette.border, RoundedCornerShape(4.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = jam.syncStatus?.takeIf { it.isNotBlank() } ?: "Synced",
                color = palette.textPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (showDrift) {
                Text(
                    text = formatSyncDrift(jam.syncDriftMs),
                    color = if (abs(jam.syncDriftMs) <= 150L) palette.accent else palette.textSecondary,
                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                )
            }
        }
    }

    val inviteUrl = jam.inviteUrl?.takeIf { it.isNotBlank() }
    if (inviteUrl != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .background(palette.page)
                .border(1.dp, palette.border, RoundedCornerShape(4.dp))
                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(inviteUrl, color = palette.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            DesktopIconButton(Icons.Rounded.ContentCopy, contentDescription = "Copy invite link", onClick = { onCopyInvite(inviteUrl) }, size = 26.dp, iconSize = 15.dp)
        }
    }

    if (!jam.isHost && (jam.mode == DesktopJamMode.SPOTIFY_JAM || jam.mode == DesktopJamMode.SPOTIFY_MIRROR)) {
        DesktopSectionToggleRow(
            title = "Local Audio Mirror",
            subtitle = "Play the host track in sync on this desktop",
            checked = jam.mirroringLocally,
            onCheckedChange = onSetMirrorEnabled,
            enabled = !busy,
        )
    }

    if (jam.mode == DesktopJamMode.REVERA_ROOM && jam.isHost) {
        DesktopSectionToggleRow(
            title = "Guest Playback Controls",
            subtitle = "Allow members to pause, seek, skip, and queue",
            checked = jam.allowGuestControl,
            onCheckedChange = onSetGuestControl,
            enabled = !busy,
        )
    }

    if (jam.members.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Members (${jam.members.size})", color = palette.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            jam.members.forEach { member -> JamMemberRow(member = member, services = services) }
        }
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val isRoom = jam.mode == DesktopJamMode.REVERA_ROOM
        DesktopDspActionButton(label = if (isRoom) "Leave Room" else "Leave Jam", enabled = !busy, onClick = onLeaveJam)
        if (jam.isHost) {
            DesktopDspActionButton(label = if (isRoom) "End Room" else "End Jam", emphasized = true, enabled = !busy, onClick = onEndJam)
        }
    }
}

@Composable
private fun IdleJamSection(
    canHostSpotifyJam: Boolean,
    busy: Boolean,
    joinInput: String,
    onJoinInputChange: (String) -> Unit,
    onStartReveraRoom: () -> Unit,
    onStartSpotifyJam: () -> Unit,
    onSubmitJoin: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val trackFocus = rememberDesktopTextInputFocusCallback()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        DesktopDspActionButton(label = if (busy) "Starting..." else "Create Revera Room", emphasized = true, enabled = !busy, onClick = onStartReveraRoom)
        if (canHostSpotifyJam) {
            DesktopDspActionButton(label = "Start Spotify Jam", enabled = !busy, onClick = onStartSpotifyJam)
        }
    }

    if (!canHostSpotifyJam) {
        Text(
            text = "Create a Revera Room for free synced playback, or paste a Spotify Jam or Room invite below.",
            color = palette.textMuted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
        )
    }

    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(32.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(palette.page)
                .border(1.dp, palette.border, RoundedCornerShape(4.dp))
                .padding(horizontal = 9.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (joinInput.isEmpty()) {
                Text("Spotify Jam link, token, or revera://jam...", color = palette.textMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = joinInput,
                onValueChange = onJoinInputChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (!busy && joinInput.isNotBlank()) onSubmitJoin() }),
                textStyle = TextStyle(fontFamily = LocalTextStyle.current.fontFamily, color = palette.textPrimary, fontSize = 12.sp),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { trackFocus(it.isFocused) },
            )
        }
        DesktopDspActionButton(label = "Join", enabled = !busy && joinInput.isNotBlank(), onClick = onSubmitJoin)
    }
}

@Composable
private fun JamBadge(label: String) {
    val palette = LocalReveraPalette.current
    Surface(
        color = palette.accent.copy(alpha = 0.16f),
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.45f)),
    ) {
        Text(label, color = palette.accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
private fun JamMemberRow(member: DesktopJamMember, services: DesktopAppServices) {
    val palette = LocalReveraPalette.current
    val avatar = rememberDesktopArtwork(coverUrl = member.avatarUrl, services = services)
    val initial = member.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier.size(26.dp).clip(CircleShape).background(palette.surfaceHover).border(1.dp, palette.border, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (avatar != null) {
                Image(bitmap = avatar, contentDescription = member.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(initial, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Text(member.name, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (member.isHost) JamBadge(label = "Host")
    }
}

private fun formatSyncDrift(driftMs: Long): String = when {
    driftMs == 0L -> "0 ms"
    driftMs > 0L -> "+$driftMs ms"
    else -> "$driftMs ms"
}
