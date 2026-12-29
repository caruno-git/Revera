package com.music.spotui.ui.immersive.pages

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.myspoti.api.account.AccountProviders
import app.myspoti.engine.BuildConfig
import app.myspoti.engine.R
import app.myspoti.host.android.DiagnosticReport
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.power.BatteryExemption
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.data.api.UpdateChecker
import com.music.spotui.data.api.rememberUpdateCheckState
import com.music.spotui.data.preferences.AccountProviderPref
import com.music.spotui.data.preferences.AutoUpdateCheckPref
import com.music.spotui.data.preferences.ConnectMirrorPref
import com.music.spotui.di.Graph
import com.music.spotui.di.SessionActions
import com.music.spotui.di.YtmRuntime
import com.music.spotui.pass.PassReceiveDialog
import com.music.spotui.pass.PassSendFlow
import com.music.spotui.ui.components.AccountsList
import com.music.spotui.ui.components.YtmSignInDialog
import com.music.spotui.ui.components.accountProviderLabel
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.screens.shareDiagnosticReport
import com.music.spotui.updateRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DataPage(back: () -> Unit) {
    val ctx = LocalContext.current
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    // Battery optimization off = music and Connect keep going with the screen off.
    var exempt by remember { mutableStateOf(BatteryExemption.isExempt(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        exempt = BatteryExemption.isExempt(ctx)
    }
    ImmersivePage(title = stringResource(R.string.settings_section_data), onBack = back) {
        immersiveGroup("battery", headerRes = R.string.settings_group_battery_performance) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.energy_saver_title),
                    checked = energy.manualSaver,
                    onChecked = EnergySettings::setSaver,
                    detail = stringResource(R.string.energy_saver_summary),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.smooth_display_title),
                    checked = energy.smoothDisplay,
                    onChecked = EnergySettings::setSmoothDisplay,
                    detail = stringResource(R.string.smooth_display_summary),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.thermal_guard_title),
                    checked = energy.thermalGuard,
                    onChecked = EnergySettings::setThermalGuard,
                    detail = stringResource(if (energy.policy.thermalLimited) R.string.thermal_guard_active else R.string.thermal_guard_summary),
                )
            }
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.background_playback_title),
                    checked = exempt,
                    onChecked = {
                        if (exempt) ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        else BatteryExemption.request(ctx)
                    },
                    detail = stringResource(if (exempt) R.string.background_playback_on else R.string.background_playback_off),
                )
            }
            // Samsung's "Sleeping apps" is a second list: the app has to be in Never sleeping apps too.
            if (BatteryExemption.isSamsung()) row {
                ImmersiveGroupRow(
                    stringResource(R.string.background_playback_open),
                    detail = stringResource(R.string.background_playback_samsung),
                    chevron = true,
                    onClick = { BatteryExemption.openAppSettings(ctx) },
                )
            }
        }
        immersiveGroup("data", headerRes = R.string.settings_group_data_usage) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.data_saver_title),
                    checked = DataSaver.enabled,
                    onChecked = DataSaver::set,
                    detail = stringResource(R.string.data_saver_summary),
                )
            }
        }
    }
}

@Composable
internal fun AppPage(back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val check = rememberUpdateCheckState(ctx)
    ImmersivePage(title = stringResource(R.string.settings_section_app), onBack = back) {
        immersiveGroup("updates", headerRes = R.string.settings_group_updates) {
            row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_auto_update_title),
                    checked = AutoUpdateCheckPref.on,
                    onChecked = { AutoUpdateCheckPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_auto_update_detail),
                )
            }
            row {
                val known = updateRelease.value ?: remember { UpdateChecker.known(ctx) }
                val detail = buildString {
                    if (known != null) appendLine(ctx.getString(R.string.settings_update_available, known.version))
                    check.message?.takeIf { known == null || check.isError }?.let { appendLine(it) }
                    append(check.lastCheckedText)
                }
                ImmersiveGroupRow(
                    stringResource(R.string.settings_about_version, BuildConfig.VERSION_NAME),
                    detail = detail,
                    detailColor = if (check.isError) Immersive.Destructive else Immersive.TextSecondary,
                    onClick = if (known != null) ({ updateRelease.value = known }) else null,
                    trailing = {
                        if (check.checking) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Immersive.Accent)
                        } else {
                            IconButton(onClick = { scope.launch { check.run() } }) {
                                Icon(Icons.Rounded.Refresh, stringResource(R.string.settings_update_refresh), tint = Immersive.Accent)
                            }
                        }
                    },
                )
            }
        }
        immersiveGroup("repair", headerRes = R.string.settings_group_diagnostics) {
            // The hidden Web Player stuck or crashed: rebuild it without leaving the app.
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.restart_player_title),
                    detail = stringResource(R.string.restart_player_detail),
                    onClick = {
                        MyspotiRuntime.host.reload()
                        Toast.makeText(ctx, ctx.getString(R.string.restart_player_done), Toast.LENGTH_SHORT).show()
                    },
                )
            }
            row {
                val exportScope = rememberCoroutineScope()
                ImmersiveGroupRow(
                    stringResource(R.string.diagnostic_export_title),
                    detail = stringResource(R.string.diagnostic_export_detail),
                    onClick = {
                        exportScope.launch {
                            val file = withContext(Dispatchers.IO) {
                                runCatching { DiagnosticReport.export(ctx) }.getOrNull()
                            }
                            if (file != null) shareDiagnosticReport(ctx, file)
                            else Toast.makeText(ctx, ctx.getString(R.string.diagnostic_export_failed), Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }
}

/** The Spotify accounts kept on the phone ([AccountsList]), and signing this one out. */
@Composable
internal fun AccountsPage(open: (SettingsPage) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    // Passing the setup to or from another of the user's devices (a QR code, the same Wi-Fi).
    var passSend by remember { mutableStateOf(false) }
    var passReceive by remember { mutableStateOf(false) }
    if (passSend) PassSendFlow { passSend = false }
    if (passReceive) PassReceiveDialog { passReceive = false }
    val isTv = remember { ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) }
    ImmersivePage(title = stringResource(R.string.accounts_title), onBack = back) {
        // The account provider: where extension plays are counted and the library is read from (one at a time).
        immersiveGroup("account", headerRes = R.string.settings_account_provider_title, footerRes = R.string.settings_account_provider_detail) {
            for (id in AccountProviders.OFFERED) row {
                ImmersiveChoiceRow(
                    accountProviderLabel(id),
                    selected = AccountProviderPref.id == id,
                    onClick = {
                        AccountProviderPref.set(ctx, id)
                        if (id == AccountProviders.SPOTIFY &&
                            !ctx.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE).getBoolean("LoggedIn", false)
                        ) {
                            SessionActions.openSpotifyLogin(ctx)
                        }
                    },
                )
            }
            if (AccountProviderPref.id == AccountProviders.YTMUSIC) row {
                var signingIn by remember { mutableStateOf(false) }
                ImmersiveGroupRow(
                    title = stringResource(if (YtmRuntime.signedIn) R.string.settings_ytm_sign_out else R.string.settings_ytm_account_title),
                    detail = stringResource(if (YtmRuntime.signedIn) R.string.settings_ytm_signed_in else R.string.settings_ytm_signed_out) + "\n" +
                        stringResource(R.string.settings_ytm_sync_note),
                    destructive = YtmRuntime.signedIn,
                    chevron = !YtmRuntime.signedIn,
                    onClick = { if (YtmRuntime.signedIn) YtmRuntime.signOut() else signingIn = true },
                )
                if (signingIn) YtmSignInDialog(onDismiss = { signingIn = false })
            }
        }
        // Sync: listen mirror and experimental library backup/sync.
        immersiveGroup("sync", headerRes = R.string.settings_group_sync) {
            if (AccountProviderPref.id != AccountProviders.NONE) row {
                ImmersiveSwitchRow(
                    stringResource(R.string.settings_connect_mirror_title),
                    checked = ConnectMirrorPref.on,
                    onChecked = { ConnectMirrorPref.set(ctx, it) },
                    detail = stringResource(R.string.settings_connect_mirror_detail),
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.library_sync_title),
                    detail = stringResource(R.string.library_sync_experimental),
                    chevron = true,
                    onClick = { open(SettingsPage.LibraryBackup) },
                )
            }
        }
        immersiveGroup("accounts", headerRes = R.string.settings_group_saved_accounts) {
            row { AccountsList() }
        }
        immersiveGroup("sign-out") {
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.connect_device_menu_logout),
                    destructive = true,
                    onClick = { SessionActions.logout(Graph.app) },
                )
            }
        }
        immersiveGroup("pass", headerRes = R.string.pass_section) {
            // A TV has no camera: it only receives.
            if (!isTv) row {
                ImmersiveGroupRow(
                    stringResource(R.string.pass_send),
                    detail = stringResource(R.string.pass_send_detail),
                    chevron = true,
                    onClick = { passSend = true },
                )
            }
            row {
                ImmersiveGroupRow(
                    stringResource(R.string.pass_receive),
                    detail = stringResource(R.string.pass_receive_detail),
                    chevron = true,
                    onClick = { passReceive = true },
                )
            }
        }
    }
}
