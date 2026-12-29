package com.music.spotui.ui.screens

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.myspoti.api.account.AccountProviders
import app.myspoti.engine.BuildConfig
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.extensions.SafeNet
import app.myspoti.host.android.DiagnosticReport
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.UpdateChecker
import com.music.spotui.data.api.rememberUpdateCheckState
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.AutoUpdateCheckPref
import com.music.spotui.data.preferences.ConnectMirrorPref
import com.music.spotui.data.preferences.ExtensionNetworkPref
import com.music.spotui.di.Graph
import com.music.spotui.di.SessionActions
import com.music.spotui.di.YtmRuntime
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.TrackSourceOverrides
import com.music.spotui.ui.components.AccountsList
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.accountProviderLabel
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import com.music.spotui.updateRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun SettingsSourcesTab(navController: NavController) {
    val ctx = LocalContext.current
    ExtensionNetworkSettings()
    SourcesBlock(Action.AUDIO_SOURCE, navController)
    if (Extensions.sources(Action.DOWNLOAD_SOURCE).isNotEmpty()) {
        SourcesBlock(Action.DOWNLOAD_SOURCE, navController)
    }
    val overrideCount = TrackSourceOverrides.entries.size
    if (overrideCount > 0) {
        var askClearOverrides by remember { mutableStateOf(false) }
        Column(
            Modifier.fillMaxWidth().clickable { askClearOverrides = true }.padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Text(stringResource(R.string.settings_track_overrides_title), color = AppText, fontSize = 16.sp)
            Text(stringResource(R.string.settings_track_overrides_count, overrideCount), color = AppMuted, fontSize = 12.sp)
        }
        if (askClearOverrides) AlertDialog(
            onDismissRequest = { askClearOverrides = false },
            containerColor = tone(0xFF282828),
            title = { Text(stringResource(R.string.settings_track_overrides_clear_title), color = AppText) },
            text = { Text(stringResource(R.string.settings_track_overrides_clear_detail), color = AppMuted) },
            confirmButton = {
                TextButton(onClick = {
                    askClearOverrides = false
                    TrackSourceOverrides.clearAll(ctx)
                }) { Text(stringResource(R.string.settings_track_overrides_clear_confirm), color = AppAccent) }
            },
            dismissButton = {
                TextButton(onClick = { askClearOverrides = false }) {
                    Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText)
                }
            },
        )
    }
    Section(R.string.metadata_title)
    MetadataOrderList(SourceLook.Classic)
    Text(
        stringResource(R.string.metadata_footer),
        color = AppMuted,
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
    SettingsDivider()
    ExtensionSettingsRows(navController)
    Column(
        Modifier.fillMaxWidth().clickable { navController.navigate(Routes.Extensions.route) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.extensions_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.extensions_row_detail), color = AppMuted, fontSize = 12.sp)
    }
}

@Composable
internal fun SettingsAboutTab() {
    val ctx = LocalContext.current
    Section(R.string.settings_section_app)
    AboutRow()
    OptionRow(
        label = stringResource(R.string.settings_auto_update_title),
        detail = stringResource(R.string.settings_auto_update_detail),
        checked = AutoUpdateCheckPref.on,
        onChecked = { AutoUpdateCheckPref.set(ctx, it) },
    )
    Column(
        Modifier.fillMaxWidth().clickable {
            MyspotiRuntime.host.reload()
            Toast.makeText(ctx, ctx.getString(R.string.restart_player_done), Toast.LENGTH_SHORT).show()
        }.padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.restart_player_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.restart_player_detail), color = AppMuted, fontSize = 12.sp)
    }
    val exportScope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxWidth().clickable {
            exportScope.launch {
                val file = withContext(Dispatchers.IO) {
                    runCatching { DiagnosticReport.export(ctx) }.getOrNull()
                }
                if (file != null) shareDiagnosticReport(ctx, file)
                else Toast.makeText(ctx, ctx.getString(R.string.diagnostic_export_failed), Toast.LENGTH_SHORT).show()
            }
        }.padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(R.string.diagnostic_export_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.diagnostic_export_detail), color = AppMuted, fontSize = 12.sp)
    }
}

@Composable
internal fun SettingsAccountTab(
    onOpenBackup: () -> Unit,
    onOpenPassSend: () -> Unit,
    onOpenPassReceive: () -> Unit,
) {
    val ctx = LocalContext.current
    AccountProviderRows()
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpenBackup).padding(horizontal = 20.dp, vertical = 14.dp)) {
        Text(stringResource(R.string.library_sync_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.library_sync_experimental), color = AppMuted, fontSize = 12.sp)
    }
    if (AccountProviderPref.id != AccountProviders.NONE) {
        OptionRow(
            label = stringResource(R.string.settings_connect_mirror_title),
            detail = stringResource(R.string.settings_connect_mirror_detail),
            checked = ConnectMirrorPref.on,
            onChecked = { ConnectMirrorPref.set(ctx, it) },
        )
    }
    SettingsDivider()
    Section(R.string.accounts_title)
    AccountsList()
    Text(
        stringResource(R.string.connect_device_menu_logout),
        color = AppText,
        fontSize = 16.sp,
        modifier = Modifier.fillMaxWidth().clickable { SessionActions.logout(Graph.app) }
            .padding(horizontal = 20.dp, vertical = 14.dp),
    )
    SettingsDivider()
    Section(R.string.pass_section)
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpenPassSend).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.pass_send), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.pass_send_detail), color = AppMuted, fontSize = 12.sp)
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpenPassReceive).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.pass_receive), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.pass_receive_detail), color = AppMuted, fontSize = 12.sp)
    }
}

/**
 * The installed extensions that declare settings (manifest `settings`), each one opening its page,
 * where they are edited. Nothing when none has any.
 */
@Composable
private fun ExtensionSettingsRows(navController: NavController) {
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val withSettings = registry.extensions.mapNotNull { e ->
        Extensions.manifest(e.id)?.settings?.takeIf { it.isNotEmpty() }?.let { e to it }
    }
    if (withSettings.isEmpty()) return
    Section(R.string.extensions_title)
    withSettings.forEach { (e, settings) ->
        Column(
            Modifier.fillMaxWidth().clickable { navController.navigate(installedRoute(e.id)) }
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Text(e.name, color = AppText, fontSize = 16.sp)
            Text(settings.joinToString { it.label }, color = AppMuted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    SettingsDivider()
}

/** The order a source action asks extensions in ([SourceOrderList]); nothing without any such extension. */
@Composable
private fun SourcesBlock(action: Action, navController: NavController) {
    val registry by Extensions.registry.collectAsStateWithLifecycle()
    val audio = action == Action.AUDIO_SOURCE
    if (!audio && remember(registry, action) { Extensions.sources(action).isEmpty() }) return
    Section(if (audio) R.string.sources_audio_title else R.string.sources_download_title)
    SourceOrderList(action, withAccount = audio, look = SourceLook.Classic, onOpen = { navController.navigate(installedRoute(it)) })
    Text(
        stringResource(if (audio) R.string.sources_audio_footer else R.string.sources_download_footer),
        color = AppMuted,
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
    if (audio) SettingsDivider()
}

/**
 * "Music account": Spotify, YouTube Music or none, as chips; with YouTube Music, its sign-in (Google's
 * own page, in [YtmSignInDialog]) or its sign-out.
 */
@Composable
private fun AccountProviderRows() {
    val ctx = LocalContext.current
    val pref = AccountProviderPref
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(stringResource(R.string.settings_account_provider_title), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.settings_account_provider_detail), color = AppMuted, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            for (id in AccountProviders.OFFERED) {
                val selected = pref.id == id
                Text(
                    accountProviderLabel(id),
                    color = if (selected) Color.Black else AppText,
                    fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(if (selected) AppAccent else tone(0xFF2A2A2A))
                        .clickable {
                            pref.set(ctx, id)
                            if (id == AccountProviders.SPOTIFY &&
                                !ctx.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE).getBoolean("LoggedIn", false)
                            ) {
                                SessionActions.openSpotifyLogin(ctx)
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
    if (pref.id != AccountProviders.YTMUSIC) return
    val ytm = YtmRuntime
    var signingIn by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clickable { if (ytm.signedIn) ytm.signOut() else signingIn = true }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(stringResource(if (ytm.signedIn) R.string.settings_ytm_sign_out else R.string.settings_ytm_account_title), color = AppText, fontSize = 16.sp)
        Text(
            stringResource(if (ytm.signedIn) R.string.settings_ytm_signed_in else R.string.settings_ytm_signed_out) + "\n" +
                stringResource(R.string.settings_ytm_sync_note),
            color = AppMuted,
            fontSize = 12.sp,
        )
    }
    if (signingIn) YtmSignInDialog(onDismiss = { signingIn = false })
}

/**
 * The installed version with a refresh button: it asks GitHub right now (no cache), shows the
 * answer and the time of the last check. A newer release opens the update card on tap.
 */
@Composable
private fun AboutRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val check = rememberUpdateCheckState(ctx)
    val live = updateRelease.value
    val known = live ?: remember { UpdateChecker.known(ctx) }
    Row(
        Modifier.fillMaxWidth()
            .then(if (known != null) Modifier.clickable { updateRelease.value = known } else Modifier)
            .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_about_version, BuildConfig.VERSION_NAME), color = AppText, fontSize = 16.sp)
            if (known != null) {
                Text(
                    stringResource(R.string.settings_update_available, known.version),
                    color = AppAccent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Text(stringResource(R.string.settings_update_available_detail), color = AppMuted, fontSize = 12.sp)
            }
            check.message?.takeIf { known == null || check.isError }?.let {
                Text(it, color = if (check.isError) MaterialTheme.colorScheme.error else AppText, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
            }
            Text(check.lastCheckedText, color = AppMuted, fontSize = 12.sp)
        }
        if (check.checking) {
            CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp, color = AppMuted)
        } else {
            IconButton(onClick = { scope.launch { check.run() } }) {
                Icon(Icons.Default.Refresh, stringResource(R.string.settings_update_refresh), tint = AppMuted)
            }
        }
    }
}

/**
 * Hands the exported report to the share sheet. The file goes through the app's FileProvider;
 * if the provider refuses the path (external storage absent), the report's own path is shared
 * instead, so the tester still has something to send.
 */
internal fun shareDiagnosticReport(context: Context, file: File) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Revera diagnostic report")
    }
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()
    if (uri != null) {
        send.type = "application/octet-stream"
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } else {
        send.putExtra(Intent.EXTRA_TEXT, "Revera diagnostic report: ${file.absolutePath}")
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
internal fun ExtensionNetworkSettings() {
    val ctx = LocalContext.current
    val pref = ExtensionNetworkPref
    val mode by pref.mode.collectAsState()
    val blocked = SafeNet.LocalAccessMode.BLOCK
    val vpn = SafeNet.LocalAccessMode.VPN_ONLY
    val always = SafeNet.LocalAccessMode.ALWAYS
    OptionRow(
        label = stringResource(R.string.ext_local_access_title),
        detail = stringResource(R.string.ext_local_access_detail),
        checked = mode != blocked,
        onChecked = { pref.set(ctx, if (it) vpn else blocked) },
    )
    OptionRow(
        label = stringResource(R.string.ext_local_access_vpn_title),
        detail = stringResource(R.string.ext_local_access_vpn_detail),
        checked = mode != always,
        enabled = mode != blocked,
        onChecked = { pref.set(ctx, if (it) vpn else always) },
    )
}
