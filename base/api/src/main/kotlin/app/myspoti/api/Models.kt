package app.myspoti.api

/** A Spotify-style uri such as `spotify:track:{id}`. Kept as a string so every kind fits. */
typealias Uri = String

data class Image(val url: String, val width: Int? = null, val height: Int? = null)

/** Picks the smallest image at least [minPx] wide, or the largest one. */
fun List<Image>.best(minPx: Int): Image? {
    var smallestAtLeast: Image? = null
    var smallestWidth = Int.MAX_VALUE
    var largest: Image? = null
    var largestWidth = Int.MIN_VALUE
    for (img in this) {
        val w = img.width ?: 0
        if (w >= minPx && (smallestAtLeast == null || w < smallestWidth)) {
            smallestAtLeast = img
            smallestWidth = w
        }
        if (largest == null || w > largestWidth) {
            largest = img
            largestWidth = w
        }
    }
    return smallestAtLeast ?: largest
}

data class ArtistRef(val uri: Uri, val name: String)

data class AlbumRef(val uri: Uri, val name: String, val images: List<Image> = emptyList())

data class Track(
    val uri: Uri,
    val name: String,
    val durationMs: Long,
    val artists: List<ArtistRef>,
    val album: AlbumRef?,
    val explicit: Boolean = false,
    val playable: Boolean = true,
    /** Position in a playlist; needed to remove or move this exact row. */
    val uid: String? = null,
    /** When it was added to the playlist (ISO 8601), for playlist rows. */
    val addedAt: String? = null,
    /** The catalogue knows a music video of it, when the answer says. */
    val hasVideo: Boolean = false,
)

data class Album(
    val uri: Uri,
    val name: String,
    val artists: List<ArtistRef>,
    val images: List<Image>,
    val type: String,
    val releaseDate: String?,
    val trackCount: Int,
    val label: String? = null,
    /** The album's copyright lines as the service gives them ("© 2023 Label", "℗ 2023 Label"). */
    val copyrights: List<String> = emptyList(),
)

data class Artist(
    val uri: Uri,
    val name: String,
    val images: List<Image>,
    val followers: Long? = null,
    val monthlyListeners: Long? = null,
    val verified: Boolean = false,
)

data class Playlist(
    val uri: Uri,
    val name: String,
    val description: String?,
    val owner: String?,
    val images: List<Image>,
    val trackCount: Int,
    val editable: Boolean = false,
    val ownerUri: Uri? = null,
    val ownerImages: List<Image> = emptyList(),
    val followers: Long? = null,
    /** A Spotify Blend (a playlist shared by taste between people). */
    val isBlend: Boolean = false,
    /** This account is a member (not the owner) and may leave: `currentUserCapabilities.canCancelMembership`. */
    val canLeave: Boolean = false,
)

/**
 * A playlist's base permission, as the Web Player sets it: anyone may view it (public),
 * nobody but the owner (private, "BLOCKED"), or anyone may add and remove tracks.
 */
enum class PlaylistAccess(val permission: String) {
    PUBLIC("VIEWER"), PRIVATE("BLOCKED"), COLLABORATIVE("CONTRIBUTOR");
    companion object { fun of(permission: String?) = entries.firstOrNull { it.permission == permission } ?: PUBLIC }
}

/** Client-side orders for a playlist's rows. [CUSTOM] is the playlist's own order. */
enum class PlaylistSort { CUSTOM, TITLE, ARTIST, ALBUM, ADDED_AT, DURATION }

/**
 * Sorts playlist rows the way the Web Player's sort menu does. The server has no sort
 * parameter, so this runs on rows already loaded. Ties keep the playlist's own order.
 */
fun List<Track>.sortedFor(sort: PlaylistSort, descending: Boolean = false): List<Track> {
    if (sort == PlaylistSort.CUSTOM) return if (descending) asReversed() else this
    if (size <= 1) return this
    return when (sort) {
        PlaylistSort.TITLE -> sortByKey(descending) { it.name.lowercase() }
        PlaylistSort.ARTIST -> sortByKey(descending) { it.artists.firstOrNull()?.name?.lowercase() ?: "" }
        PlaylistSort.ALBUM -> sortByKey(descending) { it.album?.name?.lowercase() ?: "" }
        PlaylistSort.ADDED_AT -> {
            val order = compareBy<Track> { it.addedAt ?: "" }
            sortedWith(if (descending) order.reversed() else order)
        }
        PlaylistSort.DURATION -> {
            val order = compareBy<Track> { it.durationMs }
            sortedWith(if (descending) order.reversed() else order)
        }
        PlaylistSort.CUSTOM -> this
    }
}

private inline fun List<Track>.sortByKey(descending: Boolean, key: (Track) -> String): List<Track> {
    val keyed = map { it to key(it) }
    val sorted = if (descending) keyed.sortedByDescending { it.second } else keyed.sortedBy { it.second }
    return sorted.map { it.first }
}

/** One page of a longer list. [nextOffset] is null on the last page. */
data class Page<T>(val items: List<T>, val offset: Int, val total: Int, val nextOffset: Int?)

data class SearchResults(
    val tracks: Page<Track>,
    val artists: Page<Artist>,
    val albums: Page<Album>,
    val playlists: Page<Playlist>,
)

enum class Repeat { OFF, CONTEXT, TRACK }

enum class ItemKind { TRACK, EPISODE, AD }

/** What the player is on now. Ads never reach the UI as the current item. */
data class NowPlaying(
    val kind: ItemKind,
    val uri: Uri,
    val uid: String?,
    val name: String,
    val artists: List<ArtistRef>,
    val album: AlbumRef?,
    val imageUrl: String?,
    val durationMs: Long,
    val explicit: Boolean = false,
    /** Where the player took this item from ("context", "queue", "autoplay"...), when it says. */
    val provider: String? = null,
    /**
     * The item's media kind as the page reports it ("audio", "video"). A **video** ad never
     * reports a position or a speed the way an audio one does, so the recovery has to treat it as
     * playing (see the ad branch of the stall watcher) instead of waiting for a state that never
     * comes.
     */
    val mediaType: String? = null,
)

data class PlayerRestrictions(
    val canPause: Boolean = true,
    val canResume: Boolean = true,
    val canSeek: Boolean = true,
    val canSkipNext: Boolean = true,
    val canSkipPrevious: Boolean = true,
)

data class PlayerState(
    val item: NowPlaying?,
    val contextUri: Uri?,
    /** "Liked Songs", the playlist or album name... */
    val contextName: String? = null,
    val previous: NowPlaying? = null,
    val next: NowPlaying? = null,
    val isPaused: Boolean,
    val isBuffering: Boolean,
    /** Position at [timestampMs] (epoch). Use [positionAt] for a live value. */
    val positionMs: Long,
    val timestampMs: Long,
    val speed: Double,
    val shuffle: Boolean,
    val repeat: Repeat,
    val restrictions: PlayerRestrictions,
) {
    fun positionAt(nowMs: Long): Long {
        val elapsed = (nowMs - timestampMs).coerceAtLeast(0L)
        val rate = speed.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val position = if (isPaused || isBuffering || item == null) positionMs
            else (positionMs + elapsed * rate).toLong()
        val duration = item?.durationMs ?: 0L
        return if (duration > 0L) position.coerceIn(0L, duration) else position.coerceAtLeast(0L)
    }
}

data class Queue(val current: NowPlaying?, val queued: List<NowPlaying>, val nextUp: List<NowPlaying>)

data class TopTrack(val track: Track, val playcount: Long?)

/** Everything the artist screen shows, in one call. */
data class ArtistPage(
    val artist: Artist,
    val biography: String?,
    val headerImages: List<Image>,
    val topTracks: List<TopTrack>,
    val popularReleases: List<Album>,
    val appearsOn: List<Album>,
    val related: List<Artist>,
)

/** Who put a row in a playlist ([rowUid]: the row; [trackUri]: its song). */
data class RowAdder(val rowUid: String, val trackUri: String, val username: String)

/** Someone who can change a playlist: its owner, or a collaborator who joined it. */
data class PlaylistMember(
    val username: String, val name: String, val imageUrl: String?, val isOwner: Boolean,
    /** Permission level CONTRIBUTOR (adds and removes songs); otherwise a listener (VIEWER). */
    val isCollaborator: Boolean = !isOwner,
)
