package com.music.spotui.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import app.myspoti.extensions.Ask
import app.myspoti.extensions.Category
import app.myspoti.extensions.GitHubRepo
import app.myspoti.extensions.Store
import app.myspoti.extensions.StoreAction
import com.music.spotui.extensions.BuiltinExtensions
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionUpdates
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.Grants
import com.music.spotui.extensions.ProviderExtensions
import com.music.spotui.ui.components.ProviderSignInDialog
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch

/**
 * "by <author> · repository by <owner>": the manifest's author is the package's own claim, so it
 * is never shown alone as if verified (a package from a file or an address is "not verified").
 */
@Composable
internal fun authorLine(author: String, repo: String?): String {
    val owner = repo?.let { GitHubRepo.parse(it)?.owner }
    return if (owner != null) stringResource(R.string.update_author_owner, author, owner) else stringResource(R.string.update_author_unverified, author)
}

/** Updates from the repository are refused: its host ids changed (re-registered or transferred). */
@Composable
internal fun RepoChangedWarning() {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(Warning.copy(alpha = 0.10f)).padding(12.dp)) {
        Text(stringResource(R.string.update_repo_changed_title), color = Warning, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.update_repo_changed_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Icon, name, author, version and category: the top of both detail pages. */
@Composable
private fun Header(
    id: String,
    name: String,
    author: String,
    repo: String?,
    version: String,
    category: Category,
    iconUrl: String?,
    iconBytes: ByteArray?,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        ExtIcon(id, name, iconUrl, iconBytes, 72.dp)
        Column(Modifier.padding(start = 16.dp)) {
            Text(name, color = AppText, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            Text(authorLine(author, repo), color = AppMuted, fontSize = 13.sp, maxLines = 1)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VersionPill(version)
                ExtPill(stringResource(categoryLabel(category)), AppAccent, AppAccent.copy(alpha = 0.15f))
            }
        }
    }
}

/** Its actions as icons with the author's reasons, critical ones first and highlighted; the warning when there is one. */
@Composable
private fun ActionsList(asks: List<Ask>) {
    ExtSection(R.string.actions_title)
    Column(Modifier.padding(horizontal = 20.dp)) { asks.sortedByDescending { it.critical }.forEach { ActionRow(it) } }
    if (asks.any { it.critical }) Text(
        stringResource(R.string.actions_critical_warning),
        color = Warning,
        fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(10.dp)).background(Warning.copy(alpha = 0.10f)).padding(12.dp),
    )
}

@Composable
private fun Detail(label: Int, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp)) {
        Text(stringResource(label), color = AppMuted, fontSize = 12.sp, modifier = Modifier.width(110.dp))
        Text(value, color = AppText, fontSize = 12.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Tags(tags: List<String>) {
    if (tags.isEmpty()) return
    FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.forEach { ExtPill("#$it", AppMuted, tone(0xFF2A2A2A)) }
    }
}

@Composable
private fun HomepageButton(url: String?) {
    val ctx = LocalContext.current
    url?.takeIf { it.startsWith("https://") }?.let {
        TextButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.extension_homepage), color = AppAccent)
        }
    }
}

@Composable
fun ExtensionEntryScreen(navController: NavController, id: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val registry by Extensions.registry.collectAsState()
    val repos by ExtensionStore.repos.collectAsState()
    val busy by ExtensionStore.busy.collectAsState()
    val ratings by ExtensionStore.ratings.collectAsState()
    val downloads by ExtensionStore.downloads.collectAsState()
    LaunchedEffect(registry.repositories) { ExtensionStore.refresh(registry.repositories) }
    val found = remember(repos, id) { Store.newest(ExtensionStore.read())[id] }

    Page(null, navController, title = found?.second?.name ?: id) {
        if (found == null) {
            Text(stringResource(R.string.extension_not_listed), color = AppMuted, modifier = Modifier.padding(20.dp))
            return@Page
        }
        val (repo, e) = found
        val installed = registry.find(id)
        val action = Store.action(e, installed?.versionCode, appVersion)
        val m = e.preview()
        Header(e.id, e.name, e.author, e.repo, e.version, e.category(), iconOf(repo, e), installed?.let { Extensions.pkg(id)?.icon })
        e.repo?.let { repoName ->
            LaunchedEffect(repoName) { ExtensionStore.loadDownloads(repoName) }
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                RatingLine(ratings[repoName])
                downloads[repoName]?.let { Text("  ·  " + stringResource(R.string.extension_downloads, it.toString()), color = AppMuted, fontSize = 11.sp) }
            }
            RateButtons(repoName)
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            if (action == StoreAction.INCOMPATIBLE) Text(incompatibleLine(e), color = Warning, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            if (action == StoreAction.UPDATE && installed != null) Text(
                stringResource(R.string.extension_update_from, installed.version, e.version),
                color = AppMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            StateButton(
                action,
                id in busy,
                large = true,
                onInstall = { scope.launch { installFromStore(ctx, repo, e) } },
                onOpen = { navController.navigate(installedRoute(id)) },
            )
        }
        if (e.description.isNotBlank()) Text(e.description, color = AppText, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        Tags(e.tags)
        if (e.changelog.isNotBlank()) {
            ExtSection(R.string.extension_changelog)
            Text(e.changelog, color = AppText, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
        }
        incompatibleWith(e, registry)?.let { Text(it, color = Warning, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
        ActionsList(m.asksShown())
        ExtDivider()
        ExtSection(R.string.extension_details)
        e.updatedAt?.let { Detail(R.string.extension_detail_updated, it.take(10)) }
        e.minAppVersion?.let { Detail(R.string.extension_detail_min_app, it) }
        if (e.size > 0) Detail(R.string.extension_detail_size, "${(e.size + 1023) / 1024} KB")
        if (e.sha256.isNotBlank()) Detail(R.string.extension_detail_sha, e.sha256.take(16) + "…", mono = true)
        Row(Modifier.padding(horizontal = 12.dp)) {
            HomepageButton(e.homepage)
            ReportButton(e.id, e.version, e.repo, e.sha256.ifBlank { null })
        }
        Spacer(Modifier.height(bottomBarsSpace()))
    }
    InstallPrompt()
}

@Composable
fun ExtensionScreen(navController: NavController, id: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val registry by Extensions.registry.collectAsState()
    val errors by Extensions.errors.collectAsState()
    val statuses by Extensions.statuses.collectAsState()
    val logTick by Extensions.logTick.collectAsState()
    val repos by ExtensionStore.repos.collectAsState()
    val busy by ExtensionStore.busy.collectAsState()
    val checking by ExtensionUpdates.checking.collectAsState()
    LaunchedEffect(registry.repositories) { ExtensionStore.refresh(registry.repositories) }
    val e = registry.find(id)
    val pkg = remember(id, e?.sha256) { Extensions.pkg(id) }
    val m = pkg?.manifest
    val pickFile = rememberPackagePicker()
    var uninstall by remember { mutableStateOf(false) }
    val enable = rememberEnabler()
    var providerSignInId by remember { mutableStateOf<String?>(null) }
    val reqSignIn by ProviderExtensions.signInRequests.collectAsState()
    LaunchedEffect(reqSignIn) {
        if (reqSignIn == id) {
            providerSignInId = id
            ProviderExtensions.signInRequests.value = null
        }
    }
    providerSignInId?.let { extId -> ProviderSignInDialog(extId, onDismiss = { providerSignInId = null }) }

    Page(null, navController, title = e?.name ?: id) {
        if (e == null || m == null) {
            Text(stringResource(R.string.extensions_none), color = AppMuted, modifier = Modifier.padding(20.dp))
            return@Page
        }
        Header(e.id, e.name, e.author, e.origin?.repo, e.version, m.category(), null, pkg.icon)
        if (e.updateBlocked != null || ExtensionStore.identityChanged(e)) RepoChangedWarning()
        if (e.sourceGone) Text(
            stringResource(R.string.extension_source_gone),
            color = Warning,
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(Warning.copy(alpha = 0.10f)).padding(12.dp),
        )
        val refused = Grants.refused(e, m)
        if (refused.isNotEmpty()) RefusedNeedsOk(m.asksShown().filter { it.key in refused }) {
            scope.launch { Extensions.acceptAll(id); enable(id, true) }
        }
        e.pendingUpdate?.let { p ->
            UpdateNeedsOk(
                e.name,
                e.version,
                p,
                onAccept = { scope.launch { runCatching { ExtensionUpdates.accept(id) }.onFailure { toastError(ctx, it) } } },
                onKeep = { ExtensionUpdates.keepCurrent(id) },
            )
        }
        val listed = remember(repos, id) { Store.newest(ExtensionStore.read())[id] }
        if (listed != null && listed.second.versionCode > e.versionCode && e.pendingUpdate == null && e.origin == null) {
            val (repo, entry) = listed
            val action = Store.action(entry, e.versionCode, appVersion)
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(AppAccent.copy(alpha = 0.10f)).padding(12.dp),
            ) {
                Text(stringResource(R.string.extension_update_from, e.version, entry.version), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                if (entry.changelog.isNotBlank()) Text(entry.changelog, color = AppMuted, fontSize = 12.sp, maxLines = 4, modifier = Modifier.padding(top = 2.dp))
                if (action == StoreAction.INCOMPATIBLE) Text(incompatibleLine(entry), color = Warning, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(8.dp))
                StateButton(action, id in busy, onInstall = { scope.launch { installFromStore(ctx, repo, entry) } }, onOpen = {})
            }
        }
        val state = stateLine(e, errors[id], statuses[id])
        SwitchRow(
            stringResource(R.string.extension_enabled),
            state?.first ?: stringResource(if (Extensions.isRunning(id)) R.string.extension_running else R.string.extension_not_running),
            e.enabled,
            detailColor = state?.second ?: AppMuted,
        ) { enable(id, it) }
        if (m.description.isNotBlank()) Text(m.description, color = AppText, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        Tags(m.tags)
        if (m.changelog.isNotBlank()) {
            ExtSection(R.string.extension_changelog)
            Text(m.changelog, color = AppText, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
        }
        ExtDivider()
        if (Extensions.hasPage(id)) OutlinedButton(
            onClick = { navController.navigate(extensionPageRoute(id)) },
            border = BorderStroke(1.dp, AppAccent.copy(alpha = 0.6f)),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        ) { Text(stringResource(R.string.ext_open_page), color = AppAccent) }
        ExtSection(R.string.actions_title)
        Column(Modifier.padding(horizontal = 20.dp)) { m.asksShown().sortedByDescending { it.critical }.forEach { a -> ActionRow(a) } }
        if (e.rawGrants.isNotEmpty()) {
            Text(stringResource(R.string.ext_grants_title), color = AppText, fontSize = 14.sp, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp))
            Text(stringResource(R.string.ext_grants_note), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp))
            e.rawGrants.forEach { g ->
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(g.toString(), color = AppText, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    TextButton(onClick = { Extensions.revokeRawGrant(id, g) }) { Text(stringResource(R.string.ext_grant_revoke), color = Warning) }
                }
            }
        }
        if (m.settings.isNotEmpty()) {
            ExtDivider()
            ExtSection(R.string.extension_settings)
            m.settings.forEach { s -> networkEditors(id, s).forEach { SettingEditor(id, it) } }
        }
        ExtDivider()
        ExtSection(R.string.extension_details)
        Detail(R.string.extension_detail_id, e.id, mono = true)
        Detail(R.string.extension_detail_source, if (BuiltinExtensions.contains(id)) stringResource(R.string.extension_builtin) else e.source)
        e.origin?.let { o ->
            Detail(R.string.extension_detail_github, o.repo, mono = true)
            Detail(R.string.extension_detail_ref, o.label(), mono = true)
        }
        Detail(R.string.extension_detail_sha, e.sha256.take(16) + "…", mono = true)
        Row(Modifier.padding(horizontal = 12.dp)) {
            if (e.origin != null || BuiltinExtensions.contains(e.id)) TextButton(
                enabled = id !in checking,
                onClick = {
                    scope.launch {
                        val r = ExtensionUpdates.check(id, manual = true)
                        Toast.makeText(ctx, ctx.getString(checkResult(r)), Toast.LENGTH_SHORT).show()
                    }
                },
            ) { Text(stringResource(R.string.extension_check_updates), color = AppAccent) }
            e.previous?.let { prev ->
                TextButton(onClick = {
                    scope.launch {
                        runCatching { ExtensionUpdates.revert(id) }
                            .onSuccess { Toast.makeText(ctx, ctx.getString(R.string.extension_reverted, prev.version), Toast.LENGTH_SHORT).show() }
                            .onFailure { toastError(ctx, it) }
                    }
                }) { Text(stringResource(R.string.extension_revert, prev.version), color = AppAccent) }
            }
            ReportButton(e.id, e.version, e.origin?.repo, e.sha256)
        }
        Row(Modifier.padding(horizontal = 12.dp)) {
            HomepageButton(m.homepage)
            if (listed != null) TextButton(onClick = { navController.navigate(storeRoute(id)) }) { Text(stringResource(R.string.extension_see_in_store), color = AppAccent) }
            TextButton(onClick = pickFile) { Text(stringResource(R.string.extension_update_file), color = AppAccent) }
        }
        if (!BuiltinExtensions.contains(id)) OutlinedButton(
            onClick = { uninstall = true },
            border = BorderStroke(1.dp, Warning.copy(alpha = 0.6f)),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        ) { Text(stringResource(R.string.extension_uninstall), color = Warning) }
        ExtDivider()
        ExtSection(R.string.extension_log)
        val lines = remember(id, logTick) { Extensions.logLines(id) }
        if (lines.isEmpty()) Text(stringResource(R.string.extension_log_empty), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp))
        lines.takeLast(150).asReversed().forEach {
            Text(it, color = AppMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 20.dp, vertical = 1.dp))
        }
        if (lines.isNotEmpty()) TextButton(onClick = { Extensions.clearLog(id) }, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text(stringResource(R.string.extension_log_clear), color = AppAccent)
        }
        Spacer(Modifier.height(bottomBarsSpace()))
    }

    if (uninstall && e != null) AlertDialog(
        onDismissRequest = { uninstall = false },
        containerColor = tone(0xFF282828),
        text = { Text(stringResource(R.string.extension_uninstall_confirm, e.name), color = AppText) },
        confirmButton = {
            TextButton(onClick = {
                uninstall = false
                val page = navController.currentBackStackEntry
                scope.launch {
                    Extensions.uninstall(id)
                    if (navController.currentBackStackEntry == page) navController.popBackStack()
                }
            }) { Text(stringResource(R.string.extension_uninstall), color = Warning) }
        },
        dismissButton = { TextButton(onClick = { uninstall = false }) { Text(stringResource(R.string.extensions_cancel), color = AppText) } },
    )
    InstallPrompt()
}
