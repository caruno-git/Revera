/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.ui.graphics.ImageBitmap
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopContextPage
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.ReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import kotlinx.coroutines.CancellationException

internal suspend fun playContextPage(
    page: DesktopContextPage,
    displayedTracks: List<DesktopAudioTrack>,
    trimmedFilter: String,
    sortState: DesktopTrackSortState,
    isPlayingThisContext: Boolean,
    shuffleActive: Boolean,
    services: DesktopAppServices,
) {
    val isUser = page.kind == MediaKind.USER
    when {
        isPlayingThisContext -> services.playback.togglePlayPause()
        page.uri.startsWith("spotify:") && !isUser && displayedTracks.isNotEmpty() -> {
            val customOrder = trimmedFilter.isNotBlank() ||
                sortState.column != DesktopTrackSortColumn.INDEX ||
                !sortState.ascending
            val uris = displayedTracks.map { it.uri }
            services.playback.playContext(
                uri = page.uri,
                startTrackUri = if (shuffleActive) null else uris.first(),
                order = if (customOrder) uris else null,
                preloadedTracks = displayedTracks,
            )
        }
        displayedTracks.isNotEmpty() -> {
            val queue = if (shuffleActive) displayedTracks.shuffled() else displayedTracks
            services.playback.play(queue.first(), queue)
        }
        !isUser -> services.playback.playContext(page.uri)
    }
}

internal suspend fun downloadAllContextTracks(
    page: DesktopContextPage,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    strings: ReveraStrings,
) {
    var queued = 0
    for (track in page.tracks) {
        try {
            services.downloads.enqueue(track)
            queued += 1
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("ContextDetail", "Download enqueue skipped for ${track.uri}: ${e.message}")
        }
    }
    navigator.showStatus(strings.tf("context.download_queued", queued))
}

internal suspend fun startContextRadio(
    uri: String,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    strings: ReveraStrings,
) {
    val radio = runTrackAction(navigator, strings.t("context.radio_start_failed", "Could not start radio")) { services.library.startRadioFrom(uri) }
    when {
        radio != null && radio.uri.isNotBlank() -> navigator.navigate(DesktopRoute.ContextDetail(radio.uri, radio.kind, radio.title))
        radio != null && radio.tracks.isNotEmpty() -> services.playback.play(radio.tracks.first(), radio.tracks)
        else -> navigator.showStatus(strings.t("context.radio_unavailable", "Radio is unavailable for this item"))
    }
}

internal fun navigateToContextCreator(
    uri: String?,
    name: String,
    navigator: DesktopNavigator,
) {
    if (!uri.isNullOrBlank()) {
        val kind = if (uri.startsWith("spotify:user:")) MediaKind.USER else MediaKind.ARTIST
        navigator.navigate(DesktopRoute.ContextDetail(uri, kind, name))
    } else if (name.isNotBlank()) {
        navigator.navigate(DesktopRoute.Search(initialQuery = name))
    }
}

internal suspend fun updateContextPlaylistDetails(
    page: DesktopContextPage,
    nextName: String,
    nextDesc: String,
    coverEdit: PlaylistCoverEdit,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    strings: ReveraStrings,
    onCoverPreviewChange: (replacedFromUrl: String?, preview: ImageBitmap?) -> Unit,
    onRefreshRequested: () -> Unit,
) {
    runTrackAction(navigator, strings.t("context.playlist_update_failed", "Could not update playlist details")) {
        if (nextName != page.title || nextDesc != page.description.orEmpty()) {
            services.library.updatePlaylistDetails(page.uri, nextName, nextDesc)
        }
        when (coverEdit) {
            is PlaylistCoverEdit.Replace -> {
                onCoverPreviewChange(page.imageUrl, coverEdit.preview)
                services.library.setPlaylistCover(page.uri, coverEdit.jpeg)
            }
            PlaylistCoverEdit.Remove -> {
                onCoverPreviewChange(null, null)
                services.library.setPlaylistCover(page.uri, null)
            }
            PlaylistCoverEdit.Keep -> Unit
        }
        onRefreshRequested()
    }
}

internal suspend fun createCollaboratorInvite(
    playlistUri: String,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    strings: ReveraStrings,
) {
    runTrackAction(navigator, strings.t("context.invite_failed", "Could not create collaborator invite")) {
        val inviteUrl = services.library.createPlaylistInviteLink(playlistUri)
        if (!inviteUrl.isNullOrBlank()) {
            copyToDesktopClipboard(inviteUrl)
            navigator.showStatus(strings.t("hero.invite_copied"))
        }
    }
}
