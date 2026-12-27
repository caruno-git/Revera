/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import app.myspoti.api.MediaKind
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopMediaItem
import app.revera.desktop.runtime.buildDesktopShareUrl
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.copyToDesktopClipboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DesktopTrackContextMenu(
    track: DesktopAudioTrack,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
    content: @Composable () -> Unit,
) {
    val likedTracks by services.library.likedTracks.collectAsState()
    val strings = LocalReveraStrings.current
    val isLiked = remember(likedTracks, track.uri) {
        likedTracks.any { it.uri == track.uri }
    }

    ContextMenuArea(
        items = {
            buildList {
                add(
                    ContextMenuItem(strings.t("menu.play_now", "Play Now")) {
                        launchMenuAction(scope, services, navigator, strings.t("recents.playback_failed", "Could not start playback")) {
                            services.playback.play(track)
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("row.play_next", "Play Next")) {
                        launchMenuAction(scope, services, navigator, "Could not queue track next") {
                            services.playback.enqueue(track, playNext = true)
                            navigator.showStatus("Queued \"${track.title}\" to play next")
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("row.add_to_queue", "Add to Queue")) {
                        launchMenuAction(scope, services, navigator, "Could not add track to queue") {
                            services.playback.enqueue(track, playNext = false)
                            navigator.showStatus("Added \"${track.title}\" to queue")
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("row.add_to_playlist", "Add to Playlist\u2026")) {
                        navigator.openAddToPlaylist(track)
                    },
                )
                add(
                    ContextMenuItem(strings.t("row.start_radio", "Start Track Radio")) {
                        launchMenuAction(scope, services, navigator, strings.t("context.radio_start_failed", "Could not start radio")) {
                            val radioContext = services.library.startRadioFrom(track.uri)
                            if (radioContext != null) {
                                navigator.navigate(
                                    DesktopRoute.ContextDetail(
                                        uri = radioContext.uri,
                                        kind = radioContext.kind,
                                        titleHint = radioContext.title,
                                    ),
                                )
                                navigator.showStatus("Started radio from \"${track.title}\"")
                            } else {
                                navigator.showStatus("Track radio is unavailable for \"${track.title}\"")
                            }
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("row.view_credits", "View Credits")) {
                        navigator.openTrackCredits(track.uri, track.title)
                    },
                )
                add(
                    ContextMenuItem(if (isLiked) strings.t("menu.unlike", "Unlike") else strings.t("menu.like", "Like")) {
                        launchMenuAction(scope, services, navigator, "Could not update liked status") {
                            val likedNow = services.library.toggleLike(track)
                            val label = if (likedNow) "Saved to Liked Songs" else "Removed from Liked Songs"
                            navigator.showStatus("$label: ${track.title}")
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("menu.download_offline", "Download Offline")) {
                        launchMenuAction(scope, services, navigator, "Could not enqueue download") {
                            services.downloads.enqueue(track)
                            navigator.showStatus("Download queued: ${track.title}")
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("hero.copy_link")) {
                        val shareTarget = buildDesktopShareUrl(track.uri) ?: track.uri
                        if (copyToDesktopClipboard(shareTarget)) {
                            navigator.showStatus(strings.t("hero.link_copied"))
                        } else {
                            navigator.showStatus(shareTarget)
                        }
                    },
                )
                val localPath = track.localPath?.takeIf { it.isNotBlank() }
                if (localPath != null) {
                    add(
                        ContextMenuItem(strings.t("row.reveal_file", "Reveal in File Manager")) {
                            launchMenuAction(scope, services, navigator, "Could not open file manager") {
                                val revealed = withContext(Dispatchers.IO) {
                                    services.os.revealInFileManager(File(localPath))
                                }
                                if (!revealed) {
                                    navigator.showStatus("Could not locate file on disk")
                                }
                            }
                        },
                    )
                }
            }
        },
        content = content,
    )
}

@Composable
fun DesktopMediaContextMenu(
    item: DesktopMediaItem,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
    content: @Composable () -> Unit,
) {
    val playlists by services.library.playlists.collectAsState()
    val settings by services.settings.settings.collectAsState()
    val strings = LocalReveraStrings.current
    val isPinned = remember(playlists, settings.pinnedPlaylistUris, item.uri) {
        playlists.firstOrNull { it.uri == item.uri }?.pinned
            ?: (item.uri in settings.pinnedPlaylistUris)
    }

    ContextMenuArea(
        items = {
            buildList {
                add(
                    ContextMenuItem(strings.t("menu.open", "Open")) {
                        if (item.kind == MediaKind.TRACK || item.kind == MediaKind.EPISODE) {
                            launchMenuAction(scope, services, navigator, "Could not play item") {
                                services.playback.playContext(item.uri)
                            }
                        } else {
                            navigator.navigate(
                                DesktopRoute.ContextDetail(
                                    uri = item.uri,
                                    kind = item.kind,
                                    titleHint = item.title,
                                ),
                            )
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("hero.play", "Play")) {
                        launchMenuAction(scope, services, navigator, strings.t("recents.playback_failed", "Could not start playback")) {
                            services.playback.playContext(item.uri)
                            navigator.showStatus("Playing \"${item.title}\"")
                        }
                    },
                )
                if (item.kind == MediaKind.ARTIST || item.kind == MediaKind.ALBUM || item.kind == MediaKind.TRACK) {
                    add(
                        ContextMenuItem(strings.t("hero.start_radio", "Start Radio")) {
                            launchMenuAction(scope, services, navigator, strings.t("context.radio_start_failed", "Could not start radio")) {
                                val radioContext = services.library.startRadioFrom(item.uri)
                                if (radioContext != null) {
                                    navigator.navigate(
                                        DesktopRoute.ContextDetail(
                                            uri = radioContext.uri,
                                            kind = radioContext.kind,
                                            titleHint = radioContext.title,
                                        ),
                                    )
                                    navigator.showStatus("Started radio from \"${item.title}\"")
                                } else {
                                    navigator.showStatus("Radio is unavailable for \"${item.title}\"")
                                }
                            }
                        },
                    )
                }
                if (item.kind == MediaKind.PLAYLIST) {
                    add(
                        ContextMenuItem(if (isPinned) strings.t("hero.unpin", "Unpin Playlist") else strings.t("hero.pin", "Pin Playlist")) {
                            launchMenuAction(scope, services, navigator, "Could not update playlist pin") {
                                services.library.togglePinPlaylist(item.uri)
                                val verb = if (isPinned) "Unpinned" else "Pinned"
                                navigator.showStatus("$verb \"${item.title}\"")
                            }
                        },
                    )
                }
                add(
                    ContextMenuItem(strings.t("hero.copy_link")) {
                        val shareTarget = buildDesktopShareUrl(item.uri) ?: item.uri
                        if (copyToDesktopClipboard(shareTarget)) {
                            navigator.showStatus(strings.t("hero.link_copied"))
                        } else {
                            navigator.showStatus(shareTarget)
                        }
                    },
                )
            }
        },
        content = content,
    )
}

private fun launchMenuAction(
    scope: CoroutineScope,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    failurePrefix: String,
    block: suspend () -> Unit,
) {
    scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopContextMenus", "$failurePrefix: ${e.message}", e)
            val detail = e.message?.takeIf { it.isNotBlank() }
            navigator.showStatus(if (detail != null) "$failurePrefix: $detail" else failurePrefix)
        }
    }
}
