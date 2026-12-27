package com.music.spotui.ui.immersive.pages

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.extensions.SafeNet
import com.music.spotui.data.preferences.ExtensionNetworkPref
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.TrackSourceOverrides
import com.music.spotui.ui.components.LookAlertDialog
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.screens.MetadataOrderList
import com.music.spotui.ui.screens.SourceLook
import com.music.spotui.ui.screens.SourceOrderList
import com.music.spotui.ui.screens.installedRoute
import com.music.spotui.ui.screens.sourceLineSummary
import com.music.spotui.ui.theme.tone

internal fun immersiveSourceLook(): SourceLook = SourceLook(
    Immersive.Text,
    Immersive.TextSecondary,
    Immersive.Accent,
    Immersive.BodyStrong,
    Immersive.Caption,
)

/**
 * The sources, on a page of their own (they were at the bottom of Playback and of Downloads):
 * which extension plays first and which downloads first, the extensions' own settings, and
 * the list of extensions.
 */
@Composable
internal fun SourcesPage(navController: NavController, back: () -> Unit) {
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val withSettings = registry.extensions.mapNotNull { e ->
        Extensions.manifest(e.id)?.settings?.takeIf { it.isNotEmpty() }?.let { e to it }
    }
    val ctx = LocalContext.current
    val mode by ExtensionNetworkPref.mode.collectAsState()
    val blocked = SafeNet.LocalAccessMode.BLOCK
    val vpn = SafeNet.LocalAccessMode.VPN_ONLY
    val always = SafeNet.LocalAccessMode.ALWAYS
    val overrideCount = TrackSourceOverrides.entries.size
    var askClearOverrides by remember { mutableStateOf(false) }
    if (askClearOverrides) {
        LookAlertDialog(
            onDismissRequest = { askClearOverrides = false },
            containerColor = tone(0xFF282828),
            title = { Text(stringResource(R.string.settings_track_overrides_clear_title), color = Immersive.Text) },
            text = { Text(stringResource(R.string.settings_track_overrides_clear_detail), color = Immersive.TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    askClearOverrides = false
                    TrackSourceOverrides.clearAll(ctx)
                }) { Text(stringResource(R.string.settings_track_overrides_clear_confirm), color = Immersive.Accent) }
            },
            dismissButton = {
                TextButton(onClick = { askClearOverrides = false }) {
                    Text(stringResource(R.string.add_to_playlist_button_cancel), color = Immersive.Text)
                }
            },
        )
    }
    ImmersivePage(title = stringResource(R.string.settings_sources_tab), onBack = back) {
        immersiveGroup("extension-network", headerRes = R.string.settings_group_extension_network) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.ext_local_access_title),
                    detail = stringResource(R.string.ext_local_access_detail),
                    checked = mode != blocked,
                    onChecked = { ExtensionNetworkPref.set(ctx, if (it) vpn else blocked) },
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.ext_local_access_vpn_title),
                    detail = stringResource(R.string.ext_local_access_vpn_detail),
                    checked = mode != always,
                    enabled = mode != blocked,
                    onChecked = { ExtensionNetworkPref.set(ctx, if (it) vpn else always) },
                )
            }
        }
        sourcesGroup(Action.AUDIO_SOURCE, navController)
        sourcesGroup(Action.DOWNLOAD_SOURCE, navController)
        if (overrideCount > 0) immersiveGroup("track-overrides", headerRes = R.string.settings_group_track_overrides) {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.settings_track_overrides_title),
                    value = stringResource(R.string.settings_track_overrides_count, overrideCount),
                    onClick = { askClearOverrides = true },
                )
            }
        }
        // Where searches, albums and artists come from: the metadata providers, in their order.
        immersiveGroup("metadata", headerRes = R.string.metadata_title, footerRes = R.string.metadata_footer) {
            row {
                MetadataOrderList(immersiveSourceLook(), rowPadding = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        // The installed extensions that declare settings, each opening its page.
        immersiveGroup("extension-settings", headerRes = if (withSettings.isEmpty()) null else R.string.ext_settings_header) {
            withSettings.forEach { (e, settings) ->
                row {
                    ImmersiveGroupRow(
                        e.name,
                        detail = settings.joinToString { it.label },
                        chevron = true,
                        onClick = { navController.navigate(installedRoute(e.id)) },
                    )
                }
            }
        }
    }
}

/** The order a source action asks extensions in, as a card ([SourceOrderList]); nothing without any such extension. */
internal fun LazyListScope.sourcesGroup(action: Action, navController: NavController) {
    if (action != Action.AUDIO_SOURCE && Extensions.sources(action).isEmpty()) return
    val audio = action == Action.AUDIO_SOURCE
    immersiveGroup(
        "sources:${action.key}",
        headerRes = if (audio) R.string.sources_audio_title else R.string.sources_download_title,
        footerRes = if (audio) R.string.sources_audio_footer else R.string.sources_download_footer,
    ) {
        row {
            SourceOrderList(
                action,
                withAccount = audio,
                look = immersiveSourceLook(),
                onOpen = { navController.navigate(installedRoute(it)) },
                rowPadding = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

/** Where the order of [action] is now: one row, with that order in a line, to the Sources page. */
internal fun LazyListScope.sourcesLink(action: Action, open: (SettingsPage) -> Unit) {
    if (action != Action.AUDIO_SOURCE && Extensions.sources(action).isEmpty()) return
    immersiveGroup("sources-link:${action.key}", headerRes = R.string.settings_sources_tab) {
        row {
            ImmersiveGroupRow(
                stringResource(if (action == Action.AUDIO_SOURCE) R.string.sources_audio_title else R.string.sources_download_title),
                detail = sourceLineSummary(action),
                chevron = true,
                onClick = { open(SettingsPage.Sources) },
            )
        }
    }
}
