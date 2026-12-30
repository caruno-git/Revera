/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRightPanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val VOLUME_STEP = 0.05f
private const val UI_SCALE_STEP = 0.05f
private const val UI_SCALE_MIN = 0.75f
private const val UI_SCALE_MAX = 1.50f
private const val UI_SCALE_DEFAULT = 1.0f

fun handleDesktopKeyEvent(
    event: KeyEvent,
    isTextInputFocused: Boolean,
    navigator: DesktopNavigator,
    services: DesktopAppServices,
    scope: CoroutineScope,
): Boolean {
    if (event.type != KeyEventType.KeyDown) {
        return false
    }

    val ctrlOrMeta = event.isCtrlPressed || event.isMetaPressed
    val alt = event.isAltPressed
    val shift = event.isShiftPressed
    val noModifiers = !ctrlOrMeta && !alt && !shift

    if (ctrlOrMeta && !alt) {
        when (event.key) {
            Key.K -> {
                navigator.requestSearchFocus()
                return true
            }

            Key.DirectionLeft -> {
                launchShortcutAction(scope, services, "previous") {
                    services.playback.previous()
                }
                return true
            }

            Key.DirectionRight -> {
                launchShortcutAction(scope, services, "next") {
                    services.playback.next()
                }
                return true
            }

            Key.DirectionUp -> {
                launchShortcutAction(scope, services, "volumeUp") {
                    val current = services.playback.playback.value
                    val nextVolume = (current.volume + VOLUME_STEP).coerceIn(0f, 1f)
                    services.playback.setVolume(nextVolume)
                }
                return true
            }

            Key.DirectionDown -> {
                launchShortcutAction(scope, services, "volumeDown") {
                    val current = services.playback.playback.value
                    val nextVolume = (current.volume - VOLUME_STEP).coerceIn(0f, 1f)
                    services.playback.setVolume(nextVolume)
                }
                return true
            }

            Key.Equals, Key.Plus, Key.NumPadAdd -> {
                adjustUiScale(scope, services, UI_SCALE_STEP)
                return true
            }

            Key.Minus, Key.NumPadSubtract -> {
                adjustUiScale(scope, services, -UI_SCALE_STEP)
                return true
            }

            Key.Zero, Key.NumPad0 -> {
                launchShortcutAction(scope, services, "resetUiScale") {
                    services.settings.update { current ->
                        if (current.uiScale == UI_SCALE_DEFAULT) current else current.copy(uiScale = UI_SCALE_DEFAULT)
                    }
                }
                return true
            }
        }
    }

    if (alt && !ctrlOrMeta) {
        when (event.key) {
            Key.DirectionLeft -> {
                navigator.back()
                return true
            }

            Key.DirectionRight -> {
                navigator.forward()
                return true
            }
        }
    }

    if (noModifiers) {
        when (event.key) {
            Key.F11 -> {
                navigator.toggleImmersiveFullscreen()
                return true
            }

            Key.Escape -> {
                if (navigator.createPlaylistDialogOpen.value) {
                    navigator.closeCreatePlaylistDialog()
                    return true
                }
                if (navigator.addToPlaylistTrack.value != null) {
                    navigator.closeAddToPlaylist()
                    return true
                }
                if (navigator.trackCreditsTarget.value != null) {
                    navigator.closeTrackCredits()
                    return true
                }
                if (navigator.immersiveFullscreen.value) {
                    navigator.setImmersiveFullscreen(false)
                    return true
                }
                if (navigator.rightPanel.value != DesktopRightPanel.NONE) {
                    navigator.closeRightPanel()
                    return true
                }
                if (navigator.statusBanner.value != null) {
                    navigator.clearStatus()
                    return true
                }
                return false
            }
        }
    }

    val modalOpen = navigator.createPlaylistDialogOpen.value ||
        navigator.addToPlaylistTrack.value != null ||
        navigator.trackCreditsTarget.value != null

    if (!isTextInputFocused && !modalOpen && noModifiers) {
        when (event.key) {
            Key.Spacebar -> {
                launchShortcutAction(scope, services, "togglePlayPause") {
                    services.playback.togglePlayPause()
                }
                return true
            }

            Key.M -> {
                launchShortcutAction(scope, services, "toggleMute") {
                    val cur = services.playback.playback.value
                    val effectivelyMuted = cur.muted || cur.volume <= 0.001f
                    services.playback.setMuted(!effectivelyMuted)
                }
                return true
            }

            Key.L -> {
                navigator.toggleRightPanel(DesktopRightPanel.LYRICS)
                return true
            }

            Key.Q -> {
                navigator.toggleRightPanel(DesktopRightPanel.QUEUE)
                return true
            }

            Key.E -> {
                navigator.toggleRightPanel(DesktopRightPanel.DSP)
                return true
            }

            Key.N -> {
                navigator.toggleRightPanel(DesktopRightPanel.NOW_PLAYING)
                return true
            }
        }
    }

    return false
}

private fun adjustUiScale(
    scope: CoroutineScope,
    services: DesktopAppServices,
    delta: Float,
) {
    launchShortcutAction(scope, services, "uiScale") {
        services.settings.update { current ->
            val next = (((current.uiScale + delta) * 20f).roundToInt() / 20f)
                .coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
            if (next == current.uiScale) current else current.copy(uiScale = next)
        }
    }
}

private fun launchShortcutAction(
    scope: CoroutineScope,
    services: DesktopAppServices,
    actionName: String,
    block: suspend () -> Unit,
) {
    scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            services.logger.warn("DesktopShortcuts", "Shortcut '$actionName' failed: ${e.message}", e)
        }
    }
}
