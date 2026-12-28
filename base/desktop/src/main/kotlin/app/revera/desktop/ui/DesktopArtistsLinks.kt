/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val ArtistLinkFocusShape = RoundedCornerShape(4.dp)
private const val ARTIST_RESOLVE_TIMEOUT_MS = 2_000L

@Immutable
data class DesktopTrackArtistEntry(
    val name: String,
    val uri: String?,
)

/**
 * Splits a track's artists into individual entries so every contributor can be hovered and opened
 * independently. Preserves commas inside single artist names when [DesktopAudioTrack.artists]
 * already contains multiple structured entries.
 */
fun parseDesktopTrackArtists(track: DesktopAudioTrack): List<DesktopTrackArtistEntry> {
    val rawNames = if (track.artists.size > 1) {
        track.artists
    } else {
        val source = track.artists.firstOrNull()?.takeIf { it.isNotBlank() } ?: track.artist
        source.split(", ")
    }
    val cleaned = rawNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (cleaned.isEmpty()) return emptyList()
    val primaryUri = track.primaryArtistUri?.takeIf { it.isNotBlank() }
    return cleaned.mapIndexed { index, name ->
        DesktopTrackArtistEntry(
            name = name,
            uri = if (index == 0) primaryUri else null,
        )
    }
}

suspend fun openDesktopTrackArtist(
    entry: DesktopTrackArtistEntry,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    exitFullscreen: Boolean = false,
) {
    if (exitFullscreen) {
        navigator.setImmersiveFullscreen(false)
    }
    val knownUri = entry.uri?.takeIf { it.isNotBlank() }
    if (knownUri != null) {
        navigator.navigate(DesktopRoute.ContextDetail(knownUri, MediaKind.ARTIST, entry.name))
        return
    }
    val savedMatch = services.library.savedArtists.value.firstOrNull {
        it.title.trim().equals(entry.name, ignoreCase = true)
    }
    if (savedMatch != null) {
        navigator.navigate(DesktopRoute.ContextDetail(savedMatch.uri, MediaKind.ARTIST, savedMatch.title))
        return
    }
    val resolvedMatch = try {
        withTimeoutOrNull(ARTIST_RESOLVE_TIMEOUT_MS) {
            services.library.search(entry.name)
            val candidates = services.library.searchState.value.artists
            candidates.firstOrNull { it.title.trim().equals(entry.name, ignoreCase = true) }
                ?: candidates.firstOrNull { normalizeArtistLookupKey(it.title) == normalizeArtistLookupKey(entry.name) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    if (resolvedMatch != null) {
        navigator.navigate(DesktopRoute.ContextDetail(resolvedMatch.uri, MediaKind.ARTIST, resolvedMatch.title))
    } else {
        navigator.navigate(DesktopRoute.Search(initialQuery = entry.name))
    }
}

private fun normalizeArtistLookupKey(value: String): String =
    value.trim().lowercase().replace(Regex("\\s+"), " ")

/**
 * Renders a track's artists on a single line where each artist has independent hover, underline,
 * focus, and navigation behavior, separated by plain non-underlined ", " text.
 */
@Composable
fun DesktopClickableArtistsRow(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    color: Color,
    hoverColor: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight = FontWeight.Normal,
    separatorColor: Color = color,
    shadow: Shadow? = null,
    enabled: Boolean = true,
    exitFullscreen: Boolean = false,
    fallbackText: String = "",
    onArtistClick: ((DesktopTrackArtistEntry) -> Unit)? = null,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val entries = remember(track.artist, track.artists, track.primaryArtistUri) {
        parseDesktopTrackArtists(track)
    }

    if (entries.isEmpty()) {
        if (fallbackText.isNotBlank()) {
            Text(
                text = fallbackText,
                color = color,
                style = TextStyle(
                    fontSize = fontSize,
                    lineHeight = lineHeight,
                    fontWeight = fontWeight,
                    shadow = shadow,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = modifier,
            )
        }
        return
    }

    if (!enabled) {
        Text(
            text = entries.joinToString(", ") { it.name },
            color = color,
            style = TextStyle(
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = fontWeight,
                shadow = shadow,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }

    SingleLineSequentialRow(modifier = modifier) {
        entries.forEachIndexed { index, entry ->
            if (index > 0) {
                Text(
                    text = ", ",
                    color = separatorColor,
                    style = TextStyle(
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        fontWeight = fontWeight,
                        shadow = shadow,
                    ),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            val interaction = remember(entry.name, entry.uri) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            var focused by remember(entry.name, entry.uri) { mutableStateOf(false) }
            val showFocus = isKeyboardFocusVisible(focused)
            val openLabel = strings.tf("player.open_artist", entry.name)
            Text(
                text = entry.name,
                color = if (hovered || showFocus) hoverColor else color,
                style = TextStyle(
                    fontSize = fontSize,
                    lineHeight = lineHeight,
                    fontWeight = fontWeight,
                    textDecoration = if (hovered) TextDecoration.Underline else TextDecoration.None,
                    shadow = shadow,
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .onFocusChanged { focused = it.isFocused }
                    .clip(ArtistLinkFocusShape)
                    .then(if (showFocus) Modifier.border(2.dp, palette.accent, ArtistLinkFocusShape) else Modifier)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics { contentDescription = openLabel }
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                    ) {
                        if (onArtistClick != null) {
                            onArtistClick(entry)
                        } else {
                            scope.launch {
                                openDesktopTrackArtist(
                                    entry = entry,
                                    services = services,
                                    navigator = navigator,
                                    exitFullscreen = exitFullscreen,
                                )
                            }
                        }
                    },
            )
        }
    }
}

/**
 * Measures children strictly left-to-right within the remaining max width on a single row so the
 * last visible artist ellipsizes cleanly instead of overflowing or pushing adjacent badges.
 */
@Composable
private fun SingleLineSequentialRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val maxW = constraints.maxWidth
        var remaining = maxW
        val placeables = ArrayList<Placeable>(measurables.size)
        var totalWidth = 0
        var maxHeight = constraints.minHeight
        for (measurable in measurables) {
            if (remaining <= 0) break
            val childConstraints = constraints.copy(minWidth = 0, maxWidth = remaining)
            val placeable = measurable.measure(childConstraints)
            if (placeable.width == 0 && remaining < maxW) break
            placeables.add(placeable)
            totalWidth += placeable.width
            if (placeable.height > maxHeight) maxHeight = placeable.height
            remaining = (maxW - totalWidth).coerceAtLeast(0)
        }
        val layoutWidth = totalWidth.coerceIn(constraints.minWidth, maxW)
        val layoutHeight = maxHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(layoutWidth, layoutHeight) {
            var x = 0
            for (placeable in placeables) {
                val y = (layoutHeight - placeable.height) / 2
                placeable.placeRelative(x, y)
                x += placeable.width
            }
        }
    }
}
