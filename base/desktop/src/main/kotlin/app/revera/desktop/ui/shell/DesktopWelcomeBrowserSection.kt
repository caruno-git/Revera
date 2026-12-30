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
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import app.revera.desktop.ui.look.isKeyboardFocusVisible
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
 * Lets the user choose between Spotify Premium and Free sign-in right on the welcome screen.
 */
@Composable
internal fun WelcomeSpotifyPlanSelector(
    useSpotifyTv: Boolean,
    onSelectTv: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val heading = if (strings.isRussian) {
        "\u0421\u043F\u043E\u0441\u043E\u0431 \u0432\u0445\u043E\u0434\u0430 \u0432 Spotify"
    } else {
        "Choose how to sign in to Spotify"
    }
    val premiumTitle = "Spotify Desktop"
    val premiumDesc = if (strings.isRussian) {
        "\u0412\u0445\u043E\u0434 \u0432 1 \u043A\u043B\u0438\u043A \u00B7 Premium 320 kbps \u0438 Free"
    } else {
        "1-click sign-in \u00B7 Premium 320 kbps & Free"
    }
    val freeTitle = "Spotify Free (TV)"
    val freeDesc = if (strings.isRussian) {
        "\u041F\u043E \u043A\u043E\u0434\u0443 \u043A\u0430\u043A \u043D\u0430 \u0422\u0412 \u00B7 \u0437\u0432\u0443\u043A \u0438\u0437 Spotify"
    } else {
        "Pair code like a TV \u00B7 built-in Spotify audio"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = heading,
            color = palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WelcomePlanTile(
                title = premiumTitle,
                subtitle = premiumDesc,
                icon = Icons.Rounded.Bolt,
                selected = !useSpotifyTv,
                onClick = { onSelectTv(false) },
                modifier = Modifier.weight(1f),
            )
            WelcomePlanTile(
                title = freeTitle,
                subtitle = freeDesc,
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
    var focused by remember { mutableStateOf(false) }
    val showFocus = isKeyboardFocusVisible(focused)

    val bg = when {
        selected -> palette.accent.copy(alpha = 0.14f)
        hovered -> palette.surfaceHover
        else -> palette.surface
    }
    val borderMod = when {
        showFocus -> Modifier.border(2.dp, palette.accent, WelcomeCardShape)
        selected -> Modifier.border(1.5.dp, palette.accent.copy(alpha = 0.72f), WelcomeCardShape)
        else -> Modifier
    }
    Row(
        modifier = modifier
            .clip(WelcomeCardShape)
            .background(bg)
            .then(borderMod)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { this.selected = selected }
            .pointerHoverIcon(PointerIcon.Hand)
            .reveraPressable(pressedScale = 0.98f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) palette.accent else palette.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = palette.textSecondary,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 2,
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
    var inputFocused by remember { mutableStateOf(false) }
    val trackFocus = rememberDesktopTextInputFocusCallback { inputFocused = it }
    val isYtm = mode == DesktopAccountMode.YTMUSIC
    val title = if (isYtm) {
        if (strings.isRussian) "\u0412\u0445\u043E\u0434 \u0432 YouTube Music" else "YouTube Music sign-in"
    } else {
        if (strings.isRussian) "\u0412\u0445\u043E\u0434 \u0447\u0435\u0440\u0435\u0437 \u0431\u0440\u0430\u0443\u0437\u0435\u0440" else "Browser & Cookie sign-in"
    }
    val hint = if (isYtm) {
        if (strings.isRussian) {
            "\u041E\u0442\u043A\u0440\u043E\u0439\u0442\u0435 music.youtube.com \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435, \u0441\u043A\u043E\u043F\u0438\u0440\u0443\u0439\u0442\u0435 \u0434\u0430\u043D\u043D\u044B\u0435 \u0441\u0435\u0441\u0441\u0438\u0438 \u0438 \u0432\u0441\u0442\u0430\u0432\u044C\u0442\u0435 \u0438\u0445 \u043D\u0438\u0436\u0435."
        } else {
            "Open music.youtube.com in your browser, copy your session details, and paste them below."
        }
    } else {
        if (strings.isRussian) {
            "\u041E\u0442\u043A\u0440\u043E\u0439\u0442\u0435 \u043F\u043E\u043C\u043E\u0449\u043D\u0438\u043A \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435 \u0438\u043B\u0438 \u0432\u0441\u0442\u0430\u0432\u044C\u0442\u0435 cookie sp_dc \u0438\u0437 open.spotify.com."
        } else {
            "Use the browser helper or paste your sp_dc session cookie from open.spotify.com."
        }
    }
    val placeholder = if (isYtm) {
        if (strings.isRussian) {
            "\u0412\u0441\u0442\u0430\u0432\u044C\u0442\u0435 Cookie \u0438\u043B\u0438 JSON..."
        } else {
            "Paste session cookie or JSON..."
        }
    } else {
        strings.t("welcome.browser_paste_hint")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomePanelShape)
            .background(palette.surface)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Key, contentDescription = null, tint = palette.accent, modifier = Modifier.size(17.dp))
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            CompactActionChip(label = strings.t("common.cancel"), onClick = onDismiss)
        }
        Text(
            text = hint,
            color = palette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .clip(WelcomeCardShape)
                .background(palette.page)
                .then(if (inputFocused) Modifier.border(2.dp, palette.accent, WelcomeCardShape) else Modifier)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (cookieText.isEmpty()) {
                Text(
                    text = placeholder,
                    color = palette.textMuted,
                    fontSize = 12.sp,
                )
            }
            BasicTextField(
                value = cookieText,
                onValueChange = onCookieChange,
                textStyle = TextStyle(
                    fontFamily = LocalTextStyle.current.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { trackFocus(it.isFocused) },
            )
        }
        if (!errorMessage.isNullOrBlank()) {
            Text(text = errorMessage, color = palette.destructive, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactActionChip(
                label = if (busy) "..." else strings.t("welcome.browser_connect"),
                icon = Icons.Rounded.Key,
                onClick = { if (!busy && cookieText.isNotBlank()) onSubmit() },
            )
            CompactActionChip(
                label = strings.t("welcome.browser_open_helper"),
                icon = Icons.Rounded.OpenInBrowser,
                onClick = onOpenHelper,
            )
        }
    }
}

/**
 * 1-click Spotify TV (`spotify.com/pair`) confirmation card shown on the welcome screen.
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
    val title = if (forFreeTvPlayback) {
        if (strings.isRussian) "\u0412\u0445\u043E\u0434 \u0447\u0435\u0440\u0435\u0437 Spotify TV" else "Spotify TV sign-in"
    } else {
        if (strings.isRussian) "\u041F\u043E\u0434\u0442\u0432\u0435\u0440\u0434\u0438\u0442\u0435 \u0432\u0445\u043E\u0434 \u0432 Spotify" else "Confirm Spotify sign-in"
    }
    val detail = if (strings.isRussian) {
        "\u041D\u0430\u0436\u043C\u0438\u0442\u0435 \u00AB\u041F\u0440\u0438\u043D\u044F\u0442\u044C\u00BB \u043D\u0430 spotify.com/pair \u0432 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0435. Revera \u0432\u043E\u0439\u0434\u0451\u0442 \u0430\u0432\u0442\u043E\u043C\u0430\u0442\u0438\u0447\u0435\u0441\u043A\u0438."
    } else {
        "Select Agree on spotify.com/pair in your browser. Revera will finish signing in automatically."
    }
    val openLabel = if (strings.isRussian) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u0441\u0442\u0440\u0430\u043D\u0438\u0446\u0443" else "Open pair page"
    val copyLabel = if (codeCopied) {
        if (strings.isRussian) "\u0421\u043A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u043D\u043E" else "Copied"
    } else {
        if (strings.isRussian) "\u0421\u043A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u043A\u043E\u0434" else "Copy code"
    }
    val cleanHost = verificationUrl.removePrefix("https://").removePrefix("http://").substringBefore('?')

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomePanelShape)
            .background(palette.surface)
            .border(1.dp, palette.accent.copy(alpha = 0.45f), WelcomePanelShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Tv, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = palette.accent)
        }
        Text(
            text = detail,
            color = palette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(WelcomeCardShape)
                .background(palette.page)
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = userCode,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = DesktopTabularNumsFeature),
                    color = palette.accent,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 4.sp,
                )
                if (cleanHost.isNotBlank()) {
                    Text(
                        text = cleanHost,
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactActionChip(
                label = openLabel,
                icon = Icons.Rounded.OpenInBrowser,
                onClick = onOpenPairUrl,
            )
            CompactActionChip(
                label = copyLabel,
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

/**
 * 1-click official Spotify Desktop OAuth confirmation card shown on the welcome screen.
 */
@Composable
internal fun WelcomeSpotifyDesktopAuthCard(
    authUrl: String,
    onOpenAuthUrl: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val title = if (strings.isRussian) "\u0412\u0445\u043E\u0434 \u0447\u0435\u0440\u0435\u0437 Spotify Desktop" else "Spotify Desktop sign-in"
    val detail = if (strings.isRussian) {
        "\u041F\u043E\u0434\u0442\u0432\u0435\u0440\u0434\u0438\u0442\u0435 \u0432\u0445\u043E\u0434 \u0432 \u043E\u0442\u043A\u0440\u044B\u0432\u0448\u0435\u043C\u0441\u044F \u043E\u043A\u043D\u0435 \u0431\u0440\u0430\u0443\u0437\u0435\u0440\u0430. Revera \u0437\u0430\u0432\u0435\u0440\u0448\u0438\u0442 \u0432\u0445\u043E\u0434 \u0430\u0432\u0442\u043E\u043C\u0430\u0442\u0438\u0447\u0435\u0441\u043A\u0438."
    } else {
        "Approve sign-in in your browser window. Revera will finish connecting automatically."
    }
    val openLabel = if (strings.isRussian) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u0441\u043D\u043E\u0432\u0430" else "Open browser again"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WelcomePanelShape)
            .background(palette.surface)
            .border(1.dp, palette.accent.copy(alpha = 0.45f), WelcomePanelShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Rounded.Bolt, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = palette.accent)
        }
        Text(
            text = detail,
            color = palette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (authUrl.isNotBlank()) {
                CompactActionChip(
                    label = openLabel,
                    icon = Icons.Rounded.OpenInBrowser,
                    onClick = onOpenAuthUrl,
                )
            }
            CompactActionChip(
                label = strings.t("common.cancel"),
                onClick = onCancel,
            )
        }
    }
}
