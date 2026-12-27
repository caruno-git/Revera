/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback

/** Single short welcome headline. */
@Composable
internal fun WelcomeRotatingHeadline(
    liteGpuMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    Text(
        text = strings.t("welcome.lead"),
        color = palette.textPrimary,
        fontSize = if (liteGpuMode) 28.sp else 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth(),
    )
}

/**
 * Lets the user choose how Spotify audio plays right on the login screen:
 * - Premium: native Spotify (`librespot` 320 kbps · 0 MB browser RAM)
 * - Free: lightweight Spotify TV (`vidaa` · 128 kbps AAC) inside slim Chromium
 */
@Composable
internal fun WelcomeSpotifyPlanSelector(
    useSpotifyTv: Boolean,
    onSelectTv: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Spotify Account Plan",
            color = palette.textSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WelcomePlanTile(
                title = "Premium",
                subtitle = "Native Spotify · 320k",
                icon = Icons.Rounded.Bolt,
                selected = !useSpotifyTv,
                onClick = { onSelectTv(false) },
                modifier = Modifier.weight(1f),
            )
            WelcomePlanTile(
                title = "Free (TV App)",
                subtitle = "Spotify TV · 128k AAC",
                icon = Icons.Rounded.Tv,
                selected = useSpotifyTv,
                onClick = { onSelectTv(true) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun WelcomePlanTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        selected -> palette.accent.copy(alpha = 0.16f)
        hovered -> Color.White.copy(alpha = 0.06f)
        else -> palette.surface
    }
    val border = if (selected) palette.accent else palette.border
    Row(
        modifier = modifier
            .clip(WelcomeCardShape)
            .background(bg)
            .border(1.dp, border, WelcomeCardShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) palette.accent else palette.textSecondary,
            modifier = Modifier.size(16.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = palette.textSecondary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun WelcomeSessionPasteSection(
    mode: DesktopAccountMode,
    cookieText: String,
    busy: Boolean,
    errorMessage: String?,
    onCookieChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenHelper: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val trackFocus = rememberDesktopTextInputFocusCallback()
    val isYtm = mode == DesktopAccountMode.YTMUSIC
    val title = if (isYtm) "YouTube Music Session" else "Spotify Session (sp_dc)"
    val hint = if (isYtm) {
        "Open music.youtube.com in any browser, copy your Cookie header (SAPISID) or JSON export, and paste here."
    } else {
        "Open open.spotify.com in any browser (F12 → Cookies → sp_dc), or submit in the opened helper tab."
    }
    val placeholder = if (isYtm) "Paste Cookie header or JSON..." else "Paste sp_dc value or Cookie header..."

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomeCardShape)
            .background(palette.surface)
            .border(1.dp, palette.border, WelcomeCardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Key, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            CompactActionChip(label = strings.t("common.cancel"), onClick = onDismiss)
        }
        Text(
            text = hint,
            color = palette.textSecondary,
            fontSize = 11.sp,
            lineHeight = 16.sp,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .clip(WelcomeButtonShape)
                .background(palette.page)
                .border(1.dp, palette.border, WelcomeButtonShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            if (cookieText.isEmpty()) {
                Text(
                    text = placeholder,
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            BasicTextField(
                value = cookieText,
                onValueChange = onCookieChange,
                textStyle = TextStyle(
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { trackFocus(it.isFocused) },
            )
        }
        if (!errorMessage.isNullOrBlank()) {
            Text(text = errorMessage, color = palette.destructive, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactActionChip(
                label = if (busy) "..." else "Connect",
                icon = Icons.Rounded.Key,
                onClick = { if (!busy && cookieText.isNotBlank()) onSubmit() },
            )
            CompactActionChip(
                label = "Browser Helper",
                icon = Icons.Rounded.OpenInBrowser,
                onClick = onOpenHelper,
            )
        }
    }
}

/**
 * 1-click Spotify TV (`spotify.com/pair`) confirmation card shown right on the welcome screen —
 * no DevTools F12 or manual `sp_dc` cookie copying required.
 */
@Composable
internal fun WelcomeSpotifyTvPairCard(
    userCode: String,
    verificationUrl: String,
    forFreeTvPlayback: Boolean,
    codeCopied: Boolean,
    onOpenPairUrl: () -> Unit,
    onCopyCode: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomeCardShape)
            .background(palette.surface)
            .border(1.dp, palette.accent.copy(alpha = 0.65f), WelcomeCardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Tv, contentDescription = null, tint = palette.accent, modifier = Modifier.size(17.dp))
            Text(
                text = if (forFreeTvPlayback) "Spotify TV Sign-In (128k AAC)" else "Spotify Sign-In",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = palette.accent)
        }
        Text(
            text = "Click Agree on spotify.com/pair in your browser. Revera finishes signing in automatically.",
            color = palette.textSecondary,
            fontSize = 11.sp,
            lineHeight = 16.sp,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(WelcomeButtonShape)
                .background(palette.page)
                .border(1.dp, palette.border, WelcomeButtonShape)
                .padding(vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = userCode,
                color = palette.accent,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 4.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactActionChip(
                label = "Open spotify.com/pair",
                icon = Icons.Rounded.OpenInBrowser,
                onClick = onOpenPairUrl,
            )
            CompactActionChip(
                label = if (codeCopied) "Copied" else "Copy Code",
                icon = Icons.Rounded.ContentCopy,
                onClick = onCopyCode,
            )
            CompactActionChip(
                label = strings.t("common.cancel"),
                onClick = onCancel,
            )
        }
    }
}
