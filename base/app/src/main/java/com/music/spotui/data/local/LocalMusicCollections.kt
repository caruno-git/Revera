package com.music.spotui.data.local

data class LocalMusicCollection(val name: String, val tracks: List<LocalTrack>, val key: String) {
    private val creditedArtists = tracks.map { it.artist.trim() }.filter { it.isNotBlank() }.distinct()
    val artistLabel = tracks.first().albumArtist.trim().takeUnless { it.isBlank() || it == "<unknown>" }
        ?: creditedArtists.take(2).joinToString(", ")
    val searchArtists = (creditedArtists + artistLabel).joinToString(" ")
}

object LocalMusicCollections {
    private fun tag(value: String) = value.trim().takeUnless { it.equals("<unknown>", ignoreCase = true) }.orEmpty()

    internal fun albumKey(song: LocalTrack): String {
        val title = tag(song.album).lowercase()
        val albumArtist = tag(song.albumArtist).lowercase()
        return when {
            song.albumId > 0 -> "album-id:${song.albumId}"
            albumArtist.isNotEmpty() -> "album:$title\u0000$albumArtist"
            else -> "album:$title\u0000${tag(song.artist).lowercase()}"
        }
    }

    private val trackOrder = compareBy<LocalTrack> { if (it.trackNo > 0) it.trackNo else Int.MAX_VALUE }
        .thenBy { it.title.lowercase() }.thenBy { it.id }

    private fun orderedAlbum(key: String, tracks: List<LocalTrack>, unknownAlbum: String) =
        LocalMusicCollection(tag(tracks.first().album).ifEmpty { unknownAlbum }, tracks.sortedWith(trackOrder), key)

    fun albums(tracks: List<LocalTrack>, unknownAlbum: String) =
        tracks.groupBy(::albumKey).map { (key, songs) -> orderedAlbum(key, songs, unknownAlbum) }
            .sortedBy { it.name.lowercase() }

    fun album(tracks: List<LocalTrack>, key: String, unknownAlbum: String): LocalMusicCollection? =
        tracks.filter { albumKey(it) == key }.takeIf { it.isNotEmpty() }?.let { orderedAlbum(key, it, unknownAlbum) }

    fun artists(tracks: List<LocalTrack>, unknownArtist: String) =
        tracks.groupBy { tag(it.artist).lowercase() }.map { (key, songs) ->
            LocalMusicCollection(tag(songs.first().artist).ifEmpty { unknownArtist },
                songs.sortedBy { it.title.lowercase() }, "artist:$key")
        }.sortedBy { it.name.lowercase() }
}
