package com.music.spotui.data.local

import android.net.Uri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineSongKey
import kotlin.math.abs

internal data class MediaLibraryIndex(
    val source: MediaLibrarySource,
    val tracks: List<LocalTrack>,
    val byTitle: Map<String, List<LocalTrack>>,
    val byCatalogKey: Map<String, LocalTrack>,
    val byUri: Map<String, LocalTrack>,
    val byFileName: Map<String, LocalTrack>,
    val metaByUri: Map<String, MediaLibraryTrackMeta>,
)

internal object MediaLibraryMatcher {
    private val bracketKeyRegex = Regex("""\[([A-Za-z0-9_-]{8,64})]""")

    fun extractCatalogKey(displayName: String): String? =
        bracketKeyRegex.findAll(displayName).lastOrNull()?.groupValues?.get(1)

    fun normalized(value: String): String = value.lowercase().filter(Char::isLetterOrDigit)

    fun buildIndex(source: MediaLibrarySource, scan: MediaLibraryScanResult): MediaLibraryIndex {
        val sortedTracks = scan.entries.values.sortedBy { it.title.lowercase() }
        val byUri = sortedTracks.associateBy { it.uri.toString() }
        val byFileName = LinkedHashMap<String, LocalTrack>(sortedTracks.size)
        val byCatalogKey = LinkedHashMap<String, LocalTrack>(sortedTracks.size)
        for (track in sortedTracks) {
            scan.metas[track.uri.toString()]?.displayName?.let { name ->
                byFileName.putIfAbsent(name, track)
                extractCatalogKey(name)?.let { key -> byCatalogKey.putIfAbsent(key, track) }
            }
        }
        return MediaLibraryIndex(
            source = source,
            tracks = sortedTracks,
            byTitle = sortedTracks.filterNot { it.speech }.groupBy { normalized(it.title) },
            byCatalogKey = byCatalogKey,
            byUri = byUri,
            byFileName = byFileName,
            metaByUri = scan.metas,
        )
    }

    fun imported(
        index: MediaLibraryIndex?,
        managedUris: Set<String>,
        managedNames: Set<String>,
    ): List<LocalTrack> {
        val current = index ?: return emptyList()
        return current.tracks.filter { track ->
            val key = track.uri.toString()
            if (key in managedUris) return@filter false
            val meta = current.metaByUri[key]
            if (meta != null && meta.displayName in managedNames && track.uri.scheme == "file") return@filter false
            true
        }
    }

    fun match(index: MediaLibraryIndex?, song: SongsModel): LocalTrack? {
        val key = OfflineSongKey.of(song)
        if (key.isBlank()) return null
        val current = index ?: return null
        current.byCatalogKey[key]?.let { return it.copy(catalogKey = key) }
        val track = findMatch(current, song.title, song.singer, song.durationMs.toLong(), song.album) ?: return null
        return track.copy(catalogKey = key)
    }

    fun findMatch(
        index: MediaLibraryIndex?,
        title: String,
        artist: String,
        durationMs: Long,
        album: String = "",
    ): LocalTrack? {
        val current = index ?: return null
        val normTitle = normalized(title)
        val normArtist = normalized(artist)
        if (normTitle.isBlank()) return null
        val candidates = current.byTitle[normTitle] ?: return null
        val filtered = candidates.filter { candidate ->
            val durationOk = durationMs <= 0 || candidate.durationMs <= 0 ||
                abs(candidate.durationMs - durationMs) <= 3_000
            val candidateArtist = normalized(candidate.artist)
            val artistOk = normArtist.isBlank() || candidateArtist == normArtist ||
                candidateArtist.contains(normArtist) || normArtist.contains(candidateArtist)
            durationOk && artistOk
        }
        return filtered.singleOrNull()
            ?: filtered.filter { album.isNotBlank() && normalized(it.album) == normalized(album) }.singleOrNull()
            ?: filtered.firstOrNull()
    }

    fun metaForUri(index: MediaLibraryIndex?, uri: Uri): MediaLibraryTrackMeta? =
        index?.metaByUri?.get(uri.toString())

    fun metaForTrack(
        index: MediaLibraryIndex?,
        title: String,
        artist: String,
        durationMs: Long,
    ): MediaLibraryTrackMeta? {
        val track = findMatch(index, title, artist, durationMs) ?: return null
        return index?.metaByUri?.get(track.uri.toString())
    }
}
