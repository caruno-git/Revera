/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.reveraPressable
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val LIKED_SONGS_URI = "spotify:collection:tracks"

private val ButtonShape = RoundedCornerShape(10.dp)
private val InputShape = RoundedCornerShape(10.dp)
private val FilterChipShape = RoundedCornerShape(8.dp)

@Composable
internal fun DesktopPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val container by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surfaceRaised
            hovered -> palette.accent.copy(alpha = 0.88f)
            else -> palette.accent
        },
        animationSpec = tween(140),
        label = "primaryBtnBg",
    )
    val content = if (enabled) palette.onAccent else palette.textMuted

    Surface(
        shape = ButtonShape,
        color = container,
        contentColor = content,
        modifier = modifier
            .height(38.dp)
            .reveraPressable(pressedScale = 0.96f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .hoverable(interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(7.dp))
            }
            Text(label, color = content, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun DesktopSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val textColor = when {
        !enabled -> palette.textMuted
        destructive -> palette.destructive
        else -> palette.textPrimary
    }
    val container by animateColorAsState(
        targetValue = when {
            !enabled -> Color.White.copy(alpha = 0.04f)
            destructive && hovered -> palette.destructive.copy(alpha = 0.24f)
            destructive -> palette.destructive.copy(alpha = 0.14f)
            hovered -> Color.White.copy(alpha = 0.16f)
            else -> Color.White.copy(alpha = 0.09f)
        },
        animationSpec = tween(140),
        label = "secondaryBtnBg",
    )
    val surfaceMod = Modifier
        .clip(ButtonShape)
        .background(container)
        .border(1.dp, palette.border, ButtonShape)

    Row(
        modifier = modifier
            .height(38.dp)
            .reveraPressable(pressedScale = 0.96f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .then(surfaceMod)
            .hoverable(interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = textColor, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(label, color = textColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun DesktopFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
    shape: Shape = FilterChipShape,
    onRemove: (() -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val selectedInk = Color(0xFF0A0A0D)
    val bg by animateColorAsState(
        targetValue = when {
            selected && hovered -> Color(0xFFEBEBF0)
            selected -> Color.White
            hovered -> Color.White.copy(alpha = 0.16f)
            else -> Color.White.copy(alpha = 0.09f)
        },
        animationSpec = tween(140),
        label = "filterPillBg",
    )
    val textColor = if (selected) selectedInk else palette.textPrimary
    val pillSurface = Modifier.clip(shape).background(bg)

    Row(
        modifier = modifier
            .reveraPressable(pressedScale = 0.96f, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .then(pillSurface)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(start = 15.dp, end = if (onRemove != null) 8.dp else 15.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count != null) {
            Text(
                text = count.toString(),
                color = if (selected) selectedInk.copy(alpha = 0.78f) else palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .reveraPressable(pressedScale = 0.90f, liteGpuMode = palette.liteGpuMode, onClick = onRemove)
                    .clip(CircleShape)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = DesktopReveraIcons.Close,
                    contentDescription = "Remove $label",
                    tint = if (selected) selectedInk else palette.textSecondary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
internal fun DesktopFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
) {
    DesktopFilterPill(label = label, selected = selected, onClick = onClick, modifier = modifier, count = count)
}

@Composable
internal fun DesktopSearchInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "Find in list…",
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onSubmit: () -> Unit = {},
    onClear: () -> Unit = { onValueChange("") },
) {
    val palette = LocalReveraPalette.current
    var focused by remember { mutableStateOf(false) }
    val displayPlaceholder = placeholder.replace("...", "…")
    val accessibleLabel = displayPlaceholder.trimEnd('…', '.', ' ').ifBlank { "Filter list" }
    val fillColor by animateColorAsState(
        targetValue = if (focused) palette.surfaceHover else Color.White.copy(alpha = 0.09f),
        animationSpec = tween(140),
        label = "searchInputBg",
    )
    val baseModifier = if (focusRequester != null) modifier.focusRequester(focusRequester) else modifier
    val inputSurface = Modifier.clip(InputShape).background(fillColor)

    Row(
        modifier = baseModifier
            .height(42.dp)
            .then(inputSurface)
            .then(if (focused) Modifier.border(1.5.dp, palette.accent.copy(alpha = 0.85f), InputShape) else Modifier)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = DesktopReveraIcons.Search,
            contentDescription = null,
            tint = if (focused) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(displayPlaceholder, color = palette.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = LocalTextStyle.current.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                ),
                cursorBrush = SolidColor(palette.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = accessibleLabel }
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown) {
                            when (event.key) {
                                Key.Enter, Key.NumPadEnter -> {
                                    onSubmit()
                                    true
                                }
                                Key.Escape -> if (value.isNotEmpty()) {
                                    onClear()
                                    true
                                } else {
                                    false
                                }
                                else -> false
                            }
                        } else {
                            false
                        }
                    },
            )
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            DesktopIconButton(icon = DesktopReveraIcons.Close, contentDescription = "Clear search", onClick = onClear, size = 26.dp)
        }
    }
}

@Composable
internal fun DesktopSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = palette.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
internal fun DesktopIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    enabled: Boolean = true,
    size: Dp = 34.dp,
    iconSize: Dp = 18.dp,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val effectiveTint = when {
        !enabled -> palette.textMuted
        tint != null -> tint
        hovered -> palette.textPrimary
        else -> palette.textSecondary
    }
    Box(
        modifier = modifier
            .size(size)
            .reveraPressable(pressedScale = 0.92f, enabled = enabled, liteGpuMode = palette.liteGpuMode, onClick = onClick)
            .clip(CircleShape)
            .background(if (hovered && enabled) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = effectiveTint, modifier = Modifier.size(iconSize))
    }
}

@Composable
internal fun DesktopStatusTag(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(label, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun desktopScrollbarStyle(palette: DesktopUiPalette): ScrollbarStyle = ScrollbarStyle(
    minimalHeight = 36.dp,
    thickness = 6.dp,
    shape = CircleShape,
    hoverDurationMillis = 150,
    unhoverColor = Color.White.copy(alpha = 0.14f),
    hoverColor = palette.textSecondary.copy(alpha = 0.58f),
)

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.ROOT, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.ROOT, "%.1f MB", mb)
    return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0)
}

internal fun formatCompactCount(count: Long): String = when {
    count >= 1_000_000_000L -> String.format(Locale.ROOT, "%.1fB", count / 1_000_000_000.0)
    count >= 1_000_000L -> String.format(Locale.ROOT, "%.1fM", count / 1_000_000.0)
    count >= 1_000L -> String.format(Locale.ROOT, "%.1fK", count / 1_000.0)
    else -> count.toString()
}

internal fun copyToDesktopClipboard(text: String): Boolean {
    if (text.isEmpty()) return false
    return try {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        true
    } catch (_: Exception) {
        false
    }
}

private val LOG_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

internal fun formatLogTimestamp(timestampMs: Long): String {
    if (timestampMs <= 0L) return "--:--:--"
    return Instant.ofEpochMilli(timestampMs).atZone(ZoneId.systemDefault()).format(LOG_TIME_FORMATTER)
}

internal fun mediaKindLabel(kind: MediaKind): String = when (kind) {
    MediaKind.TRACK -> "Track"
    MediaKind.ALBUM -> "Album"
    MediaKind.ARTIST -> "Artist"
    MediaKind.PLAYLIST -> "Playlist"
    MediaKind.SHOW -> "Podcast"
    MediaKind.EPISODE -> "Episode"
    MediaKind.AUDIOBOOK -> "Audiobook"
    MediaKind.CHAPTER -> "Chapter"
    MediaKind.USER -> "Profile"
    MediaKind.GENRE -> "Genre"
    MediaKind.COLLECTION -> "Collection"
    MediaKind.FOLDER -> "Folder"
    MediaKind.UNKNOWN -> "Item"
}

internal fun accountModeLabel(mode: DesktopAccountMode): String = when (mode) {
    DesktopAccountMode.SPOTIFY -> "Spotify"
    DesktopAccountMode.YTMUSIC -> "YouTube Music"
    DesktopAccountMode.NONE -> "No-Account Mode"
}

internal fun mediaItemToTrack(item: DesktopMediaItem): DesktopAudioTrack = DesktopAudioTrack(
    id = item.uri,
    uri = item.uri,
    title = item.title,
    artist = item.subtitle.orEmpty(),
    coverUrl = item.imageUrl,
    durationMs = item.durationMs,
    source = item.source,
)

internal fun downloadItemToTrack(item: DesktopDownloadItem): DesktopAudioTrack = DesktopAudioTrack(
    id = item.trackId,
    uri = item.uri,
    title = item.title,
    artist = item.artist,
    album = item.album,
    durationMs = item.durationMs,
    coverUrl = item.coverUrl,
    source = DesktopTrackSource.DOWNLOAD,
    sourceExtensionId = item.sourceId,
    localPath = item.outputPath,
)

internal suspend fun openMediaItem(
    item: DesktopMediaItem,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    when {
        item.uri == LIKED_SONGS_URI -> navigator.navigate(
            DesktopRoute.ContextDetail(uri = LIKED_SONGS_URI, kind = MediaKind.PLAYLIST, titleHint = "Liked Songs"),
        )
        item.kind == MediaKind.TRACK || item.kind == MediaKind.EPISODE -> services.playback.play(mediaItemToTrack(item))
        else -> navigator.navigate(DesktopRoute.ContextDetail(uri = item.uri, kind = item.kind, titleHint = item.title))
    }
}

internal suspend fun playMediaItem(
    item: DesktopMediaItem,
    services: DesktopAppServices,
) {
    if (item.kind == MediaKind.TRACK || item.kind == MediaKind.EPISODE) {
        services.playback.play(mediaItemToTrack(item))
    } else {
        services.playback.playContext(item.uri)
    }
}
