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
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopCatalogEntryAction
import app.revera.desktop.contracts.DesktopExtensionCatalogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopExtensionRepoStatus
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.rememberDesktopArtwork
import app.revera.desktop.ui.rememberDesktopTextInputFocusCallback
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import java.util.Locale

private val CatalogCardShape = RoundedCornerShape(12.dp)
private val CatalogPillShape = RoundedCornerShape(8.dp)

@Composable
internal fun CatalogSourcesStrip(
    repos: List<DesktopExtensionRepoStatus>,
    onRemoveRepo: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val hasOtherSources = repos.any { !it.official || it.entryCount > 0 || !it.error.isNullOrBlank() }
    val shownRepos = repos.filter { repo ->
        !(repo.official && repo.entryCount == 0 && repo.error.isNullOrBlank() && hasOtherSources)
    }
    if (shownRepos.isEmpty()) return

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        shownRepos.forEach { repo ->
            val removable = !repo.official && !repo.community
            val hasError = !repo.error.isNullOrBlank() && repo.entryCount == 0
            val borderMod = when {
                hasError -> Modifier.border(1.dp, palette.destructive.copy(alpha = 0.45f), CatalogPillShape)
                palette.isAmoled -> Modifier.border(1.dp, palette.border, CatalogPillShape)
                else -> Modifier
            }
            val displayName = when {
                repo.community && strings.isRussian -> "\u041A\u0430\u0442\u0430\u043B\u043E\u0433 \u0441\u043E\u043E\u0431\u0449\u0435\u0441\u0442\u0432\u0430"
                else -> repo.name
            }
            Row(
                modifier = Modifier
                    .clip(CatalogPillShape)
                    .background(palette.surface)
                    .then(borderMod)
                    .padding(start = 10.dp, end = if (removable) 4.dp else 10.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = displayName,
                    color = if (hasError) palette.destructive else palette.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (hasError) {
                        if (strings.isRussian) "\u043E\u0448\u0438\u0431\u043A\u0430" else "error"
                    } else {
                        "${repo.entryCount}"
                    },
                    color = if (hasError) palette.destructive else palette.textSecondary,
                    fontSize = 11.sp,
                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                )
                if (removable) {
                    DesktopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Remove ${repo.name}",
                        onClick = { onRemoveRepo(repo.url) },
                        size = 24.dp,
                        iconSize = 13.dp,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CatalogDirectActionBanner(
    title: String,
    detail: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalReveraPalette.current
    Row(
        modifier = modifier
            .clip(CatalogCardShape)
            .background(palette.surface)
            .border(1.dp, palette.accent.copy(alpha = 0.35f), CatalogCardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Link,
            contentDescription = null,
            tint = palette.accent,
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
                text = detail,
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DesktopPrimaryButton(label = actionLabel, onClick = onAction)
    }
}

@Composable
internal fun InstalledSearchMatchCard(
    record: DesktopExtensionRecord,
    onToggleEnabled: (Boolean) -> Unit,
    onManage: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CatalogCardShape)
            .background(palette.surface)
            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, CatalogCardShape) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.surfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Extension,
                contentDescription = null,
                tint = if (record.enabled) palette.accent else palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = record.name,
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = "v${record.version}",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                )
                DesktopStatusTag(
                    label = if (record.builtin) {
                        if (ru) "\u0412\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u043E\u0435" else "Built-in"
                    } else {
                        if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043E" else "Installed"
                    },
                    color = if (record.builtin) palette.accent else palette.textSecondary,
                )
            }
            if (record.description.isNotBlank()) {
                Text(
                    text = record.description,
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = record.enabled,
            onCheckedChange = onToggleEnabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onAccent,
                checkedTrackColor = palette.accent,
                checkedBorderColor = palette.accent,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.surfaceRaised,
                uncheckedBorderColor = palette.border,
            ),
        )
        DesktopSecondaryButton(
            label = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C" else "Manage",
            onClick = onManage,
        )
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
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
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
        entry.official -> if (ru) "\u041E\u0444\u0438\u0446\u0438\u0430\u043B\u044C\u043D\u043E\u0435" else "Official"
        hiddenReason != null -> hiddenReason.replace('_', ' ')
        entry.sourceName == "GitHub Search" -> "GitHub"
        entry.community -> if (ru) "\u0421\u043E\u043E\u0431\u0449\u0435\u0441\u0442\u0432\u043E" else "Community"
        else -> entry.sourceName.ifBlank { if (ru) "\u0420\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u0439" else "Custom Repo" }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CatalogCardShape)
            .background(palette.surface)
            .then(if (palette.isAmoled) Modifier.border(1.dp, palette.border, CatalogCardShape) else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.surfaceRaised),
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
                    style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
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
                            style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                        )
                    }
                }
            }

            val metaLine = buildString {
                if (entry.author.isNotBlank()) append(entry.author)
                val origin = entry.repo?.takeIf { it.isNotBlank() } ?: entry.id
                if (origin.isNotBlank()) {
                    if (isNotEmpty()) append(" \u00B7 ")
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

            val capabilityTags = buildCapabilityTags(entry, ru)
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
            ru = ru,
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
    ru: Boolean,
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
                contentDescription = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C \u0441\u0442\u0440\u0430\u043D\u0438\u0446\u0443 \u0440\u0435\u043F\u043E\u0437\u0438\u0442\u043E\u0440\u0438\u044F" else "Open repository page",
                onClick = { onOpenHomepage(homepage) },
                size = 36.dp,
            )
        }
        when {
            installing -> Row(
                modifier = Modifier
                    .height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.surfaceRaised)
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
                    text = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043A\u0430\u2026" else "Installing\u2026",
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            action == DesktopCatalogEntryAction.INSTALL -> DesktopPrimaryButton(
                label = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u0438\u0442\u044C" else "Install",
                icon = Icons.Rounded.Download,
                onClick = onInstall,
            )

            action == DesktopCatalogEntryAction.UPDATE -> DesktopPrimaryButton(
                label = if (ru) "\u041E\u0431\u043D\u043E\u0432\u0438\u0442\u044C" else "Update",
                icon = Icons.Rounded.SystemUpdateAlt,
                onClick = onInstall,
            )

            action == DesktopCatalogEntryAction.INSTALLED -> DesktopSecondaryButton(
                label = if (ru) "\u0423\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043E" else "Installed",
                icon = Icons.Rounded.Check,
                enabled = false,
                onClick = {},
            )

            action == DesktopCatalogEntryAction.INCOMPATIBLE -> DesktopStatusTag(
                label = if (ru) "\u041D\u0435\u0441\u043E\u0432\u043C\u0435\u0441\u0442\u0438\u043C\u043E" else "Incompatible",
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
    val strings = LocalReveraStrings.current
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
        dismissButton = { DesktopSecondaryButton(label = if (strings.isRussian) "\u041E\u0442\u043C\u0435\u043D\u0430" else "Cancel", onClick = onDismiss) },
    )
}

private fun buildCapabilityTags(entry: DesktopExtensionCatalogEntry, ru: Boolean): List<Pair<String, Boolean>> = buildList {
    if (entry.providesAudio) add((if (ru) "\u0418\u0441\u0442\u043E\u0447\u043D\u0438\u043A \u0430\u0443\u0434\u0438\u043E" else "Audio Source") to true)
    if (entry.providesDownloads) add((if (ru) "\u0417\u0430\u0433\u0440\u0443\u0437\u043A\u0438" else "Downloads") to false)
    if (entry.providesLyrics) add((if (ru) "\u0422\u0435\u043A\u0441\u0442\u044B" else "Lyrics") to false)
    if ("search.provide" in entry.actionNames) add((if (ru) "\u041F\u043E\u0438\u0441\u043A" else "Search") to false)
    if ("home.sections" in entry.actionNames) add((if (ru) "\u0413\u043B\u0430\u0432\u043D\u0430\u044F" else "Home") to false)
    if (isEmpty() && entry.categoryKey != "other") {
        add(entry.categoryKey.replaceFirstChar { it.uppercase(Locale.ROOT) } to false)
    }
}
