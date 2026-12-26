/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.host.cdp.CdpHost
import app.myspoti.spotify.AccountPlan
import app.myspoti.spotify.bridge.AdBlock
import app.revera.desktop.contracts.DesktopAuthSession
import app.revera.desktop.contracts.DesktopAuthState
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.Closeable

/**
 * Keeps [AccountPlan], [AdBlock], and the attached desktop Chromium [CdpHost] synchronized with
 * the connected Spotify account plan, user AdBlock preference, active playback target, and ad state.
 *
 * Also acts as an emergency mute+skip guard if a server-side audio ad ever slips past state-machine
 * rewriting on a non-Premium account.
 */
internal class DesktopAdBlockCoordinator(
    private val settingsStore: DesktopSettingsStore,
    private val auth: DesktopAuthSession,
    private val cdpHostProvider: () -> CdpHost?,
    private val debugMonitor: DesktopDebugMonitorImpl?,
    private val logger: DesktopLogger,
    private val scope: CoroutineScope,
) : Closeable {
    private var accountJob: Job? = null
    private var playbackJob: Job? = null

    fun start() {
        accountJob?.cancel()
        playbackJob?.cancel()

        accountJob = scope.launch {
            combine(
                auth.state,
                settingsStore.settings.map { it.adBlockEnabled }.distinctUntilChanged(),
            ) { authState, prefEnabled -> authState to prefEnabled }
                .collect { (authState, prefEnabled) ->
                    when (authState) {
                        is DesktopAuthState.Connected -> AccountPlan.set(authState.isPremium)
                        DesktopAuthState.SignedOut, is DesktopAuthState.AwaitingLogin -> AccountPlan.set(null)
                        else -> Unit
                    }
                    val active = prefEnabled && !AccountPlan.isPremium
                    AdBlock.setActive(active)
                    runCatching { cdpHostProvider()?.setAdBlockEnabled(active) }
                }
        }

        playbackJob = scope.launch {
            auth.spotifyApi.collectLatest { api ->
                if (api == null) return@collectLatest
                combine(
                    api.player.adPlaying,
                    api.player.playsElsewhere,
                    api.jam.session.map { it?.isHost == false }.distinctUntilChanged(),
                    settingsStore.settings.map { it.adBlockEnabled }.distinctUntilChanged(),
                ) { adPlaying, elsewhere, jamMember, prefEnabled ->
                    AdStateSnapshot(adPlaying, elsewhere, jamMember, prefEnabled)
                }.distinctUntilChanged().collect { snap ->
                    val shouldBlock = snap.prefEnabled &&
                        AdBlock.activeFor(
                            elsewhere = snap.elsewhere,
                            activeId = null,
                            chosenId = null,
                            jamMember = snap.jamMember,
                            premium = AccountPlan.isPremium,
                        )
                    AdBlock.setActive(shouldBlock)
                    runCatching { cdpHostProvider()?.setAdBlockEnabled(shouldBlock) }
                    if (!shouldBlock) {
                        runCatching { cdpHostProvider()?.setAdMuted(false) }
                        return@collect
                    }
                    if (snap.adPlaying && !snap.elsewhere) {
                        runCatching { cdpHostProvider()?.setAdMuted(true) }
                        logger.debug(TAG, "Muted slipped Spotify ad break and attempting skip")
                        debugMonitor?.recordEvent(
                            kind = DesktopDebugEventKind.ADBLOCK,
                            status = DesktopDebugEventStatus.OK,
                            source = "SpotifyAdBlock",
                            summary = "Ad break muted & skip requested",
                            detail = "Fallback local ad guard",
                        )
                        try {
                            api.player.next()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Some ad breaks refuse next(); audio remains muted until adPlaying clears.
                        }
                    } else if (!snap.adPlaying) {
                        runCatching { cdpHostProvider()?.setAdMuted(false) }
                    }
                }
            }
        }
    }

    override fun close() {
        accountJob?.cancel()
        playbackJob?.cancel()
        AdBlock.setActive(false)
    }

    private data class AdStateSnapshot(
        val adPlaying: Boolean,
        val elsewhere: Boolean,
        val jamMember: Boolean,
        val prefEnabled: Boolean,
    )

    companion object {
        private const val TAG = "DesktopAdBlock"
    }
}
