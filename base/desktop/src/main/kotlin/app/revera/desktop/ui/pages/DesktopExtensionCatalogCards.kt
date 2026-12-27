/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopCatalogEntryAction
import app.revera.desktop.contracts.DesktopExtensionCatalogEntry
import app.revera.desktop.contracts.DesktopExtensionRepoStatus
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import java.util.Locale

@Composable
internal fun CatalogSourcesStrip(
    repos: List<DesktopExtensionRepoStatus>,
    onRemoveRepo: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repos.forEach { repo ->
            val removable = !repo.official && !repo.community
            val hasError = !repo.error.isNullOrBlank() && repo.entryCount == 0
            val borderColor = if (hasError) palette.destructive.copy(alpha = 0.45f) else palette.border
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(palette.surface)
                    .border(1.dp, borderColor, RoundedCornerShape(4.dp))
                    .padding(start = 10.dp, end = if (removable) 4.dp else 10.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = repo.name,
                    color = if (hasError) palette.destructive else palette.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (hasError) "error" else "${repo.entryCount}",
                    color = if (hasError) palette.destructive else palette.textSecondary,
                    fontSize = 11.sp,
                )
                if (removable) {
                    DesktopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Remove ${repo.name}",
                        onClick = { onRemoveRepo(repo.url) },
                        size = 20.dp,
                        iconSize = 13.dp,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CatalogExtensionCard(
    entry: DesktopExtensionCatalogEntry,
    action: DesktopCatalogEntryAction,
    installing: Boolean,
    installedVersion: String?,
    services: DesktopAppServices,
    onInstall: () -> Unit,
    onOpenHomepage: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    val bitmap = rememberDesktopArtwork(
        coverUrl = entry.iconUrl,
        localPath = null,
        services = services,
        maxDimensionPx = 96,
    )
    val hiddenReason = entry.hiddenReason
    val badgeColor = when {
        entry.official -> palette.accent
        hiddenReason != null -> palette.destructive
        else -> palette.textSecondary
    }
    val badgeLabel = when {
        entry.official -> "Official"
        hiddenReason != null -> hiddenReason.replace('_', ' ')
        entry.community -> "Community"
        else -> entry.sourceName.ifBlank { "Custom Repo" }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(6.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(palette.surfaceRaised)
                .border(1.dp, palette.border, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = entry.name,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Extension,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = entry.name,
                    color = palette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = if (action == DesktopCatalogEntryAction.UPDATE && !installedVersion.isNullOrBlank()) {
                        "v$installedVersion -> v${entry.version}"
                    } else {
                        "v${entry.version}"
                    },
                    color = if (action == DesktopCatalogEntryAction.UPDATE) palette.accent else palette.textSecondary,
                    fontSize = 12.sp,
                )
                DesktopStatusTag(label = badgeLabel, color = badgeColor)
                val stars = entry.ratingStars
                if (stars != null && entry.ratingVotes > 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = Color(0xFFFFC107),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = String.format(Locale.ROOT, "%.1f (%d)", stars, entry.ratingVotes),
                            color = palette.textSecondary,
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            val metaLine = buildString {
                if (entry.author.isNotBlank()) append("By ").append(entry.author)
                val origin = entry.repo?.takeIf { it.isNotBlank() } ?: entry.id
                if (origin.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(origin)
                }
            }
            if (metaLine.isNotBlank()) {
                Text(
                    text = metaLine,
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (entry.description.isNotBlank()) {
                Text(
                    text = entry.description,
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val capabilityTags = buildCapabilityTags(entry)
            if (capabilityTags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    capabilityTags.forEach { (label, highlight) ->
                        DesktopStatusTag(
                            label = label,
                            color = if (highlight) palette.accent else palette.textSecondary,
                        )
                    }
                }
            }
        }

        CatalogActionControls(
            entry = entry,
            action = action,
            installing = installing,
            onInstall = onInstall,
            onOpenHomepage = onOpenHomepage,
        )
    }
}

@Composable
private fun CatalogActionControls(
    entry: DesktopExtensionCatalogEntry,
    action: DesktopCatalogEntryAction,
    installing: Boolean,
    onInstall: () -> Unit,
    onOpenHomepage: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val homepage = entry.homepage?.takeIf { it.startsWith("https://") }
        if (homepage != null) {
            DesktopIconButton(
                icon = Icons.Rounded.OpenInBrowser,
                contentDescription = "Open repository page",
                onClick = { onOpenHomepage(homepage) },
                size = 34.dp,
            )
        }
        when {
            installing -> Row(
                modifier = Modifier
                    .height(38.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.surfaceRaised)
                    .border(1.dp, palette.border, RoundedCornerShape(6.dp))
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = palette.accent,
                )
                Text(
                    text = "Installing...",
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            action == DesktopCatalogEntryAction.INSTALL -> DesktopPrimaryButton(
                label = "Install",
                icon = Icons.Rounded.Download,
                onClick = onInstall,
            )

            action == DesktopCatalogEntryAction.UPDATE -> DesktopPrimaryButton(
                label = "Update",
                icon = Icons.Rounded.SystemUpdateAlt,
                onClick = onInstall,
            )

            action == DesktopCatalogEntryAction.INSTALLED -> DesktopSecondaryButton(
                label = "Installed",
                icon = Icons.Rounded.Check,
                enabled = false,
                onClick = {},
            )

            action == DesktopCatalogEntryAction.INCOMPATIBLE -> DesktopStatusTag(
                label = "Incompatible",
                color = palette.destructive,
            )
        }
    }
}

@Composable
internal fun CatalogUrlInputDialog(
    title: String,
    description: String,
    placeholder: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val palette = LocalReveraPalette.current
    var text by remember { mutableStateOf("") }
    val trackFocus = rememberDesktopTextInputFocusCallback()
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        focusedBorderColor = palette.accent,
        unfocusedBorderColor = palette.border,
        cursorColor = palette.accent,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        title = { Text(title, color = palette.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(description, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 18.sp)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    placeholder = { Text(placeholder, color = palette.textMuted, fontSize = 13.sp) },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth().onFocusChanged { trackFocus(it.isFocused) },
                )
            }
        },
        confirmButton = { DesktopPrimaryButton(label = confirmLabel, enabled = text.trim().isNotEmpty(), onClick = { onConfirm(text.trim()) }) },
        dismissButton = { DesktopSecondaryButton(label = "Cancel", onClick = onDismiss) },
    )
}

private fun buildCapabilityTags(entry: DesktopExtensionCatalogEntry): List<Pair<String, Boolean>> = buildList {
    if (entry.providesAudio) add("Audio Source" to true)
    if (entry.providesDownloads) add("Downloads" to false)
    if (entry.providesLyrics) add("Lyrics" to false)
    if ("search.provide" in entry.actionNames) add("Search" to false)
    if ("home.sections" in entry.actionNames) add("Home" to false)
    if (isEmpty() && entry.categoryKey != "other") {
        add(entry.categoryKey.replaceFirstChar { it.uppercase(Locale.ROOT) } to false)
    }
}
