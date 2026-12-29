/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import com.music.spotui.data.librarysync.LibrarySyncRuntime
import com.music.spotui.data.librarysync.LibrarySyncService
import com.music.spotui.data.librarysync.SyncArchive
import com.music.spotui.data.librarysync.SyncJob
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.pages.ImmersiveGroupRow
import com.music.spotui.ui.immersive.pages.ImmersivePage
import com.music.spotui.ui.immersive.pages.ImmersiveSwitchRow
import com.music.spotui.ui.immersive.pages.immersiveGroup
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Native settings page in each look; only the data and actions are shared. */
@Composable
fun LibrarySyncScreen(immersive: Boolean = false, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<SyncJob?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf("spotify") }
    var likes by remember { mutableStateOf(true) }
    var fast by remember { mutableStateOf(false) }
    var restricted by remember { mutableStateOf(true) }
    var playlists by remember { mutableStateOf<List<app.myspoti.api.Playlist>>(emptyList()) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var verified by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    var missingAccounts by remember { mutableStateOf<List<String>>(emptyList()) }
    var stats by remember { mutableStateOf(listOf(0, 0, 0, 0)) }
    val running by LibrarySyncRuntime.active.collectAsState()
    var imported by remember { mutableStateOf<String?>(null) }
    suspend fun checkSessions(services: List<String>): Boolean {
        val missing = withContext(Dispatchers.IO) {
            services.filter { service ->
                when (service) {
                    "spotify" -> !com.music.spotui.data.catalog.CatalogRuntime.signedIn()
                    "ytmusic" -> !com.music.spotui.di.YtmRuntime.refreshSession()
                    else -> false
                }
            }
        }
        withContext(Dispatchers.Main) { missingAccounts = missing }
        return missing.isEmpty()
    }
    fun action(services: List<String> = emptyList(), block: suspend () -> Unit) {
        scope.launch {
            busy = true; failed = false
            try {
                if (services.isEmpty() || checkSessions(services)) withContext(Dispatchers.IO) { block() }
            }
            catch (e: CancellationException) { throw e }
            catch (e: app.myspoti.api.account.SignedOut) {
                missingAccounts = listOf(if (e.message.orEmpty().startsWith("ytmusic")) "ytmusic" else "spotify")
                verified = false
            }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    fun requiredServices(current: SyncJob?): List<String> =
        if (current?.snapshotDone == true) listOf(current.target) else listOf("spotify", "ytmusic")
    fun start() { action(requiredServices(job)) {
        withContext(Dispatchers.Main) { ctx.startForegroundService(Intent(ctx, LibrarySyncService::class.java)) }
    } }
    LaunchedEffect(Unit) {
        try {
            val current = withContext(Dispatchers.IO) { LibrarySyncRuntime.database.sync().job() }
            checkSessions(requiredServices(current))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.d("LibrarySync session check skipped: ${e.message}")
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            withContext(Dispatchers.IO) {
                val dao = LibrarySyncRuntime.database.sync()
                val current = dao.job()
                val mappings = dao.mappings()
                val operations = dao.operations().filter { it.kind == "LIKE" || it.kind == "APPEND" }
                val numbers = listOf(dao.tracks().size, mappings.count { it.status == "RESOLVED" },
                    operations.filter { it.status == "APPLIED" }.map { it.sourceTrackId }.distinct().size,
                    mappings.count { it.status == "NOT_FOUND" })
                withContext(Dispatchers.Main) { job = current; stats = numbers; loaded = true }
            }
            delay(1_500)
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) action {
            val text = LibrarySyncRuntime.export()
            requireNotNull(ctx.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(text) }
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) action {
            val bytes = requireNotNull(ctx.contentResolver.openInputStream(uri)).use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= 64 * 1024 * 1024)
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            require(bytes.size <= 64 * 1024 * 1024)
            val text = bytes.toString(Charsets.UTF_8)
            SyncArchive.codec.decodeFromString<SyncArchive>(text).validate()
            withContext(Dispatchers.Main) { imported = text }
        }
    }
    if (signingIn) com.music.spotui.ui.components.YtmSignInDialog { signingIn = false; verified = false }
    if (missingAccounts.isNotEmpty()) {
        val service = missingAccounts.first()
        val name = if (service == "spotify") "Spotify" else "YouTube Music"
        val dismiss = { missingAccounts = emptyList<String>() }
        val title: @Composable () -> Unit = { Text(stringResource(R.string.library_sync_login_required)) }
        val body: @Composable () -> Unit = { Text(stringResource(R.string.library_sync_login_required_detail, name)) }
        val confirm: @Composable () -> Unit = {
            TextButton(onClick = {
                missingAccounts = emptyList()
                verified = false
                if (service == "spotify") com.music.spotui.di.SessionActions.openSpotifyLogin(ctx)
                else signingIn = true
            }) { Text(stringResource(if (service == "spotify") R.string.library_sync_spotify_login else R.string.library_sync_ytm_login)) }
        }
        val cancel: @Composable () -> Unit = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } }
        if (immersive) com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog(
            onDismissRequest = dismiss, title = title, text = body, confirmButton = confirm, dismissButton = cancel)
        else AlertDialog(onDismissRequest = dismiss, title = title, text = body, confirmButton = confirm, dismissButton = cancel)
    }
    imported?.let { pendingImport ->
        AlertDialog(onDismissRequest = { imported = null },
            title = { Text(stringResource(R.string.library_sync_import)) },
            text = { Text(stringResource(R.string.library_sync_import_warning)) },
            confirmButton = { TextButton(onClick = { imported = null; action { LibrarySyncRuntime.import(pendingImport) } }) {
                Text(stringResource(R.string.library_sync_import))
            } }, dismissButton = { TextButton(onClick = { imported = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
    val sections = mutableListOf<Pair<String, @Composable () -> Unit>>()
    if (!loaded) sections += "loading" to { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    val current = job
    if (loaded && current == null) {
        sections += "direction" to {
            SyncRow("Spotify → YouTube Music", immersive, enabled = !busy, selected = source == "spotify") {
                source = "spotify"; verified = false; playlists = emptyList(); selected = emptySet()
            }
            SyncRow("YouTube Music → Spotify", immersive, enabled = !busy, selected = source == "ytmusic") {
                source = "ytmusic"; verified = false; playlists = emptyList(); selected = emptySet()
            }
        }
        sections += "accounts" to {
            SyncRow(stringResource(R.string.library_sync_check), immersive, enabled = !busy) { action(listOf("spotify", "ytmusic")) {
                LibrarySyncRuntime.provider(source).accountId()
                LibrarySyncRuntime.provider(if (source == "spotify") "ytmusic" else "spotify").accountId()
                val lists = LibrarySyncRuntime.provider(source).playlists()
                withContext(Dispatchers.Main) { playlists = lists; verified = true }
            } }
        }
        sections += "options" to {
            SyncToggle(stringResource(R.string.library_sync_likes), likes, immersive, !busy) { likes = it }
            SyncToggle(stringResource(R.string.library_sync_fast_title), fast, immersive, !busy, detail = stringResource(R.string.library_sync_fast_detail)) { fast = it }
            SyncToggle(stringResource(R.string.library_sync_restricted), restricted, immersive, !busy) { restricted = it }
        }
        if (playlists.isNotEmpty()) sections += "playlists" to {
            playlists.forEach { p -> SyncToggle(p.name, p.uri in selected, immersive, !busy) { checked ->
                selected = if (checked) selected + p.uri else selected - p.uri
            } }
        }
        sections += "create" to {
            SyncRow(stringResource(R.string.library_sync_create), immersive, enabled = verified && !busy && (likes || selected.isNotEmpty())) {
                action(listOf("spotify", "ytmusic")) { LibrarySyncRuntime.create(source, likes, fast, restricted, playlists.filter { it.uri in selected }) }
            }
        }
    }
    current?.let { current ->
        val status = when {
            current.paused && current.message == "IMPORTED" -> R.string.library_sync_imported
            current.paused && current.message == "ACCOUNT_CHANGED" -> R.string.library_sync_account_changed
            current.paused && current.message == "TARGET_CHANGED" -> R.string.library_sync_target_changed
            current.paused && current.message == "SIGN_IN" -> R.string.library_sync_sign_in
            current.paused -> R.string.library_sync_paused
            current.finished -> R.string.library_sync_done
            current.cooldownUntil > System.currentTimeMillis() && current.message == "DAILY_LIMIT" -> R.string.library_sync_limit
            current.cooldownUntil > System.currentTimeMillis() -> R.string.library_sync_retry
            running && !current.snapshotDone -> R.string.library_sync_snapshot
            running && current.message == "APPLY" -> R.string.library_sync_running
            running -> R.string.library_sync_resolving
            else -> R.string.library_sync_waiting
        }
        sections += "progress" to {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(if (current.source == "spotify") "Spotify → YouTube Music" else "YouTube Music → Spotify",
                    style = if (immersive) Immersive.BodyStrong else MaterialTheme.typography.titleMedium,
                    color = if (immersive) Immersive.Text else AppText)
                Text(stringResource(status), color = if (immersive) Immersive.TextSecondary else AppMuted,
                    style = if (immersive) Immersive.Caption else MaterialTheme.typography.bodySmall)
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                val labels = listOf(R.string.library_sync_count_snapshot, R.string.library_sync_count_found,
                    R.string.library_sync_count_applied, R.string.library_sync_count_missing)
                for (indices in listOf(0..1, 2..3)) Row(Modifier.fillMaxWidth()) {
                    indices.forEach { index -> Column(Modifier.weight(1f)) {
                        Text(java.text.NumberFormat.getIntegerInstance().format(stats[index]), color = AppText,
                            style = if (immersive) Immersive.Title else MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(labels[index]), color = if (immersive) Immersive.TextSecondary else AppMuted,
                            style = if (immersive) Immersive.Caption else MaterialTheme.typography.labelMedium)
                    } }
                }
                if (current.cooldownUntil > System.currentTimeMillis()) Text(
                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                        .format(java.util.Date(current.cooldownUntil)), color = AppMuted, fontSize = 13.sp)
            }
        }
        sections += "controls" to {
            SyncRow(stringResource(if (current.paused) R.string.library_sync_resume else R.string.library_sync_pause), immersive, enabled = !busy) {
                action(if (current.paused) requiredServices(current) else emptyList()) { if (current.paused) LibrarySyncRuntime.resume() else LibrarySyncRuntime.pause() }
            }
            if (!current.finished) SyncRow(stringResource(R.string.library_sync_now), immersive,
                enabled = !busy && !running && current.cooldownUntil <= System.currentTimeMillis()) { start() }
            else SyncRow(stringResource(R.string.library_sync_refresh), immersive, enabled = !busy) { action(listOf("spotify", "ytmusic")) { LibrarySyncRuntime.refresh() } }
        }
        sections += "options" to {
            SyncToggle(stringResource(R.string.library_sync_fast_title), current.fast, immersive, !busy, detail = stringResource(R.string.library_sync_fast_detail)) { value ->
                action { LibrarySyncRuntime.configure(value, current.wifiCharging) }
            }
            SyncToggle(stringResource(R.string.library_sync_restricted), current.wifiCharging, immersive, !busy) { value ->
                action { LibrarySyncRuntime.configure(current.fast, value) }
            }
        }
    }
    sections += "files" to {
        if (current != null) SyncRow(stringResource(R.string.library_sync_export), immersive, enabled = !busy) { export.launch("revera-library.json") }
        SyncRow(stringResource(R.string.library_sync_import), immersive, enabled = !busy) {
            import.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
    }
    if (busy) sections += "busy" to { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    if (failed) sections += "error" to { Text(stringResource(R.string.library_sync_error),
        color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(16.dp)) }
    if (immersive) {
        ImmersivePage(title = stringResource(R.string.library_sync_title), onBack = back,
            subtitle = stringResource(R.string.library_sync_summary)) {
            sections.forEach { (key, content) -> immersiveGroup("backup:$key") { row { Column { content() } } } }
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.library_sync_summary), color = AppMuted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
            sections.forEach { (_, content) ->
                Surface(shape = RoundedCornerShape(16.dp), color = com.music.spotui.ui.theme.AppText.copy(alpha = 0.045f)) {
                    Column(Modifier.fillMaxWidth()) { content() }
                }
            }
            Spacer(Modifier.height(com.music.spotui.ui.components.bottomBarsSpace()))
        }
    }
}

@Composable
private fun SyncRow(label: String, immersive: Boolean, enabled: Boolean = true, selected: Boolean = false,
    expanded: Boolean? = null, click: () -> Unit) {
    if (immersive) ImmersiveGroupRow(title = label, enabled = enabled, onClick = if (enabled) click else null,
        value = if (selected) "✓" else null, chevron = expanded == false)
    else Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = click)
        .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = if (enabled) AppText else AppMuted.copy(alpha = 0.5f), fontSize = 15.sp, modifier = Modifier.weight(1f))
        if (selected) Text("✓", color = com.music.spotui.ui.theme.AppAccent)
        if (expanded == false) Text("›", color = AppMuted, fontSize = 22.sp)
    }
}

@Composable
private fun SyncToggle(label: String, checked: Boolean, immersive: Boolean, enabled: Boolean, detail: String? = null, change: (Boolean) -> Unit) {
    if (immersive) ImmersiveSwitchRow(label, checked, change, detail = detail, enabled = enabled)
    else Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { change(!checked) }
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = AppText, fontSize = 15.sp)
            if (detail != null) Text(detail, color = AppMuted, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = change, enabled = enabled)
    }
}
