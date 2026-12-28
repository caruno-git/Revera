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
                        val failMsg = if (strings.isRussian) {
                            "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043F\u043E\u0441\u0442\u0430\u0432\u0438\u0442\u044C \u0442\u0440\u0435\u043A \u0441\u043B\u0435\u0434\u0443\u044E\u0449\u0438\u043C"
                        } else {
                            "Could not queue track next"
                        }
                        launchMenuAction(scope, services, navigator, failMsg) {
                            services.playback.enqueue(track, playNext = true)
                            val okMsg = if (strings.isRussian) {
                                "\u0421\u043B\u0435\u0434\u0443\u044E\u0449\u0438\u0439 \u0432 \u043E\u0447\u0435\u0440\u0435\u0434\u0438: ${track.title}"
                            } else {
                                "Queued \"${track.title}\" to play next"
                            }
                            navigator.showStatus(okMsg)
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("row.add_to_queue", "Add to Queue")) {
                        val failMsg = if (strings.isRussian) {
                            "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0434\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u0442\u0440\u0435\u043A \u0432 \u043E\u0447\u0435\u0440\u0435\u0434\u044C"
                        } else {
                            "Could not add track to queue"
                        }
                        launchMenuAction(scope, services, navigator, failMsg) {
                            services.playback.enqueue(track, playNext = false)
                            val okMsg = if (strings.isRussian) {
                                "\u0414\u043E\u0431\u0430\u0432\u043B\u0435\u043D\u043E \u0432 \u043E\u0447\u0435\u0440\u0435\u0434\u044C: ${track.title}"
                            } else {
                                "Added \"${track.title}\" to queue"
                            }
                            navigator.showStatus(okMsg)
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
                                val okMsg = if (strings.isRussian) {
                                    "\u0417\u0430\u043F\u0443\u0449\u0435\u043D\u043E \u0440\u0430\u0434\u0438\u043E \u043F\u043E \u0442\u0440\u0435\u043A\u0443 \u00AB${track.title}\u00BB"
                                } else {
                                    "Started radio from \"${track.title}\""
                                }
                                navigator.showStatus(okMsg)
                            } else {
                                navigator.showStatus(strings.t("context.radio_unavailable"))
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
                        val failMsg = if (strings.isRussian) {
                            "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0438\u0437\u0431\u0440\u0430\u043D\u043D\u043E\u0435"
                        } else {
                            "Could not update liked status"
                        }
                        launchMenuAction(scope, services, navigator, failMsg) {
                            val likedNow = services.library.toggleLike(track)
                            val label = if (likedNow) {
                                if (strings.isRussian) {
                                    "\u0421\u043E\u0445\u0440\u0430\u043D\u0435\u043D\u043E \u0432 \u00AB\u041B\u044E\u0431\u0438\u043C\u044B\u0435 \u0442\u0440\u0435\u043A\u0438\u00BB"
                                } else {
                                    "Saved to Liked Songs"
                                }
                            } else {
                                if (strings.isRussian) {
                                    "\u0423\u0434\u0430\u043B\u0435\u043D\u043E \u0438\u0437 \u00AB\u041B\u044E\u0431\u0438\u043C\u044B\u0445 \u0442\u0440\u0435\u043A\u043E\u0432\u00BB"
                                } else {
                                    "Removed from Liked Songs"
                                }
                            }
                            navigator.showStatus("$label: ${track.title}")
                        }
                    },
                )
                add(
                    ContextMenuItem(strings.t("menu.download_offline", "Download Offline")) {
                        val failMsg = if (strings.isRussian) {
                            "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u0434\u043E\u0431\u0430\u0432\u0438\u0442\u044C \u0432 \u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0438"
                        } else {
                            "Could not start download"
                        }
                        launchMenuAction(scope, services, navigator, failMsg) {
                            services.downloads.enqueue(track)
                            val okMsg = if (strings.isRussian) {
                                "\u0414\u043E\u0431\u0430\u0432\u043B\u0435\u043D\u043E \u0432 \u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0438: ${track.title}"
                            } else {
                                "Download queued: ${track.title}"
                            }
                            navigator.showStatus(okMsg)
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
                            val failMsg = if (strings.isRussian) {
                                "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0442\u043A\u0440\u044B\u0442\u044C \u043F\u0430\u043F\u043A\u0443 \u0441 \u0444\u0430\u0439\u043B\u043E\u043C"
                            } else {
                                "Could not open file manager"
                            }
                            launchMenuAction(scope, services, navigator, failMsg) {
                                val revealed = withContext(Dispatchers.IO) {
                                    services.os.revealInFileManager(File(localPath))
                                }
                                if (!revealed) {
                                    val missingMsg = if (strings.isRussian) {
                                        "\u0424\u0430\u0439\u043B \u043D\u0435 \u043D\u0430\u0439\u0434\u0435\u043D \u043D\u0430 \u0434\u0438\u0441\u043A\u0435"
                                    } else {
                                        "Could not locate file on disk"
                                    }
                                    navigator.showStatus(missingMsg)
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
                            launchMenuAction(scope, services, navigator, strings.t("recents.playback_failed", "Could not start playback")) {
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
                            val okMsg = if (strings.isRussian) {
                                "\u0412\u043E\u0441\u043F\u0440\u043E\u0438\u0437\u0432\u043E\u0434\u0438\u0442\u0441\u044F: ${item.title}"
                            } else {
                                "Playing \"${item.title}\""
                            }
                            navigator.showStatus(okMsg)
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
                                    val okMsg = if (strings.isRussian) {
                                        "\u0417\u0430\u043F\u0443\u0449\u0435\u043D\u043E \u0440\u0430\u0434\u0438\u043E: ${item.title}"
                                    } else {
                                        "Started radio from \"${item.title}\""
                                    }
                                    navigator.showStatus(okMsg)
                                } else {
                                    navigator.showStatus(strings.t("context.radio_unavailable"))
                                }
                            }
                        },
                    )
                }
                if (item.kind == MediaKind.PLAYLIST) {
                    add(
                        ContextMenuItem(if (isPinned) strings.t("hero.unpin", "Unpin Playlist") else strings.t("hero.pin", "Pin Playlist")) {
                            val failMsg = if (strings.isRussian) {
                                "\u041D\u0435 \u0443\u0434\u0430\u043B\u043E\u0441\u044C \u043E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0437\u0430\u043A\u0440\u0435\u043F\u043B\u0435\u043D\u0438\u0435"
                            } else {
                                "Could not update playlist pin"
                            }
                            launchMenuAction(scope, services, navigator, failMsg) {
                                services.library.togglePinPlaylist(item.uri)
                                val okMsg = if (isPinned) {
                                    if (strings.isRussian) "\u041E\u0442\u043A\u0440\u0435\u043F\u043B\u0435\u043D\u043E: ${item.title}" else "Unpinned \"${item.title}\""
                                } else {
                                    if (strings.isRussian) "\u0417\u0430\u043A\u0440\u0435\u043F\u043B\u0435\u043D\u043E: ${item.title}" else "Pinned \"${item.title}\""
                                }
                                navigator.showStatus(okMsg)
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
            navigator.showStatus(failurePrefix)
        }
    }
}
