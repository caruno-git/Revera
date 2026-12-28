/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlin.math.abs

private val JamControlShape = RoundedCornerShape(8.dp)
private val JamInlineTagShape = RoundedCornerShape(6.dp)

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
    val s = LocalReveraStrings.current
    val isLight = nowPlayingIsLightSurface(palette)
    var joinInput by remember { mutableStateOf("") }
    val cardTitle = when {
        !jam.active -> if (s.isRussian) "\u0421\u043E\u0432\u043C\u0435\u0441\u0442\u043D\u043E\u0435 \u043F\u0440\u043E\u0441\u043B\u0443\u0448\u0438\u0432\u0430\u043D\u0438\u0435" else "Listen Together"
        jam.mode == DesktopJamMode.REVERA_ROOM -> if (s.isRussian) "\u041A\u043E\u043C\u043D\u0430\u0442\u0430 Revera" else "Revera Room"
        jam.mode == DesktopJamMode.SPOTIFY_MIRROR -> "Spotify Mirror"
        else -> "Spotify Jam"
    }
    val modeLabel = when (jam.mode) {
        DesktopJamMode.REVERA_ROOM -> if (s.isRussian) "\u041A\u043E\u043C\u043D\u0430\u0442\u0430 Revera" else "Revera Room"
        DesktopJamMode.SPOTIFY_MIRROR -> "Spotify Mirror"
        DesktopJamMode.SPOTIFY_JAM -> "Spotify Jam"
        DesktopJamMode.NONE -> null
    }
    val statusLabel = when {
        jam.active && jam.isHost -> if (s.isRussian) "\u0412\u0435\u0434\u0443\u0449\u0438\u0439" else "Hosting"
        jam.active -> if (s.isRussian) "\u0412 \u044D\u0444\u0438\u0440\u0435" else "Joined"
        else -> if (s.isRussian) "\u0413\u043E\u0442\u043E\u0432\u043E" else "Ready"
    }

    Surface(
        color = nowPlayingCardFill(palette),
        shape = NowPlayingCardShape,
        border = if (palette.isAmoled || palette.isImmersive) BorderStroke(0.5.dp, nowPlayingCardHairline(palette)) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Group,
                        contentDescription = null,
                        tint = if (jam.active) palette.accent else palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(cardTitle, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (jam.active && modeLabel != null) JamTag(label = modeLabel, isLight = isLight)
                    Text(statusLabel, color = if (jam.active) palette.accent else palette.textSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                }
            }

            val jamError = jam.error
            if (!jamError.isNullOrBlank()) {
                SidePanelInlineErrorBanner(
                    message = if (s.isRussian) {
                        "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0441\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u0441\u043E\u0432\u043C\u0435\u0441\u0442\u043D\u0443\u044E \u0441\u0435\u0441\u0441\u0438\u044E. \u041F\u043E\u043F\u0440\u043E\u0431\u0443\u0439\u0442\u0435 \u0435\u0449\u0451 \u0440\u0430\u0437."
                    } else {
                        "Could not sync the listening session. Please try again."
                    },
                )
            }

            if (jam.active) {
                ActiveJamSection(jam, services, busy, isLight, onLeaveJam, onEndJam, onSetMirrorEnabled, onSetGuestControl, onCopyInvite)
            } else {
                IdleJamSection(
                    canHostSpotifyJam = jam.canHostSpotifyJam,
                    busy = busy,
                    isLight = isLight,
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
    isLight: Boolean,
    onLeaveJam: () -> Unit,
    onEndJam: () -> Unit,
    onSetMirrorEnabled: (Boolean) -> Unit,
    onSetGuestControl: (Boolean) -> Unit,
    onCopyInvite: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val stripFill = if (isLight) Color.Black.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.05f)
    val showSyncRow = !jam.syncStatus.isNullOrBlank() ||
        jam.mode == DesktopJamMode.SPOTIFY_MIRROR ||
        (jam.mode == DesktopJamMode.REVERA_ROOM && !jam.isHost)

    if (showSyncRow) {
        val showDrift = !jam.isHost && (jam.mirroringLocally || jam.mode == DesktopJamMode.REVERA_ROOM)
        Row(
            modifier = Modifier.fillMaxWidth().clip(JamControlShape).background(stripFill).padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = jam.syncStatus?.takeIf { it.isNotBlank() } ?: if (s.isRussian) "\u0421\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437\u0438\u0440\u043E\u0432\u0430\u043D\u043E" else "Synced",
                color = palette.textPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (showDrift) {
                Text(
                    text = formatSyncDrift(jam.syncDriftMs),
                    color = if (abs(jam.syncDriftMs) <= 150L) palette.accent else palette.textSecondary,
                    style = LocalTextStyle.current.copy(
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = DesktopTabularNumsFeature,
                    ),
                )
            }
        }
    }

    val inviteUrl = jam.inviteUrl?.takeIf { it.isNotBlank() }
    if (inviteUrl != null) {
        Row(
            modifier = Modifier.fillMaxWidth().clip(JamControlShape).background(stripFill).padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(inviteUrl, color = palette.textSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            JamCopyButton(isLight = isLight, onClick = { onCopyInvite(inviteUrl) })
        }
    }

    if (!jam.isHost && (jam.mode == DesktopJamMode.SPOTIFY_JAM || jam.mode == DesktopJamMode.SPOTIFY_MIRROR)) {
        DesktopSectionToggleRow(
            title = if (s.isRussian) "\u041B\u043E\u043A\u0430\u043B\u044C\u043D\u043E\u0435 \u0432\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u0435\u0434\u0435\u043D\u0438\u0435" else "Local Audio Mirror",
            subtitle = if (s.isRussian) {
                "\u0418\u0433\u0440\u0430\u0442\u044C \u0442\u0440\u0435\u043A \u0432\u0435\u0434\u0443\u0449\u0435\u0433\u043E \u0441\u0438\u043D\u0445\u0440\u043E\u043D\u043D\u043E \u043D\u0430 \u044D\u0442\u043E\u043C \u043A\u043E\u043C\u043F\u044C\u044E\u0442\u0435\u0440\u0435"
            } else {
                "Play the host track in sync on this desktop"
            },
            checked = jam.mirroringLocally,
            onCheckedChange = onSetMirrorEnabled,
            enabled = !busy,
        )
    }

    if (jam.mode == DesktopJamMode.REVERA_ROOM && jam.isHost) {
        DesktopSectionToggleRow(
            title = if (s.isRussian) "\u0423\u043F\u0440\u0430\u0432\u043B\u0435\u043D\u0438\u0435 \u0434\u043B\u044F \u0433\u043E\u0441\u0442\u0435\u0439" else "Guest Playback Controls",
            subtitle = if (s.isRussian) {
                "\u0420\u0430\u0437\u0440\u0435\u0448\u0438\u0442\u044C \u0443\u0447\u0430\u0441\u0442\u043D\u0438\u043A\u0430\u043C \u0441\u0442\u0430\u0432\u0438\u0442\u044C \u043F\u0430\u0443\u0437\u0443, \u043F\u0435\u0440\u0435\u043C\u0430\u0442\u044B\u0432\u0430\u0442\u044C \u0438 \u0434\u043E\u0431\u0430\u0432\u043B\u044F\u0442\u044C \u0442\u0440\u0435\u043A\u0438"
            } else {
                "Allow members to pause, seek, skip, and queue"
            },
            checked = jam.allowGuestControl,
            onCheckedChange = onSetGuestControl,
            enabled = !busy,
        )
    }

    if (jam.members.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = if (s.isRussian) "\u0423\u0447\u0430\u0441\u0442\u043D\u0438\u043A\u0438 (${jam.members.size})" else "Members (${jam.members.size})",
                color = palette.textSecondary,
                style = TextStyle(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = DesktopTabularNumsFeature,
                ),
            )
            jam.members.forEach { member -> JamMemberRow(member = member, services = services, isLight = isLight) }
        }
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val isRoom = jam.mode == DesktopJamMode.REVERA_ROOM
        JamActionButton(
            label = when {
                isRoom && s.isRussian -> "\u041F\u043E\u043A\u0438\u043D\u0443\u0442\u044C \u043A\u043E\u043C\u043D\u0430\u0442\u0443"
                isRoom -> "Leave Room"
                s.isRussian -> "\u0412\u044B\u0439\u0442\u0438 \u0438\u0437 Jam"
                else -> "Leave Jam"
            },
            emphasized = false,
            enabled = !busy,
            isLight = isLight,
            onClick = onLeaveJam,
        )
        if (jam.isHost) {
            JamActionButton(
                label = when {
                    isRoom && s.isRussian -> "\u0417\u0430\u0432\u0435\u0440\u0448\u0438\u0442\u044C"
                    isRoom -> "End Room"
                    s.isRussian -> "\u0417\u0430\u0432\u0435\u0440\u0448\u0438\u0442\u044C Jam"
                    else -> "End Jam"
                },
                emphasized = true,
                enabled = !busy,
                isLight = isLight,
                onClick = onEndJam,
            )
        }
    }
}

@Composable
private fun IdleJamSection(
    canHostSpotifyJam: Boolean,
    busy: Boolean,
    isLight: Boolean,
    joinInput: String,
    onJoinInputChange: (String) -> Unit,
    onStartReveraRoom: () -> Unit,
    onStartSpotifyJam: () -> Unit,
    onSubmitJoin: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val trackFocus = rememberDesktopTextInputFocusCallback()
    var inputFocused by remember { mutableStateOf(false) }
    val inputBg = if (isLight) Color.Black.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.05f)
    val inputRim = if (isLight) Color.Black.copy(alpha = 0.14f) else palette.border

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        JamActionButton(
            label = when {
                busy && s.isRussian -> "\u0417\u0430\u043F\u0443\u0441\u043A…"
                busy -> "Starting…"
                s.isRussian -> "\u0421\u043E\u0437\u0434\u0430\u0442\u044C \u043A\u043E\u043C\u043D\u0430\u0442\u0443"
                else -> "Create Room"
            },
            emphasized = true,
            enabled = !busy,
            isLight = isLight,
            onClick = onStartReveraRoom,
        )
        if (canHostSpotifyJam) {
            JamActionButton(
                label = if (s.isRussian) "\u041D\u0430\u0447\u0430\u0442\u044C Spotify Jam" else "Start Spotify Jam",
                emphasized = false,
                enabled = !busy,
                isLight = isLight,
                onClick = onStartSpotifyJam,
            )
        }
    }

    if (!canHostSpotifyJam) {
        Text(
            text = if (s.isRussian) {
                "\u0421\u043E\u0437\u0434\u0430\u0439\u0442\u0435 \u043A\u043E\u043C\u043D\u0430\u0442\u0443 Revera \u0434\u043B\u044F \u0441\u0438\u043D\u0445\u0440\u043E\u043D\u043D\u043E\u0433\u043E \u043F\u0440\u043E\u0441\u043B\u0443\u0448\u0438\u0432\u0430\u043D\u0438\u044F \u0441 \u0434\u0440\u0443\u0437\u044C\u044F\u043C\u0438 \u0438\u043B\u0438 \u0432\u0441\u0442\u0430\u0432\u044C\u0442\u0435 \u0441\u0441\u044B\u043B\u043A\u0443-\u043F\u0440\u0438\u0433\u043B\u0430\u0448\u0435\u043D\u0438\u0435 \u043D\u0438\u0436\u0435."
            } else {
                "Create a Revera Room for synced playback with friends, or paste an invite link below."
            },
            color = palette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
    }

    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .clip(JamControlShape)
                .background(inputBg)
                .border(width = if (inputFocused) 2.dp else 0.5.dp, color = if (inputFocused) palette.accent else inputRim, shape = JamControlShape)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (joinInput.isEmpty()) {
                Text(
                    text = if (s.isRussian) "\u0421\u0441\u044B\u043B\u043A\u0430-\u043F\u0440\u0438\u0433\u043B\u0430\u0448\u0435\u043D\u0438\u0435 \u0438\u043B\u0438 \u043A\u043E\u0434 \u043A\u043E\u043C\u043D\u0430\u0442\u044B…" else "Invite link or room code…",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
                    .semantics {
                        contentDescription = if (s.isRussian) "\u0421\u0441\u044B\u043B\u043A\u0430-\u043F\u0440\u0438\u0433\u043B\u0430\u0448\u0435\u043D\u0438\u0435 \u0438\u043B\u0438 \u043A\u043E\u0434 \u043A\u043E\u043C\u043D\u0430\u0442\u044B" else "Join invite link or room code"
                    }
                    .onFocusChanged { state ->
                        inputFocused = state.isFocused
                        trackFocus(state.isFocused)
                    },
            )
        }
        JamActionButton(
            label = if (s.isRussian) "\u0412\u043E\u0439\u0442\u0438" else "Join",
            emphasized = false,
            enabled = !busy && joinInput.isNotBlank(),
            isLight = isLight,
            onClick = onSubmitJoin,
        )
    }
}

@Composable
private fun JamActionButton(
    label: String,
    emphasized: Boolean,
    enabled: Boolean,
    isLight: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bg = when {
        emphasized && isLight -> if (hovered && enabled) Color(0xFF27272E) else Color(0xFF141418)
        emphasized -> if (hovered && enabled) Color.White.copy(alpha = 0.88f) else Color.White
        isLight -> if (hovered && enabled) Color.Black.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.06f)
        else -> if (hovered && enabled) Color.White.copy(alpha = 0.13f) else Color.White.copy(alpha = 0.08f)
    }
    val textColor = when {
        emphasized && isLight -> Color.White
        emphasized -> Color(0xFF101014)
        else -> palette.textPrimary
    }

    // Draw focus outline outside clip bounds so accent ring stays clear on light buttons.
    val focusOutlineMod = if (showFocus) {
        Modifier.drawBehind {
            val gap = 2.dp.toPx()
            val radius = 10.dp.toPx()
            drawRoundRect(
                color = palette.accent,
                topLeft = Offset(-gap, -gap),
                size = Size(size.width + gap * 2f, size.height + gap * 2f),
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(width = 2.dp.toPx()),
            )
        }
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .height(34.dp)
            .alpha(if (enabled) 1f else 0.44f)
            .then(focusOutlineMod)
            .clip(JamControlShape)
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.96f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .semantics { role = Role.Button }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = textColor, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun JamCopyButton(isLight: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)
    val hoverBg = if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.10f)

    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(JamControlShape)
            .background(if (hovered) hoverBg else Color.Transparent)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, JamControlShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .hoverable(interaction)
            .reveraPressable(pressedScale = 0.94f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics { role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.ContentCopy,
            contentDescription = s.t("hero.copy_link"),
            tint = if (hovered) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun JamTag(label: String, isLight: Boolean) {
    val palette = LocalReveraPalette.current
    val bg = if (isLight) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.08f)
    Box(
        modifier = Modifier.clip(JamInlineTagShape).background(bg).padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = palette.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun JamMemberRow(member: DesktopJamMember, services: DesktopAppServices, isLight: Boolean) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val avatar = rememberDesktopArtwork(coverUrl = member.avatarUrl, services = services)
    val initial = member.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(modifier = Modifier.size(28.dp).clip(CircleShape).background(palette.surfaceHover), contentAlignment = Alignment.Center) {
            if (avatar != null) {
                Image(bitmap = avatar, contentDescription = member.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(initial, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Text(member.name, color = palette.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (member.isHost) JamTag(label = if (s.isRussian) "\u0412\u0435\u0434\u0443\u0449\u0438\u0439" else "Host", isLight = isLight)
    }
}

private fun formatSyncDrift(driftMs: Long): String = when {
    driftMs == 0L -> "0 ms"
    driftMs > 0L -> "+$driftMs ms"
    else -> "$driftMs ms"
}
