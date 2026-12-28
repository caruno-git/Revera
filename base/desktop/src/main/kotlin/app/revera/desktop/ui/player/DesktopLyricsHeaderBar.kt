/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.ReveraGlyphSwap

private val HeaderBarShape = RoundedCornerShape(10.dp)
private val ProviderMenuShape = RoundedCornerShape(10.dp)

@Composable
internal fun LyricsControlHeader(
    activeProviderLabel: String,
    selectedProvider: String?,
    availableProviders: List<String>,
    syncBadge: String?,
    translationEnabled: Boolean,
    translating: Boolean,
    canShare: Boolean,
    sharedRecently: Boolean,
    canRefresh: Boolean,
    transparent: Boolean,
    onSelectProvider: (String?) -> Unit,
    onToggleTranslation: () -> Unit,
    onShare: () -> Unit,
    onRefresh: () -> Unit,
    wordSyncEnabled: Boolean = true,
    wordSyncAvailable: Boolean = true,
    onToggleWordSync: (() -> Unit)? = null,
    aiTranslationActive: Boolean = false,
    romanizationEnabled: Boolean = false,
    onToggleRomanization: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    var menuExpanded by remember { mutableStateOf(false) }

    val useImmersiveSurface = transparent || palette.isImmersive
    val barBg = if (useImmersiveSurface) Color.White.copy(alpha = 0.06f) else palette.surface
    val barBorder = if (useImmersiveSurface) palette.glassEdge else if (palette.isAmoled) palette.border else Color.Transparent

    val wordSyncBase = if (s.isRussian) "\u041F\u043E\u0441\u043B\u043E\u0432\u043D\u0430\u044F \u0441\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437\u0430\u0446\u0438\u044F" else "Word-by-word sync"
    val wordSyncTooltip = buildString {
        append(s.t("panel.lyrics_word_sync", default = wordSyncBase))
        if (!syncBadge.isNullOrBlank()) {
            append(" (")
            append(syncBadge)
            append(")")
        } else if (!wordSyncAvailable) {
            append(" (")
            append(s.t("panel.lyrics_badge_plain", default = if (s.isRussian) "\u0422\u0435\u043A\u0441\u0442" else "Plain"))
            append(")")
        }
    }
    val translateTooltip = if (translationEnabled) {
        s.t("panel.lyrics_translate_hide")
    } else {
        s.t("panel.lyrics_translate_show")
    }
    val romanizationTooltip = s.t(
        "panel.lyrics_romanization",
        default = if (s.isRussian) "\u0422\u0440\u0430\u043D\u0441\u043B\u0438\u0442\u0435\u0440\u0430\u0446\u0438\u044F" else "Romanization",
    )
    val copyTooltip = if (sharedRecently) {
        s.t("panel.lyrics_copied")
    } else {
        s.t("panel.lyrics_copy", default = if (s.isRussian) "\u0421\u043A\u043E\u043F\u0438\u0440\u043E\u0432\u0430\u0442\u044C \u0442\u0435\u043A\u0441\u0442" else "Copy lyrics")
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(HeaderBarShape)
                .background(barBg)
                .then(if (barBorder != Color.Transparent) Modifier.border(0.5.dp, barBorder, HeaderBarShape) else Modifier)
                .padding(horizontal = 6.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                LyricsProviderTriggerButton(
                    label = activeProviderLabel,
                    expanded = menuExpanded,
                    pinned = selectedProvider != null,
                    enabled = availableProviders.isNotEmpty(),
                    monochrome = useImmersiveSurface,
                    contentDescription = s.t("panel.lyrics_auto_provider"),
                    controlSize = 32.dp,
                    onClick = { menuExpanded = true },
                )
                LyricsProviderDropdown(
                    expanded = menuExpanded,
                    selectedProvider = selectedProvider,
                    availableProviders = availableProviders,
                    onDismiss = { menuExpanded = false },
                    onSelectProvider = onSelectProvider,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (onToggleWordSync != null) {
                    LyricsTonalActionButton(
                        tooltip = wordSyncTooltip,
                        active = wordSyncEnabled,
                        enabled = true,
                        monochrome = useImmersiveSurface,
                        controlSize = 32.dp,
                        onClick = onToggleWordSync,
                    ) { tint ->
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                LyricsTonalActionButton(
                    tooltip = translateTooltip,
                    active = translationEnabled,
                    enabled = true,
                    loading = translating,
                    monochrome = useImmersiveSurface,
                    trailingLabel = if (aiTranslationActive) "AI" else null,
                    controlSize = 32.dp,
                    onClick = onToggleTranslation,
                ) { tint ->
                    Icon(
                        imageVector = DesktopReveraIcons.TranslateLyrics,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(16.dp),
                    )
                }

                if (onToggleRomanization != null) {
                    LyricsTonalActionButton(
                        tooltip = romanizationTooltip,
                        active = romanizationEnabled,
                        enabled = true,
                        monochrome = useImmersiveSurface,
                        controlSize = 32.dp,
                        onClick = onToggleRomanization,
                    ) { tint ->
                        Text(
                            text = "\u0100",
                            color = tint,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }

            LyricsControlDivider(monochrome = useImmersiveSurface)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                LyricsTonalActionButton(
                    tooltip = copyTooltip,
                    active = sharedRecently,
                    enabled = canShare,
                    monochrome = useImmersiveSurface,
                    controlSize = 32.dp,
                    onClick = onShare,
                ) { tint ->
                    ReveraGlyphSwap(targetState = sharedRecently, liteGpuMode = palette.liteGpuMode) { copied ->
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }

                LyricsTonalActionButton(
                    tooltip = s.t("panel.lyrics_refresh"),
                    active = false,
                    enabled = canRefresh,
                    monochrome = useImmersiveSurface,
                    controlSize = 32.dp,
                    onClick = onRefresh,
                ) { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun LyricsProviderDropdown(
    expanded: Boolean,
    selectedProvider: String?,
    availableProviders: List<String>,
    onDismiss: () -> Unit,
    onSelectProvider: (String?) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val s = LocalReveraStrings.current
    val menuBg = if (palette.isImmersive) palette.glassFill.copy(alpha = 0.94f) else palette.surfaceRaised
    val menuBorder = if (palette.isImmersive) palette.glassEdge else palette.border

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = menuBg,
        shape = ProviderMenuShape,
        border = BorderStroke(0.5.dp, menuBorder),
    ) {
        val isAuto = selectedProvider == null
        DropdownMenuItem(
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            text = {
                Text(
                    text = s.t("panel.lyrics_auto_provider"),
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (isAuto) FontWeight.SemiBold else FontWeight.Normal,
                )
            },
            trailingIcon = if (isAuto) {
                {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(15.dp),
                    )
                }
            } else {
                null
            },
            onClick = {
                onDismiss()
                onSelectProvider(null)
            },
        )
        HorizontalDivider(color = palette.separator, thickness = 0.5.dp)
        availableProviders.forEach { provider ->
            val selected = selectedProvider != null && provider.equals(selectedProvider, ignoreCase = true)
            DropdownMenuItem(
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                text = {
                    Text(
                        text = lyricsProviderLabel(provider),
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
                trailingIcon = if (selected) {
                    {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                } else {
                    null
                },
                onClick = {
                    onDismiss()
                    onSelectProvider(provider)
                },
            )
        }
    }
}

internal fun lyricsProviderLabel(id: String): String = when (id.lowercase()) {
    "spotify" -> "Spotify"
    "amll" -> "AMLL"
    "betterlyrics" -> "BetterLyrics"
    "lyricsplus" -> "LyricsPlus"
    "lrcred" -> "lrc.red"
    "kugou" -> "Kugou"
    "lrclib" -> "LRCLIB"
    "netease" -> "NetEase"
    "genius" -> "Genius"
    else -> id
}
