/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.ui.DesktopArtworkLoader
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.isKeyboardFocusVisible
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import java.io.File
import java.util.Locale

private val CompactActionShape = RoundedCornerShape(10.dp)
private val StorageBarShape = RoundedCornerShape(6.dp)
private val SwatchShape = RoundedCornerShape(3.dp)

private val AudioFileExtensions = setOf("flac", "mp3", "m4a", "aac", "ogg", "opus", "wav", "webm", "pcm", "part", "audio")
private val ArtworkFileExtensions = setOf("img", "jpg", "jpeg", "png", "webp")
private val CanvasFileExtensions = setOf("rcvs", "mp4")
private val LyricsFileExtensions = setOf("lrc", "ttml", "lyrics", "json")

internal enum class StorageCategory { OFFLINE_TRACKS, AUDIO_CACHE, ARTWORK_CACHE, CANVAS_LOOPS, LYRICS_CACHE }

internal data class LocalFolderMetric(val path: String, val available: Boolean, val trackCount: Int, val sizeBytes: Long)
internal data class StorageCategoryMetric(val category: StorageCategory, val label: String, val bytes: Long, val fileCount: Int)

internal data class StorageBreakdownSnapshot(val categories: List<StorageCategoryMetric>) {
    val totalBytes: Long get() = categories.sumOf { it.bytes }
    val totalCacheBytes: Long get() = categories.filter { it.category != StorageCategory.OFFLINE_TRACKS }.sumOf { it.bytes }
}

private data class DirTotals(var bytes: Long = 0L, var files: Int = 0)

internal fun measureLocalFolders(directories: List<String>, indexedTrackPaths: List<String>): Map<String, LocalFolderMetric> {
    if (directories.isEmpty()) return emptyMap()
    val ignoreCase = File.separatorChar == '\\'
    val measuredTracks = indexedTrackPaths.asSequence().filter { it.isNotBlank() }.distinct().mapNotNull { raw ->
        val file = File(raw)
        if (!file.isFile) null else normalizePath(file) to file.length().coerceAtLeast(0L)
    }.toList()

    return buildMap(directories.size) {
        for (dirPath in directories) {
            val dir = File(dirPath)
            if (!dir.exists() || !dir.isDirectory) {
                put(dirPath, LocalFolderMetric(dirPath, available = false, trackCount = 0, sizeBytes = 0L))
                continue
            }
            val normalizedDir = normalizePath(dir)
            val prefix = if (normalizedDir.endsWith(File.separator)) normalizedDir else "$normalizedDir${File.separator}"
            var count = 0
            var bytes = 0L
            for ((trackPath, trackBytes) in measuredTracks) {
                if (trackPath.startsWith(prefix, ignoreCase = ignoreCase) || trackPath.equals(normalizedDir, ignoreCase = ignoreCase)) {
                    count += 1
                    bytes += trackBytes
                }
            }
            put(dirPath, LocalFolderMetric(dirPath, available = true, trackCount = count, sizeBytes = bytes))
        }
    }
}

internal fun measureStorageBreakdown(downloadsDir: File, downloadOutputPaths: List<String>, cacheDir: File): StorageBreakdownSnapshot {
    val offline = measureOfflineDownloads(downloadsDir, downloadOutputPaths)
    val buckets = StorageCategory.entries.associateWith { DirTotals() }
    if (cacheDir.exists() && cacheDir.isDirectory) {
        for (child in cacheDir.listFiles().orEmpty()) {
            if (child.isDirectory) {
                val bucket = classifyCacheDir(child.name) ?: continue
                val totals = buckets[bucket] ?: continue
                walkFiles(child) { f ->
                    totals.bytes += f.length().coerceAtLeast(0L)
                    totals.files += 1
                }
            } else if (child.isFile) {
                val bucket = classifyCacheFile(child.name) ?: continue
                val totals = buckets[bucket] ?: continue
                totals.bytes += child.length().coerceAtLeast(0L)
                totals.files += 1
            }
        }
    }
    fun metric(cat: StorageCategory, label: String, totals: DirTotals?) =
        StorageCategoryMetric(cat, label, totals?.bytes ?: 0L, totals?.files ?: 0)

    return StorageBreakdownSnapshot(
        categories = listOf(
            metric(StorageCategory.OFFLINE_TRACKS, "Offline Tracks", offline),
            metric(StorageCategory.AUDIO_CACHE, "Audio Stream Cache", buckets[StorageCategory.AUDIO_CACHE]),
            metric(StorageCategory.ARTWORK_CACHE, "Artwork Cache", buckets[StorageCategory.ARTWORK_CACHE]),
            metric(StorageCategory.CANVAS_LOOPS, "Canvas Loops", buckets[StorageCategory.CANVAS_LOOPS]),
            metric(StorageCategory.LYRICS_CACHE, "Synced Lyrics", buckets[StorageCategory.LYRICS_CACHE]),
        ),
    )
}

internal fun clearCacheCategoryOnDisk(cacheDir: File, category: StorageCategory): Long {
    if (category == StorageCategory.OFFLINE_TRACKS || !cacheDir.exists() || !cacheDir.isDirectory) return 0L
    var freedBytes = 0L
    for (child in cacheDir.listFiles().orEmpty()) {
        if (child.isDirectory && classifyCacheDir(child.name) == category) {
            freedBytes += deleteChildrenRecursive(child)
        } else if (child.isFile && classifyCacheFile(child.name) == category) {
            val len = child.length().coerceAtLeast(0L)
            if (runCatching { child.delete() }.getOrDefault(false)) freedBytes += len
        }
    }
    return freedBytes
}

@Composable
internal fun LocalFolderMetricRow(
    dirPath: String,
    metric: LocalFolderMetric?,
    measuring: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val baseName = remember(dirPath) { File(dirPath).name.ifBlank { dirPath } }
    val parentLabel = remember(dirPath) { File(dirPath).parentFile?.name?.takeIf { it.isNotBlank() } ?: dirPath }
    val available = metric?.available ?: true
    val statusText = when {
        measuring && metric == null -> if (ru) "\u041F\u043E\u0434\u0441\u0447\u0451\u0442\u2026" else "Measuring\u2026"
        !available -> if (ru) "\u041F\u0430\u043F\u043A\u0430 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u043D\u0430" else "Folder unavailable"
        metric != null -> {
            if (ru) {
                "\u0422\u0440\u0435\u043A\u043E\u0432: ${metric.trackCount} \u00B7 ${formatBytes(metric.sizeBytes)}"
            } else {
                "${metric.trackCount} ${if (metric.trackCount == 1) "track" else "tracks"} \u00B7 ${formatBytes(metric.sizeBytes)}"
            }
        }
        else -> if (ru) "0 \u0442\u0440\u0435\u043A\u043E\u0432 \u00B7 0 B" else "0 tracks \u00B7 0 B"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (hovered) palette.surfaceHover.copy(alpha = 0.42f) else Color.Transparent)
            .hoverable(interaction)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = if (available) Icons.Rounded.Folder else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = if (available) palette.textSecondary else palette.warning,
            modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = baseName,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = statusText,
                    color = if (available) palette.textSecondary else palette.warning,
                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = DesktopTabularNumsFeature),
                    maxLines = 1,
                )
            }
            HeroTooltip(text = dirPath) {
                Text(
                    text = parentLabel,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            StorageIconActionButton(
                icon = Icons.Rounded.FolderOpen,
                contentDescription = if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C $baseName" else "Open $baseName",
                enabled = available,
                onClick = onOpen,
            )
            StorageIconActionButton(
                icon = Icons.Rounded.Close,
                contentDescription = if (ru) "\u0423\u0434\u0430\u043B\u0438\u0442\u044C $baseName" else "Remove $baseName",
                enabled = true,
                onClick = onRemove,
            )
        }
    }
}

@Composable
internal fun StorageBreakdownSection(
    snapshot: StorageBreakdownSnapshot?,
    loading: Boolean,
    errorMessage: String?,
    clearingCategory: StorageCategory?,
    clearingAll: Boolean,
    onRefresh: () -> Unit,
    onManageDownloads: () -> Unit,
    onClearCategory: (StorageCategory) -> Unit,
    onClearAllCaches: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val memoryArtworkBytes = DesktopArtworkLoader.memoryCacheBytes()
    val hasAnyClearableCache = (snapshot?.totalCacheBytes ?: 0L) > 0L || memoryArtworkBytes > 0L
    val busy = clearingAll || clearingCategory != null
    val subtitle = when {
        loading && snapshot == null -> if (ru) "\u041F\u043E\u0434\u0441\u0447\u0451\u0442 \u0437\u0430\u043D\u044F\u0442\u043E\u0433\u043E \u043C\u0435\u0441\u0442\u0430\u2026" else "Measuring storage usage\u2026"
        !errorMessage.isNullOrBlank() -> errorMessage
        snapshot != null -> if (ru) {
            "\u0412\u0441\u0435\u0433\u043E \u043D\u0430 \u0434\u0438\u0441\u043A\u0435: ${formatBytes(snapshot.totalBytes)} \u00B7 \u041A\u044D\u0448: ${formatBytes(snapshot.totalCacheBytes)}"
        } else {
            "Total on disk: ${formatBytes(snapshot.totalBytes)} \u00B7 Caches: ${formatBytes(snapshot.totalCacheBytes)}"
        }
        else -> if (ru) "\u041D\u0435\u0442 \u0434\u0430\u043D\u043D\u044B\u0445 \u043E \u0434\u0438\u0441\u043A\u0435" else "Disk usage unavailable"
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (ru) "\u0418\u0441\u043F\u043E\u043B\u044C\u0437\u043E\u0432\u0430\u043D\u0438\u0435 \u0434\u0438\u0441\u043A\u0430" else "Storage Breakdown",
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = subtitle,
                    color = if (!errorMessage.isNullOrBlank()) palette.destructive else palette.textSecondary,
                    style = TextStyle(fontSize = 12.sp, fontFeatureSettings = DesktopTabularNumsFeature),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StorageIconActionButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = if (ru) "\u041E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0441\u0442\u0430\u0442\u0438\u0441\u0442\u0438\u043A\u0443" else "Refresh storage metrics",
                enabled = !loading && !busy,
                onClick = onRefresh,
            )
            DesktopSecondaryButton(
                label = if (clearingAll) {
                    if (ru) "\u041E\u0447\u0438\u0441\u0442\u043A\u0430\u2026" else "Clearing\u2026"
                } else {
                    if (ru) "\u041E\u0447\u0438\u0441\u0442\u0438\u0442\u044C \u0432\u0435\u0441\u044C \u043A\u044D\u0448" else "Clear All Caches"
                },
                icon = Icons.Rounded.DeleteOutline,
                enabled = !loading && !busy && hasAnyClearableCache,
                onClick = onClearAllCaches,
            )
        }

        if (snapshot != null) {
            StorageSegmentedBar(
                snapshot = snapshot,
                palette = palette,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
            snapshot.categories.forEach { metric ->
                SettingsRowDivider(insetStart = 16.dp)
                val isClearingThis = clearingAll || clearingCategory == metric.category
                val actionLabel = when {
                    metric.category == StorageCategory.OFFLINE_TRACKS -> if (ru) "\u041E\u0442\u043A\u0440\u044B\u0442\u044C" else "Manage"
                    isClearingThis -> if (ru) "\u041E\u0447\u0438\u0441\u0442\u043A\u0430\u2026" else "Clearing\u2026"
                    else -> if (ru) "\u041E\u0447\u0438\u0441\u0442\u0438\u0442\u044C" else "Clear"
                }
                val actionEnabled = when (metric.category) {
                    StorageCategory.OFFLINE_TRACKS -> true
                    StorageCategory.LYRICS_CACHE -> !busy
                    StorageCategory.ARTWORK_CACHE -> !busy && (metric.bytes > 0L || memoryArtworkBytes > 0L)
                    else -> !busy && metric.bytes > 0L
                }
                StorageCategoryRow(
                    metric = metric,
                    swatchColor = storageCategoryColor(metric.category, palette),
                    actionLabel = actionLabel,
                    actionEnabled = actionEnabled,
                    onAction = {
                        if (metric.category == StorageCategory.OFFLINE_TRACKS) onManageDownloads()
                        else onClearCategory(metric.category)
                    },
                )
            }
        }
    }
}

@Composable
private fun StorageSegmentedBar(snapshot: StorageBreakdownSnapshot, palette: DesktopUiPalette, modifier: Modifier = Modifier) {
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val total = snapshot.totalBytes
    val nonZero = snapshot.categories.filter { it.bytes > 0L }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(StorageBarShape).background(palette.surfaceRaised),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (total > 0L) {
                nonZero.forEach { metric ->
                    val fraction = (metric.bytes.toFloat() / total.toFloat()).coerceAtLeast(0.015f)
                    Box(Modifier.weight(fraction).fillMaxHeight().background(storageCategoryColor(metric.category, palette)))
                }
            }
        }
        if (total == 0L) {
            Text(
                text = if (ru) "\u0417\u0430\u0433\u0440\u0443\u0436\u0435\u043D\u043D\u044B\u0445 \u0442\u0440\u0435\u043A\u043E\u0432 \u0438 \u0444\u0430\u0439\u043B\u043E\u0432 \u043A\u044D\u0448\u0430 \u043F\u043E\u043A\u0430 \u043D\u0435\u0442." else "No offline tracks or cached files on disk yet.",
                color = palette.textMuted,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun StorageCategoryRow(
    metric: StorageCategoryMetric,
    swatchColor: Color,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val ru = strings.isRussian
    val displayLabel = localizedStorageCategoryLabel(metric.category, ru)
    val countLabel = if (ru) {
        "\u0424\u0430\u0439\u043B\u043E\u0432: ${metric.fileCount}"
    } else {
        if (metric.fileCount == 1) "1 file" else "${metric.fileCount} files"
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(8.dp).clip(SwatchShape).background(swatchColor))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(displayLabel, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(countLabel, color = palette.textMuted, style = TextStyle(fontSize = 11.sp, fontFeatureSettings = DesktopTabularNumsFeature))
        }
        Text(
            text = formatBytes(metric.bytes),
            color = if (metric.bytes > 0L) palette.textPrimary else palette.textMuted,
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = DesktopTabularNumsFeature),
        )
        Spacer(Modifier.width(4.dp))
        StorageCompactActionButton(label = actionLabel, enabled = actionEnabled, onClick = onAction)
    }
}

@Composable
private fun StorageCompactActionButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surfaceRaised.copy(alpha = 0.45f)
            hovered -> palette.surfaceHover
            else -> palette.surfaceRaised
        },
        animationSpec = tween(if (palette.liteGpuMode) 0 else 130, easing = ReveraEaseOut),
        label = "storageActionBg",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(36.dp)
            .clip(CompactActionShape)
            .background(bg)
            .then(
                when {
                    isKeyboardFocusVisible(focused) -> Modifier.border(2.dp, palette.accent, CompactActionShape)
                    palette.isAmoled -> Modifier.border(1.dp, palette.border, CompactActionShape)
                    else -> Modifier
                },
            )
            .hoverable(interaction, enabled = enabled)
            .focusable(enabled = enabled, interactionSource = interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        Text(label, color = if (enabled) palette.textPrimary else palette.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun StorageIconActionButton(icon: ImageVector, contentDescription: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val showFocus = isKeyboardFocusVisible(focused)
    val tint = when {
        !enabled -> palette.textMuted.copy(alpha = 0.55f)
        hovered || showFocus -> palette.textPrimary
        else -> palette.textSecondary
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CompactActionShape)
            .background(if (hovered && enabled) palette.surfaceHover else Color.Transparent)
            .then(if (showFocus) Modifier.border(2.dp, palette.accent, CompactActionShape) else Modifier)
            .hoverable(interaction, enabled = enabled)
            .focusable(enabled = enabled, interactionSource = interaction)
            .semantics { this.contentDescription = contentDescription }
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
    }
}

private fun storageCategoryColor(category: StorageCategory, palette: DesktopUiPalette): Color = when (category) {
    StorageCategory.OFFLINE_TRACKS -> palette.accent
    StorageCategory.AUDIO_CACHE -> Color(0xFFB8B8C4)
    StorageCategory.ARTWORK_CACHE -> Color(0xFF8C8C9A)
    StorageCategory.CANVAS_LOOPS -> Color(0xFF646472)
    StorageCategory.LYRICS_CACHE -> Color(0xFF474754)
}

private fun measureOfflineDownloads(downloadsDir: File, outputPaths: List<String>): DirTotals {
    val totals = DirTotals()
    val seen = HashSet<String>()
    fun record(file: File) {
        val key = normalizePath(file).lowercase(Locale.ROOT)
        if (seen.add(key)) {
            totals.bytes += file.length().coerceAtLeast(0L)
            totals.files += 1
        }
    }
    if (downloadsDir.exists() && downloadsDir.isDirectory) walkFiles(downloadsDir, ::record)
    for (path in outputPaths) {
        if (path.isBlank()) continue
        val file = File(path)
        if (file.isFile) record(file)
    }
    return totals
}

private fun walkFiles(root: File, onFile: (File) -> Unit) {
    val stack = ArrayDeque<File>()
    stack.addLast(root)
    while (stack.isNotEmpty()) {
        for (entry in stack.removeLast().listFiles().orEmpty()) {
            if (entry.isDirectory) stack.addLast(entry) else if (entry.isFile) onFile(entry)
        }
    }
}

private fun deleteChildrenRecursive(dir: File): Long {
    var freed = 0L
    for (entry in dir.listFiles().orEmpty()) {
        if (entry.isDirectory) {
            freed += deleteChildrenRecursive(entry)
            runCatching { entry.delete() }
        } else if (entry.isFile) {
            val len = entry.length().coerceAtLeast(0L)
            if (runCatching { entry.delete() }.getOrDefault(false)) freed += len
        }
    }
    return freed
}

private fun classifyCacheDir(name: String): StorageCategory? {
    val lower = name.lowercase(Locale.ROOT)
    return when {
        lower.contains("artwork") || lower.contains("cover") || lower.contains("image") -> StorageCategory.ARTWORK_CACHE
        lower.contains("canvas") -> StorageCategory.CANVAS_LOOPS
        lower.contains("lyric") -> StorageCategory.LYRICS_CACHE
        lower.contains("audio") || lower.contains("stream") || lower.contains("media") || lower.contains("track") || lower.contains("playback") -> StorageCategory.AUDIO_CACHE
        else -> null
    }
}

private fun classifyCacheFile(name: String): StorageCategory? {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when {
        ext in ArtworkFileExtensions -> StorageCategory.ARTWORK_CACHE
        ext in CanvasFileExtensions -> StorageCategory.CANVAS_LOOPS
        ext in LyricsFileExtensions -> StorageCategory.LYRICS_CACHE
        ext in AudioFileExtensions -> StorageCategory.AUDIO_CACHE
        else -> null
    }
}

private fun normalizePath(file: File): String = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
