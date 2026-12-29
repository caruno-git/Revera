/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAccountMode
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadState
import app.revera.desktop.contracts.DesktopExtensionRecord
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val LIKED_SONGS_URI = "spotify:collection:tracks"

private val LOG_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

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

internal fun DesktopDownloadState?.isActiveDownload(): Boolean =
    this == DesktopDownloadState.QUEUED ||
        this == DesktopDownloadState.RESOLVING ||
        this == DesktopDownloadState.DOWNLOADING ||
        this == DesktopDownloadState.TAGGING

internal fun DesktopAudioTrack?.matchesTrack(other: DesktopAudioTrack): Boolean {
    val current = this ?: return false
    return current.uri == other.uri || (current.id.isNotBlank() && current.id == other.id)
}

internal fun indexDownloadsByTrackKey(items: List<DesktopDownloadItem>): Map<String, DesktopDownloadItem> =
    buildMap(items.size * 2) {
        for (item in items) {
            put(item.trackId, item)
            put(item.uri, item)
        }
    }

internal fun resolveAudioSourceLabels(
    services: DesktopAppServices,
    extensions: List<DesktopExtensionRecord>,
): List<Pair<String, String>> {
    val nameById = extensions.associate { it.id to it.name }
    return services.extensions.audioSourceIds().map { id -> id to (nameById[id] ?: id) }
}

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
