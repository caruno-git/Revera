package com.music.spotui.data.entity

/** Everything the album / playlist page shows, loaded by Spotify id. */
@kotlinx.serialization.Serializable
data class ContextPageModel(
    val uri: String,
    val type: String, // "album" | "playlist"
    val name: String,
    val coverUri: String,
    val description: String = "",
    val ownerName: String = "",
    val ownerAvatar: String = "",
    val ownerUri: String = "",
    val metaLine: String = "",
    val explicit: Boolean = false,
    val tracks: List<SongsModel> = emptyList(),
    val complete: Boolean = true,
    /** A Spotify Blend: its page shows the members and the taste match. */
    val isBlend: Boolean = false,
    /** A member who is not the owner and may leave (`canCancelMembership`). */
    val canLeave: Boolean = false,
    /** Under an album's songs: its full release date, then its label and copyright lines, as Spotify shows them. */
    val footer: List<String> = emptyList(),
    /** Read as far as it went ([complete], so nothing waits for more), but songs are missing: a page of it failed. */
    val partial: Boolean = false,
) {
    /** Every song of the list is here: only then may a stored copy, or the list's downloads, follow it. */
    val whole: Boolean get() = complete && !partial

    /** Whether [read], the list as it comes in, is only a part of this one: this one stays on screen. */
    fun isFullerThan(read: ContextPageModel): Boolean =
        uri == read.uri && tracks.size > read.tracks.size && (!read.complete || (read.partial && complete))
}
