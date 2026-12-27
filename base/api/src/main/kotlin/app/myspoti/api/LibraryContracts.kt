package app.myspoti.api

import kotlinx.coroutines.flow.Flow

interface Library {
    /** Whether each uri (track, album, artist, show, playlist) is saved, in the same order. */
    suspend fun contains(uris: List<Uri>): List<Boolean>
    suspend fun add(uris: List<Uri>)
    suspend fun remove(uris: List<Uri>)

    /** The "Your Library" list, as the Web Player shows it. [folderUri] opens a folder. */
    suspend fun items(
        filter: LibraryFilter = LibraryFilter.ALL,
        sort: LibrarySort = LibrarySort.RECENTS,
        folderUri: Uri? = null,
        offset: Int = 0,
        limit: Int = 50,
    ): Page<LibraryItem>

    suspend fun likedTracks(offset: Int = 0, limit: Int = 50): Page<SavedTrack>
    suspend fun pin(uri: Uri)
    suspend fun unpin(uri: Uri)

    suspend fun createFolder(name: String, parentFolderUri: Uri? = null): Uri
    suspend fun renameFolder(folderUri: Uri, name: String)
    suspend fun deleteFolder(folderUri: Uri)
    /** Moves a playlist or folder into [folderUri] (null = top level). */
    suspend fun moveToFolder(uri: Uri, folderUri: Uri?)

    /** Pushed when the library changes, from this device or another one. */
    val changes: Flow<Unit>
}

interface Playlists {
    suspend fun playlist(uri: Uri): Playlist
    suspend fun tracks(uri: Uri, offset: Int = 0, limit: Int = 100): Page<Track>
    /** Every row, sorted on the client (the server has no sort). Use [sortedFor] to sort rows already loaded. */
    suspend fun sortedTracks(uri: Uri, sort: PlaylistSort = PlaylistSort.CUSTOM, descending: Boolean = false): List<Track>
    /** The user's own playlists and the ones they follow, in library order, folders flattened. */
    suspend fun mine(): List<Playlist>
    /** Explicit refresh; uncached providers may use the existing implementation. */
    suspend fun mine(forceRefresh: Boolean): List<Playlist> = mine()
    /** Playlists the user may add tracks to. */
    suspend fun editable(): List<Playlist>

    /** A new playlist at the top of the library, or at the top of [folderUri]. */
    suspend fun create(name: String, folderUri: Uri? = null): Uri
    suspend fun rename(uri: Uri, name: String)
    suspend fun setDescription(uri: Uri, description: String)
    /** Who may see or change the playlist (owner only). */
    suspend fun access(uri: Uri): PlaylistAccess
    suspend fun setAccess(uri: Uri, access: PlaylistAccess)
    /** Shown on the user's profile (the official "Add to profile"); a private playlist never is. */
    suspend fun published(uri: Uri): Boolean
    suspend fun setPublished(uri: Uri, published: Boolean)
    /** Public playlists show on the profile and in search; private ones only to the owner. */
    suspend fun setPublic(uri: Uri, public: Boolean) = setAccess(uri, if (public) PlaylistAccess.PUBLIC else PlaylistAccess.PRIVATE)
    /** Collaborative playlists let other users add and remove tracks (owner only). */
    suspend fun setCollaborative(uri: Uri, collaborative: Boolean) = setAccess(uri, if (collaborative) PlaylistAccess.COLLABORATIVE else PlaylistAccess.PUBLIC)
    /** A new cover (JPEG bytes), or null to go back to the generated one. */
    suspend fun setCover(uri: Uri, jpeg: ByteArray?)
    /** Removes the playlist from the library (owners: deletes it; it can be restored for 90 days). */
    suspend fun delete(uri: Uri)
    suspend fun follow(uri: Uri)
    suspend fun unfollow(uri: Uri)
    /**
     * Joins a collaborative playlist through the `pt` token of its invitation link
     * (`open.spotify.com/playlist/{id}?si=…&pt={token}`): the account becomes a member with the
     * level the token grants and the playlist is put in the library when it is not there yet.
     * Fails (HTTP 400) when the token is wrong or has expired. Returns the level granted.
     */
    suspend fun join(uri: Uri, invitationToken: String): PlaylistAccess

    /**
     * The invitation link of a collaborative playlist (owner): whoever opens it becomes a
     * collaborator ([join]). A plain link only lets people see the playlist. Valid 7 days.
     */
    suspend fun collaboratorInvite(uri: Uri): String

    /** The owner and the collaborators of a playlist (just the owner when it is not shared). */
    suspend fun members(uri: Uri): List<PlaylistMember>

    /**
     * Leaves a playlist this account joined as a collaborator ([Playlist.canLeave]): the page's
     * `PlaylistPermissionsAPI.removeMember(uri, ownUsername)`. A private one (owner-only base
     * permission) also leaves the library, as in the Web Player's dialog.
     */
    suspend fun leave(uri: Uri)

    /**
     * Owner: turns a member into a collaborator or back into a listener (the "Shared with" list's
     * menu): `PlaylistPermissionsAPI.setMemberPermission(uri, username, "CONTRIBUTOR" | "VIEWER")`.
     */
    suspend fun setMemberCollaborator(uri: Uri, username: String, collaborator: Boolean)

    /** Owner: removes a member from the playlist (`PlaylistPermissionsAPI.removeMember(uri, username)`). */
    suspend fun removeMember(uri: Uri, username: String)

    /**
     * Owner: stops collaborating. Every collaborator becomes a listener when the playlist is private
     * (not listed on the profile), or is removed from it when it is public; then the base permission
     * goes back to private / public. The invitation links already shared are NOT revoked: the Web
     * Player has no call for it (they expire by themselves, after 7 days).
     */
    suspend fun stopCollaboration(uri: Uri)

    /** Who added each row of a playlist (shown on collaborative ones). */
    suspend fun addedBy(uri: Uri): List<RowAdder>

    suspend fun addTracks(uri: Uri, trackUris: List<Uri>)
    /** Rows are addressed by [Track.uid]. */
    suspend fun removeTracks(uri: Uri, uids: List<String>)
    suspend fun moveTracks(uri: Uri, uids: List<String>, beforeUid: String?)
    /** Tracks Spotify suggests adding at the bottom of the playlist. */
    suspend fun recommended(uri: Uri, limit: Int = 10, skip: List<Uri> = emptyList()): List<Track>
}
