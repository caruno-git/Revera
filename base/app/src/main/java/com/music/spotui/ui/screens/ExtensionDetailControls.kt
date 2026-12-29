package com.music.spotui.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.extensions.Action
import app.myspoti.extensions.Ask
import app.myspoti.extensions.Change
import app.myspoti.extensions.GitHub
import app.myspoti.extensions.GitHubAuth
import app.myspoti.extensions.Level
import app.myspoti.extensions.ProtectedSurface
import app.myspoti.extensions.Setting
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionUpdates
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.PendingUpdate
import com.music.spotui.extensions.ProtectedSurfaceEffect
import com.music.spotui.extensions.SectionPlacement
import com.music.spotui.extensions.askLabel
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** An option of the extension (manifest `settings`) as text: what the user set, else its default. */
internal fun settingInitial(id: String, s: Setting): String {
    val stored = Extensions.settingValues(id)[s.key]
    return (stored?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } ?: s.default)
        ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty()
}

/** Saves [v] as JSON, typed as the option is; a number that is not one saves nothing. */
internal fun saveSetting(id: String, s: Setting, v: String) {
    val json = when (s.type) {
        "toggle" -> JsonPrimitive(v == "true").toString()
        "number" -> v.toLongOrNull()?.let { JsonPrimitive(it).toString() } ?: v.toDoubleOrNull()?.let { JsonPrimitive(it).toString() }
        else -> JsonPrimitive(v).toString()
    }
    Extensions.setSetting(id, s.key, json)
}

/**
 * A setting as the editors it is shown with: itself, or for a per-network one
 * ([Setting.splitsByNetwork]) its Wi-Fi value and its mobile data value.
 */
@Composable
internal fun networkEditors(id: String, s: Setting): List<Setting> {
    if (!s.splitsByNetwork) return listOf(s)
    val wifi = Extensions.settingValues(id)[s.key]?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
    return listOf(
        s.copy(label = stringResource(R.string.ext_setting_wifi, s.label)),
        s.copy(key = Setting.cellKey(s.key), label = stringResource(R.string.ext_setting_cell, s.label), default = wifi ?: s.default),
    )
}

/**
 * An extension's settings announced in Settings -> Playback or Downloads (manifest `section`),
 * under a discreet "<name> settings", drawn as on its page.
 */
@Composable
internal fun ExtensionSectionSettings(p: SectionPlacement) {
    Text(
        stringResource(R.string.ext_section_settings, p.name),
        color = AppMuted,
        fontSize = 12.sp,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 2.dp),
    )
    p.settings.forEach { s -> networkEditors(p.extensionId, s).forEach { SettingEditor(p.extensionId, it) } }
}

/** One of the extension's options (manifest `settings`), saved as JSON as it changes. */
@Composable
internal fun SettingEditor(id: String, s: Setting) {
    var value by remember(id, s.key) { mutableStateOf(settingInitial(id, s)) }
    fun save(v: String) {
        value = v
        saveSetting(id, s, v)
    }
    when (s.type) {
        "toggle" -> SwitchRow(s.label, s.description, value == "true") { save(it.toString()) }
        "button" -> Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
            OutlinedButton(onClick = { Extensions.pressSetting(id, s.key) }, border = BorderStroke(1.dp, AppAccent.copy(alpha = 0.6f))) {
                Text(s.label, color = AppAccent)
            }
            if (s.description.isNotBlank()) Text(s.description, color = AppMuted, fontSize = 12.sp)
        }
        "choice" -> Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
            Text(s.label, color = AppText, fontSize = 16.sp)
            if (s.description.isNotBlank()) Text(s.description, color = AppMuted, fontSize = 12.sp)
            s.options.forEach { o ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().toggleable(value == o, role = Role.RadioButton) { save(o) }) {
                    RadioButton(selected = value == o, onClick = null)
                    Text(s.optionLabel(o), color = AppText, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
        else -> Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
            OutlinedTextField(
                value = value,
                onValueChange = ::save,
                label = { Text(s.label) },
                singleLine = true,
                visualTransformation = if (s.type == "secret") PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when (s.type) {
                        "number" -> KeyboardType.Number
                        "secret" -> KeyboardType.Password
                        else -> KeyboardType.Text
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (s.description.isNotBlank()) Text(s.description, color = AppMuted, fontSize = 12.sp)
        }
    }
}

/** The toast after "Check for updates". */
internal fun checkResult(r: ExtensionUpdates.Result): Int = when (r) {
    ExtensionUpdates.Result.UP_TO_DATE, ExtensionUpdates.Result.NOT_FROM_GITHUB -> R.string.extension_check_up_to_date
    ExtensionUpdates.Result.APPLIED -> R.string.extension_check_applied
    ExtensionUpdates.Result.WAITING -> R.string.update_check_waiting
    ExtensionUpdates.Result.REPO_CHANGED -> R.string.update_check_repo_changed
    ExtensionUpdates.Result.NEEDS_OK -> R.string.extension_check_needs_ok
    ExtensionUpdates.Result.DECLINED -> R.string.extension_check_declined
    ExtensionUpdates.Result.SOURCE_GONE -> R.string.extension_source_gone
    ExtensionUpdates.Result.INCOMPATIBLE -> R.string.extension_check_incompatible
    ExtensionUpdates.Result.BLOCKED -> R.string.extension_check_blocked
    ExtensionUpdates.Result.FAILED -> R.string.extension_check_failed
}

/**
 * "Update needs your OK": a newer version asks what the user has not accepted.
 */
@Composable
internal fun UpdateNeedsOk(name: String, from: String, p: PendingUpdate, onAccept: () -> Unit, onKeep: () -> Unit) {
    ProtectedSurfaceEffect(ProtectedSurface.INSTALL)
    val critical = p.changes.any { it.critical }
    val tint = if (critical) Warning else AppAccent
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.10f)).padding(12.dp)) {
        val codeOnly = p.changes.all { it.kind == Change.Kind.CODE }
        val code = p.changes.firstOrNull { it.kind == Change.Kind.CODE }
        if (codeOnly && code != null) {
            Text(stringResource(R.string.update_code_title, name, code.added + code.removed, code.added, code.removed), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.update_code_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        } else {
            Text(stringResource(R.string.extension_update_needs_ok, from, p.kept.version), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.extension_update_needs_ok_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        }
        p.changes.forEach { c -> ChangeRow(c) }
        if (p.changelog.isNotBlank()) Text(p.changelog, color = AppMuted, fontSize = 12.sp, maxLines = 4, modifier = Modifier.padding(top = 4.dp))
        if (critical && !codeOnly) Text(stringResource(R.string.actions_critical_warning), color = Warning, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        var risk by remember(p) { mutableStateOf(false) }
        if (!codeOnly) RiskBox(risk) { risk = it }
        AcceptRow(
            accept = stringResource(if (codeOnly) R.string.update_code_update else R.string.extension_update_accept),
            enabled = risk || codeOnly,
            tint = tint,
            onAccept = onAccept,
            keep = stringResource(if (codeOnly) R.string.update_code_later else R.string.extension_update_keep),
            onKeep = onKeep,
        )
    }
}

@Composable
private fun AcceptRow(accept: String, enabled: Boolean, tint: Color, onAccept: () -> Unit, keep: String? = null, onKeep: () -> Unit = {}) {
    if (!enabled) Text(stringResource(R.string.extension_accept_tick_first), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = onAccept,
            enabled = enabled,
            colors = ButtonDefaults.buttonColors(
                containerColor = tint,
                contentColor = Color.Black,
                disabledContainerColor = AppMuted.copy(alpha = 0.25f),
                disabledContentColor = AppText.copy(alpha = 0.6f),
            ),
            modifier = Modifier.weight(1f),
        ) { Text(accept, fontWeight = FontWeight.SemiBold) }
        if (keep != null) OutlinedButton(onClick = onKeep, modifier = Modifier.weight(1f)) { Text(keep, color = AppText) }
    }
}

@Composable
internal fun RefusedNeedsOk(refused: List<Ask>, onAccept: () -> Unit) {
    ProtectedSurfaceEffect(ProtectedSurface.INSTALL)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(Warning.copy(alpha = 0.10f)).padding(12.dp)) {
        Text(stringResource(R.string.extension_refused_title), color = AppText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.extension_refused_body), color = AppMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        refused.sortedByDescending { it.critical }.forEach { ActionRow(it) }
        if (refused.any { it.critical }) Text(stringResource(R.string.actions_critical_warning), color = Warning, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        var risk by remember { mutableStateOf(false) }
        RiskBox(risk) { risk = it }
        AcceptRow(stringResource(R.string.extension_update_accept), enabled = risk, tint = Warning, onAccept = onAccept)
    }
}

@Composable
private fun ChangeRow(c: Change) {
    val action = c.action
    val ask = Ask(
        if (c.kind == Change.Kind.HOST && c.key == "*") Action.NETWORK_ANY else action?.key ?: c.key,
        if (c.critical) Level.CRITICAL else Level.NORMAL,
        c.why,
        action = action,
    )
    val label = action?.let { stringResource(askLabel(ask)) } ?: c.key
    val title = when (c.kind) {
        Change.Kind.ACTION -> stringResource(R.string.extension_change_action, label)
        Change.Kind.HOST -> stringResource(R.string.extension_change_host, if (c.key == "*") stringResource(R.string.extension_change_any_host) else c.key)
        Change.Kind.WRITE -> stringResource(R.string.extension_change_write, c.key)
        Change.Kind.EXCLUSIVE -> stringResource(R.string.extension_change_exclusive, label)
        Change.Kind.WHY -> stringResource(R.string.extension_change_why, label)
        Change.Kind.CODE -> stringResource(R.string.update_code_files, c.key.ifBlank { "main" } + " (+${c.added}/−${c.removed})")
        Change.Kind.REPO -> stringResource(R.string.extension_change_repo, c.key, c.before)
        Change.Kind.AUTHOR -> stringResource(R.string.extension_change_author, c.key, c.before)
        Change.Kind.REPLACES -> stringResource(R.string.extension_change_replaces, c.key)
        Change.Kind.CONFLICTS -> stringResource(R.string.extension_change_conflicts, c.key)
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        ActionTile(ask, 32.dp)
        Column(Modifier.padding(start = 10.dp)) {
            Text(title, color = if (c.critical) Warning else AppText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (c.why.isNotBlank()) Text("“${c.why}”", color = AppText, fontSize = 12.sp)
            if (c.kind == Change.Kind.WHY && c.before.isNotBlank()) Text(stringResource(R.string.extension_change_was, c.before), color = AppMuted, fontSize = 11.sp)
        }
    }
}

/** Opens a prefilled report on the official repository in the browser (no account in the app). */
@Composable
internal fun ReportButton(id: String, version: String, repo: String?, sha256: String?) {
    val ctx = LocalContext.current
    TextButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GitHub.reportUrl(id, version, repo, sha256)))) } }) {
        Text(stringResource(R.string.extension_report), color = Warning)
    }
}

/** Thumbs up/down on the extension's ratings issue; hidden while GitHub OAuth is not set. */
@Composable
internal fun RateButtons(repo: String) {
    if (!GitHubAuth.enabled) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ratings by ExtensionStore.ratings.collectAsState()
    val signIn by ExtensionStore.signIn.collectAsState()
    if ((ratings[repo]?.issue ?: 0) <= 0) return
    fun rate(up: Boolean) = scope.launch {
        runCatching { ExtensionStore.rate(repo, up) }
            .onSuccess { Toast.makeText(ctx, ctx.getString(R.string.extension_rated), Toast.LENGTH_SHORT).show() }
            .onFailure { toastError(ctx, it) }
    }
    Row(Modifier.padding(horizontal = 12.dp)) {
        TextButton(onClick = { rate(true) }) { Text("👍  " + stringResource(R.string.extension_rate_up), color = AppAccent) }
        TextButton(onClick = { rate(false) }) { Text("👎  " + stringResource(R.string.extension_rate_down), color = AppMuted) }
    }
    signIn?.let { code ->
        AlertDialog(
            onDismissRequest = { ExtensionStore.signIn.value = null },
            containerColor = tone(0xFF282828),
            title = { Text(stringResource(R.string.extension_signin_title), color = AppText) },
            text = {
                Column {
                    Text(stringResource(R.string.extension_signin_body, code.verificationUri), color = AppMuted, fontSize = 13.sp)
                    Text(code.userCode, color = AppText, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 10.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.verificationUri))) } }) {
                    Text(stringResource(R.string.extension_signin_open), color = AppAccent)
                }
            },
            dismissButton = { TextButton(onClick = { ExtensionStore.signIn.value = null }) { Text(stringResource(R.string.extensions_cancel), color = AppText) } },
        )
    }
}
