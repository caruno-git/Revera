package app.myspoti.api

import kotlinx.coroutines.flow.StateFlow

/** Entry point the UI talks to. One instance per signed-in account. */
interface MyspotiApi {
    val player: Player
    val search: Search
    val catalog: Catalog
    val library: Library
    val playlists: Playlists
    val home: Home
    val podcasts: Podcasts
    val users: Users
    val extras: TrackExtras
    val devices: Devices
    val jam: Jam
    /** Blends ("Mix à plusieurs"): playlists made of several people's taste, joined through an invitation link. */
    val blends: Blends
    /** The account's "Recently played", as Spotify's own list has it. */
    val recents: Recents

    /** False until the playback engine is ready to take commands. */
    val ready: StateFlow<Boolean>
}

interface Player {
    /** Latest state, null when no playback session exists yet. */
    val state: StateFlow<PlayerState?>
    val queue: StateFlow<Queue?>

    /**
     * Plays [contextUri] (playlist, album, artist, show, collection...) starting at [trackUri] or [index].
     * With [order], the context's songs play in that order instead of the context's own (a sorted playlist).
     */
    suspend fun play(contextUri: Uri, trackUri: Uri? = null, index: Int? = null, positionMs: Long? = null, order: List<Uri>? = null)
    suspend fun pause()
    /** [pause] after a fade of [fadeMs] (the sleep timer); cancelling it keeps playing. */
    suspend fun pauseSlowly(fadeMs: Long) = pause()
    suspend fun resume()
    suspend fun seek(positionMs: Long)
    suspend fun next()
    suspend fun previous()
    suspend fun setShuffle(on: Boolean)
    suspend fun setRepeat(mode: Repeat)
    suspend fun addToQueue(uris: List<Uri>)
    suspend fun removeFromQueue(items: List<NowPlaying>)
    suspend fun clearQueue()
    /** Jumps to an item of [Queue.queued] or [Queue.nextUp]. */
    suspend fun skipTo(item: NowPlaying)
    /** "Play next": before everything already queued. */
    suspend fun playNext(uris: List<Uri>)
    /** Queues [uris] just before [before], an item of [Queue.queued] or [Queue.nextUp]. */
    suspend fun insertInQueue(uris: List<Uri>, before: NowPlaying)
    /** Moves [item] just before or after [target], in the same part of the queue. */
    suspend fun moveInQueue(item: NowPlaying, target: NowPlaying, after: Boolean)

    /** Volume from 0.0 to 1.0. */
    suspend fun volume(): Double
    suspend fun setVolume(level: Double)
    /** Playback speed (podcasts): 0.5 to 3.5. */
    suspend fun setSpeed(speed: Double)
    /**
     * Unheard on this phone while it keeps playing: an extension plays the song itself and only
     * mirrors it here. The app then ignores this player's state ([localMute]).
     */
    suspend fun setLocalMute(on: Boolean) {}
    val localMute: Boolean get() = false
}

interface Search {
    /** Top results of every music kind at once, for the search screen's first view. */
    suspend fun all(query: String, limit: Int = 10): SearchResults
    suspend fun tracks(query: String, offset: Int = 0, limit: Int = 30): Page<Track>
    suspend fun artists(query: String, offset: Int = 0, limit: Int = 30): Page<Artist>
    suspend fun albums(query: String, offset: Int = 0, limit: Int = 30): Page<Album>
    suspend fun playlists(query: String, offset: Int = 0, limit: Int = 30): Page<Playlist>
    suspend fun shows(query: String, offset: Int = 0, limit: Int = 30): Page<MediaCard>
    suspend fun episodes(query: String, offset: Int = 0, limit: Int = 30): Page<Episode>
    suspend fun audiobooks(query: String, offset: Int = 0, limit: Int = 30): Page<MediaCard>
    suspend fun users(query: String, offset: Int = 0, limit: Int = 30): Page<MediaCard>
    suspend fun genres(query: String, offset: Int = 0, limit: Int = 30): Page<MediaCard>
    /** Completions while typing. */
    suspend fun suggestions(query: String, limit: Int = 10): List<String>
    suspend fun recent(): List<MediaCard>
    suspend fun clearRecent()
}

interface Catalog {
    suspend fun track(uri: Uri): Track
    suspend fun album(uri: Uri): Album
    suspend fun albumTracks(uri: Uri, offset: Int = 0, limit: Int = 50): Page<Track>
    suspend fun artist(uri: Uri): Artist
    suspend fun artistTopTracks(uri: Uri): List<Track>
    suspend fun artistPage(uri: Uri): ArtistPage
    /** The recording's ISRC (to match the same recording on other platforms). */
    suspend fun isrc(trackUri: Uri): String?
    /** Albums, singles and compilations, newest first. */
    suspend fun discography(uri: Uri, offset: Int = 0, limit: Int = 50): Page<Album>
    suspend fun relatedArtists(uri: Uri): List<Artist>
    suspend fun appearsOn(uri: Uri): List<Album>
    /** "More like this" albums for a track. */
    suspend fun similarAlbums(trackUri: Uri, limit: Int = 20): List<Album>
}
