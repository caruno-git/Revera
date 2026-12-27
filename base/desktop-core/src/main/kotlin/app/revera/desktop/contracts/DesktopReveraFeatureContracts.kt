/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.contracts

import app.myspoti.api.MediaKind
import app.myspoti.api.Uri
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File

data class DesktopHomeChip(
    val id: String,
    val label: String,
    val subChips: List<DesktopHomeChip> = emptyList(),
)

data class DesktopHomeFeedSnapshot(
    val greeting: String = "",
    val chips: List<DesktopHomeChip> = emptyList(),
    val activeFacet: String = "",
    val shelves: List<DesktopHomeShelf> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

enum class DesktopWhatsNewFilter(val label: String) {
    ALL("All"),
    MUSIC("Music"),
    PODCASTS("Podcasts & Shows"),
}

data class DesktopWhatsNewItem(
    val id: String,
    val uri: Uri,
    val kind: MediaKind,
    val title: String,
    val subtitle: String,
    val imageUrl: String? = null,
    val releaseDateMs: Long = 0L,
    val releaseLabel: String = "",
    val durationMs: Long = 0L,
    val unseen: Boolean = false,
    val explicit: Boolean = false,
)

data class DesktopWhatsNewSnapshot(
    val filter: DesktopWhatsNewFilter = DesktopWhatsNewFilter.ALL,
    val newItems: List<DesktopWhatsNewItem> = emptyList(),
    val earlierItems: List<DesktopWhatsNewItem> = emptyList(),
    val unseenCount: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
)

data class DesktopRecentEntry(
    val uri: Uri,
    val kind: MediaKind,
    val title: String,
    val subtitle: String = "",
    val imageUrl: String? = null,
    val durationMs: Long = 0L,
    val playedAtMs: Long = 0L,
    val typeLabel: String? = null,
    val groupCount: Int? = null,
    val source: DesktopTrackSource = DesktopTrackSource.SPOTIFY_WEB,
)

data class DesktopRecentsSnapshot(
    val entries: List<DesktopRecentEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

data class DesktopCategoryItem(
    val uri: Uri,
    val title: String,
    val imageUrl: String? = null,
    val colorHex: String? = null,
)

data class DesktopFriendActivity(
    val userUri: Uri,
    val userName: String,
    val userAvatarUrl: String? = null,
    val trackUri: Uri,
    val trackTitle: String,
    val artistName: String,
    val artistUri: Uri? = null,
    val albumName: String? = null,
    val albumImageUrl: String? = null,
    val contextName: String? = null,
    val contextUri: Uri? = null,
    val timestampMs: Long = 0L,
)

enum class DesktopRecapRange(val label: String) {
    SHORT_TERM("Last 4 Weeks"),
    MEDIUM_TERM("Last 6 Months"),
    LONG_TERM("All Time"),
}

@Serializable
data class DesktopLocalPlayRecord(
    val trackId: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val playedAtMs: Long = 0L,
)

data class DesktopLocalPlaySummary(
    val name: String,
    val subtitle: String,
    val playCount: Int,
    val totalMs: Long,
    val coverUrl: String? = null,
)

data class DesktopRecapSnapshot(
    val range: DesktopRecapRange = DesktopRecapRange.SHORT_TERM,
    val topTracks: List<DesktopAudioTrack> = emptyList(),
    val topArtists: List<DesktopMediaItem> = emptyList(),
    val localPlayCount: Int = 0,
    val localListeningMinutes: Long = 0L,
    val topLocalTracks: List<DesktopLocalPlaySummary> = emptyList(),
    val topLocalArtists: List<DesktopLocalPlaySummary> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

@Serializable
data class DesktopRadioStation(
    val uuid: String,
    val name: String,
    val streamUrl: String,
    val homepage: String = "",
    val favicon: String = "",
    val tags: List<String> = emptyList(),
    val country: String = "",
    val countryCode: String = "",
    val language: String = "",
    val codec: String = "",
    val bitrateKbps: Int = 0,
    val votes: Int = 0,
    val hls: Boolean = false,
) {
    fun toAudioTrack(): DesktopAudioTrack = DesktopAudioTrack(
        id = "radio-$uuid",
        uri = "radio:station:$uuid",
        title = name,
        artist = buildList {
            if (country.isNotBlank()) add(country)
            tags.take(2).forEach { add(it) }
        }.joinToString(" · ").ifBlank { "Live Radio" },
        album = codec.uppercase().ifBlank { "Live Radio" },
        durationMs = 0L,
        coverUrl = favicon.ifBlank { null },
        source = DesktopTrackSource.LIVE_RADIO,
        streamUrl = streamUrl,
        codec = codec.ifBlank { null },
        bitrateKbps = bitrateKbps.takeIf { it > 0 },
        isLive = true,
    )
}

data class DesktopRadioTag(
    val name: String,
    val stationCount: Int,
)

data class DesktopRadioSnapshot(
    val query: String = "",
    val selectedTag: String? = null,
    val stations: List<DesktopRadioStation> = emptyList(),
    val favorites: List<DesktopRadioStation> = emptyList(),
    val popularTags: List<DesktopRadioTag> = emptyList(),
    val unplayableFilteredCount: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
)

interface DesktopRadioService {
    val snapshot: StateFlow<DesktopRadioSnapshot>

    suspend fun loadInitial()

    suspend fun search(query: String, tag: String? = null)

    suspend fun randomStation(): DesktopRadioStation?

    suspend fun toggleFavorite(station: DesktopRadioStation): Boolean

    fun isFavorite(uuid: String): Boolean
}

data class DesktopTrackCredits(
    val trackTitle: String,
    val roles: List<Pair<String, List<String>>> = emptyList(),
    val source: String? = null,
)

enum class DesktopJamMode {
    NONE,
    SPOTIFY_JAM,
    SPOTIFY_MIRROR,
    REVERA_ROOM,
}

data class DesktopJamMember(
    val uri: Uri,
    val name: String,
    val avatarUrl: String? = null,
    val isHost: Boolean = false,
)

data class DesktopJamSnapshot(
    val available: Boolean = false,
    val active: Boolean = false,
    val busy: Boolean = false,
    val sessionId: String? = null,
    val inviteUrl: String? = null,
    val isHost: Boolean = false,
    val members: List<DesktopJamMember> = emptyList(),
    val error: String? = null,
    val mode: DesktopJamMode = DesktopJamMode.NONE,
    val canHostSpotifyJam: Boolean = false,
    val mirroringLocally: Boolean = false,
    val allowGuestControl: Boolean = true,
    val syncDriftMs: Long = 0L,
    val syncStatus: String? = null,
    val relayUrl: String? = null,
)

data class DesktopAbLoopState(
    val pointAMs: Long? = null,
    val pointBMs: Long? = null,
) {
    val active: Boolean
        get() = pointAMs != null && pointBMs != null && pointBMs > pointAMs
}

data class DesktopTrackCanvas(
    val trackUri: Uri,
    val videoUrl: String,
    val sequenceFile: File,
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val durationMs: Long,
)

interface DesktopCanvasService {
    fun peekReady(trackUri: Uri): DesktopTrackCanvas? = null

    suspend fun resolveCanvas(trackUri: Uri): DesktopTrackCanvas? = null

    suspend fun warmTrackCanvas(trackUri: Uri) = Unit

    suspend fun clearCache() = Unit
}

object NoopDesktopCanvasService : DesktopCanvasService
