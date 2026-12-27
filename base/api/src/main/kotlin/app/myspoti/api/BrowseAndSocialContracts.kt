package app.myspoti.api

import kotlinx.coroutines.flow.StateFlow

interface Home {
    suspend fun feed(filter: HomeFilter = HomeFilter.ALL, itemsPerShelf: Int = 10): HomeFeed
    /** The feed of any facet Spotify offers, a sub-chip's too ([HomeChip.id], e.g. Music > Following). */
    suspend fun feed(facet: String, itemsPerShelf: Int = 10): HomeFeed =
        feed(HomeFilter.entries.firstOrNull { it.facet == facet } ?: HomeFilter.ALL, itemsPerShelf)
    suspend fun categories(): List<Category>
    suspend fun category(uri: Uri): BrowsePage
    /** New releases from the artists the user follows, newest first ("What's new"). */
    suspend fun whatsNew(offset: Int = 0, limit: Int = 50): Page<Album>
    /**
     * The "What's New" feed in full: the releases of the followed artists and the episodes of the
     * followed shows, each with its seen state (see [whatsNewSections]).
     */
    suspend fun whatsNewFeed(offset: Int = 0, limit: Int = 50, content: WhatsNewContent = WhatsNewContent.ALL): Page<WhatsNewItem>
    /** Marks entries of the feed seen ([WhatsNewItem.id]), as opening the Web Player's page does. */
    suspend fun markWhatsNewSeen(ids: List<String>)
}

interface Podcasts {
    suspend fun show(uri: Uri): Show
    /**
     * The episode's audio, resolved right before a download (the links are signed and expire).
     *
     * Spotify serves its own copy only as a Widevine-encrypted MP4; the clear file we can play
     * offline is the publisher's own upload ("passthrough"). It does not exist for
     * Spotify-exclusive shows, which report [EpisodeAudio.passthrough] = "NONE".
     */
    suspend fun audioUrl(uri: Uri): EpisodeAudio
    suspend fun episodes(uri: Uri, offset: Int = 0, limit: Int = 50): Page<Episode>
    suspend fun episode(uri: Uri): Episode
    suspend fun audiobook(uri: Uri): Audiobook
    suspend fun chapters(uri: Uri, offset: Int = 0, limit: Int = 50): Page<Episode>
    /** Episodes the user saved ("Your Episodes"). */
    suspend fun savedEpisodes(offset: Int = 0, limit: Int = 50): Page<Episode>
    suspend fun setEpisodeSaved(uri: Uri, saved: Boolean)
}

interface Users {
    suspend fun me(): Account
    suspend fun profile(userUri: Uri): UserProfile
    /** People following this user. */
    suspend fun followers(userUri: Uri): List<UserRef>
    /** People this user follows. */
    suspend fun following(userUri: Uri): List<UserRef>
    suspend fun top(range: TimeRange = TimeRange.SHORT_TERM, limit: Int = 10): TopContent
    suspend fun follow(userUris: List<Uri>)
    suspend fun unfollow(userUris: List<Uri>)
    suspend fun isFollowing(userUris: List<Uri>): List<Boolean>
    /** Whether this account blocked [userUri] (the Web Player's profile menu: `GET /socialgraph/v4/{me}/is-blocking/{user}`). */
    suspend fun isBlocked(userUri: Uri): Boolean
    /** Blocks [userUri] (`POST /socialgraph/v4/{me}/is-blocking/{user}`); Spotify also drops the follow between the two. */
    suspend fun blockUser(userUri: Uri)
    /** Lifts the block ([blockUser]'s `DELETE`). */
    suspend fun unblockUser(userUri: Uri)
    /**
     * What the people the account follows are listening to, latest first. Throws when Spotify
     * refuses the feed (an empty list means nobody shares their activity).
     */
    suspend fun friendActivity(): List<FriendActivity>
    /** Contexts played lately (Recents). */
    suspend fun history(): List<HistoryEntry>
    suspend fun setPrivateSession(on: Boolean)
}

interface TrackExtras {
    suspend fun lyrics(trackUri: Uri): Lyrics?
    suspend fun canvas(trackUri: Uri): Canvas?
    suspend fun credits(trackUri: Uri): Credits
    /** The track's radio, as a playlist uri to play. Works with artist uris too. */
    suspend fun radio(seedUri: Uri): Uri?
    /** Hide this track from recommendations, or show it again. */
    suspend fun setExcludedFromTaste(trackUri: Uri, excluded: Boolean)
    suspend fun isExcludedFromTaste(trackUris: List<Uri>): List<Boolean>
    /** "Don't play this artist": the artist is kept out of recommendations and radios. */
    suspend fun setArtistBanned(artistUri: Uri, banned: Boolean)
    suspend fun isArtistBanned(artistUris: List<Uri>): List<Boolean>
}

interface Devices {
    /** Spotify Connect devices of the account, this app's player included. */
    val devices: StateFlow<List<Device>>
    suspend fun refresh()
    suspend fun transfer(deviceId: String, play: Boolean = true)
    /** Brings playback back to this app. */
    suspend fun pullHere()
    /** Sets the volume of the Connect device [deviceId] ([level] 0 to 1); false when it could not be sent this way. */
    suspend fun setVolume(deviceId: String, level: Double): Boolean = false
}

interface Jam {
    suspend fun availability(): JamAvailability
    val session: StateFlow<JamSession?>
    suspend fun refresh()
    suspend fun start(): JamSession
    suspend fun join(joinToken: String): JamSession
    suspend fun leave()
    suspend fun end()
    suspend fun inviteLink(): String?
    suspend fun removeMember(userUri: Uri)
    suspend fun setParticipantVolumeControl(on: Boolean)
}

/**
 * Spotify Blend. A Blend starts as an invitation link; the Blend playlist itself only exists
 * once someone else has joined through it. An existing Blend is an ordinary playlist
 * ([Playlist.isBlend]), opened with [Playlists].
 */
interface Blends {
    /** Makes a new invitation. */
    suspend fun invite(): BlendInvite
    /** What an invitation (its link or its bare id) leads to for this account. */
    suspend fun invitation(linkOrId: String): BlendInvitation
    /** Joins through an invitation; the uri of the Blend playlist. */
    suspend fun join(linkOrId: String): Uri
    /** Who is in the Blend [playlist], and the link to invite more people. */
    suspend fun group(playlist: Uri): BlendGroup
    /** The Blend's taste-match card, or null when Spotify has none for it. */
    suspend fun story(playlist: Uri): BlendStory?
    suspend fun rename(playlist: Uri, name: String)
    /** Leaves the Blend: it goes from the library, the others keep it. */
    suspend fun leave(playlist: Uri)
}

interface Recents {
    /**
     * What the account played lately, newest first, as the Web Player lists it: context rows
     * (playlists, albums, artists, shows) followed by the plays they collected, with the group
     * keys the page regroups them by (see [groupRecents]).
     */
    suspend fun recentEntries(offset: Int = 0, limit: Int = 50): Page<RecentEntry>
}
