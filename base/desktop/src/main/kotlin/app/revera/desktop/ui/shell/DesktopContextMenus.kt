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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File

internal fun copyTextToDesktopClipboard(text: String): Boolean {
    if (text.isEmpty()) return false
    return try {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        clipboard.setContents(StringSelection(text), null)
        true
    } catch (_: Exception) {
        false
    }
}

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
                    ContextMenuItem("Play Now") {
                        launchMenuAction(scope, services, navigator, "Could not start playback") {
                            services.playback.play(track)
                        }
                    },
                )
                add(
                    ContextMenuItem("Play Next") {
                        launchMenuAction(scope, services, navigator, "Could not queue track next") {
                            services.playback.enqueue(track, playNext = true)
                            navigator.showStatus("Queued \"${track.title}\" to play next")
                        }
                    },
                )
                add(
                    ContextMenuItem("Add to Queue") {
                        launchMenuAction(scope, services, navigator, "Could not add track to queue") {
                            services.playback.enqueue(track, playNext = false)
                            navigator.showStatus("Added \"${track.title}\" to queue")
                        }
                    },
                )
                add(
                    ContextMenuItem("Add to Playlist...") {
                        navigator.openAddToPlaylist(track)
                    },
                )
                add(
                    ContextMenuItem("Start Track Radio") {
                        launchMenuAction(scope, services, navigator, "Could not start track radio") {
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
                    ContextMenuItem("View Credits") {
                        navigator.openTrackCredits(track.uri, track.title)
                    },
                )
                add(
                    ContextMenuItem(if (isLiked) "Unlike" else "Like") {
                        launchMenuAction(scope, services, navigator, "Could not update liked status") {
                            val likedNow = services.library.toggleLike(track)
                            val label = if (likedNow) "Saved to Liked Songs" else "Removed from Liked Songs"
                            navigator.showStatus("$label: ${track.title}")
                        }
                    },
                )
                add(
                    ContextMenuItem("Download Offline") {
                        launchMenuAction(scope, services, navigator, "Could not enqueue download") {
                            services.downloads.enqueue(track)
                            navigator.showStatus("Download queued: ${track.title}")
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("hero.copy_link")) {
                        val shareTarget = buildDesktopShareUrl(track.uri) ?: track.uri
                        if (copyTextToDesktopClipboard(shareTarget)) {
                            navigator.showStatus(strings.t("hero.link_copied"))
                        } else {
                            navigator.showStatus(shareTarget)
                        }
                    },
                )
                val localPath = track.localPath?.takeIf { it.isNotBlank() }
                if (localPath != null) {
                    add(
                        ContextMenuItem("Reveal in File Manager") {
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
                    ContextMenuItem("Open") {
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
                    ContextMenuItem("Play") {
                        launchMenuAction(scope, services, navigator, "Could not start playback") {
                            services.playback.playContext(item.uri)
                            navigator.showStatus("Playing \"${item.title}\"")
                        }
                    },
                )
                if (item.kind == MediaKind.ARTIST || item.kind == MediaKind.ALBUM || item.kind == MediaKind.TRACK) {
                    add(
                        ContextMenuItem("Start Radio") {
                            launchMenuAction(scope, services, navigator, "Could not start radio") {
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
                        ContextMenuItem(if (isPinned) "Unpin Playlist" else "Pin Playlist") {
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
                        if (copyTextToDesktopClipboard(shareTarget)) {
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
