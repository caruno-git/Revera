package com.music.spotui.ui.navigation

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.myspoti.engine.R
import app.myspoti.extensions.ProtectedSurface
import com.music.spotui.data.api.AppUpdater
import com.music.spotui.data.api.UpdateChecker
import com.music.spotui.data.preferences.AutoUpdateCheckPref
import com.music.spotui.extensions.ProtectedSurfaceEffect
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "New version" dialog: checked at launch and on every return to the app (off the UI thread),
 * shown as soon as the answer is known. "Later" hides it; Settings > About offers the update again.
 */
@Composable
internal fun AppUpdatePrompt(releaseState: MutableState<UpdateChecker.Release?>) {
    val context = LocalContext.current
    var release by releaseState
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        // Each time the app comes to the foreground (the check itself skips when the last one is
        // under an hour old), then every 6 h while it stays open. Turned off in Settings: no
        // automatic check; the manual one there still asks.
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (AutoUpdateCheckPref.on) {
                    // The request runs on the IO dispatcher, nothing waits for it.
                    UpdateChecker.check(context)?.let { release = it }
                }
                delay(UpdateChecker.PERIODIC_MS)
            }
        }
    }
    val r = release ?: return
    ProtectedSurfaceEffect(ProtectedSurface.UPDATE)
    val scope = rememberCoroutineScope()
    val updater = AppUpdater
    val state by updater.state.collectAsState()
    val start: () -> Unit = { scope.launch { updater.update(context, r) } }
    // Back from the "Install unknown apps" page with the switch on: carry on by itself.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                updater.state.value == AppUpdater.State.NeedsPermission &&
                updater.canInstall(context)
            ) {
                start()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val dismiss = {
        updater.reset()
        UpdateChecker.dismiss(context, r)
        release = null
    }
    val res = context.resources
    val status = when (val s = state) {
        is AppUpdater.State.Downloading ->
            res.getString(R.string.update_downloading, (s.progress.coerceAtLeast(0f) * 100).toInt())
        AppUpdater.State.Installing -> res.getString(R.string.update_installing)
        AppUpdater.State.NeedsPermission -> res.getString(R.string.update_needs_permission)
        is AppUpdater.State.Failed ->
            if (s.onlyByHand) s.message else res.getString(R.string.update_failed, s.message)
        AppUpdater.State.Idle -> null
    }
    val busy = state is AppUpdater.State.Downloading || state == AppUpdater.State.Installing
    val byHand = (state as? AppUpdater.State.Failed)?.onlyByHand == true
    UpdateDialog(
        version = r.version,
        notes = r.notes,
        status = status,
        progress = (state as? AppUpdater.State.Downloading)?.progress,
        button = res.getString(
            when (state) {
                AppUpdater.State.NeedsPermission -> R.string.update_allow
                is AppUpdater.State.Failed ->
                    if (byHand) R.string.sys_update_open_page else R.string.update_retry
                else -> R.string.version_sunsetting_dialog_cta_update
            },
        ),
        onUpdate = {
            when {
                busy -> Unit
                // A release without an APK for this app, or one Android refused over it: its page.
                r.apkUrl.isBlank() || byHand -> {
                    updater.reset()
                    release = null
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(r.pageUrl))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
                state == AppUpdater.State.NeedsPermission && !updater.canInstall(context) ->
                    updater.openInstallSettings(context)
                else -> start()
            }
        },
        onLater = { if (!busy) dismiss() },
    )
}

/** The update card, in the app's own style (dark sheet, green pill), not a system dialog. */
@Composable
private fun UpdateDialog(
    version: String,
    notes: String,
    status: String?,
    progress: Float?,
    button: String,
    onUpdate: () -> Unit,
    onLater: () -> Unit,
) {
    // Only the buttons close it: a touch outside must not (the back gesture still means "Later").
    Dialog(
        onDismissRequest = onLater,
        properties = DialogProperties(dismissOnClickOutside = false),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(tone(0xFF242424))
                .padding(horizontal = 24.dp, vertical = 28.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = null,
                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(20.dp))
                    .background(tone(0xFF181818)),
            )
            Text(
                stringResource(R.string.main_update_available),
                color = AppText,
                fontFamily = AppSans,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 18.dp),
            )
            Text(
                "Revera $version",
                color = AppText.copy(alpha = 0.7f),
                fontFamily = AppSans,
                fontSize = 15.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
            // What's new (the release's CHANGELOG section), scrollable if long.
            if (notes.isNotBlank()) {
                Text(
                    notes,
                    color = AppText.copy(alpha = 0.8f),
                    fontFamily = AppSans,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(top = 16.dp).fillMaxWidth().heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
            // The download and install, under the notes.
            if (status != null) {
                Text(
                    status,
                    color = AppText.copy(alpha = 0.8f),
                    fontFamily = AppSans,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 16.dp).fillMaxWidth(),
                )
            }
            if (progress != null) {
                val bar = Modifier.padding(top = 10.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50))
                if (progress < 0f) {
                    LinearProgressIndicator(
                        modifier = bar,
                        color = AppAccent,
                        trackColor = AppText.copy(alpha = 0.15f),
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = bar,
                        color = AppAccent,
                        trackColor = AppText.copy(alpha = 0.15f),
                        drawStopIndicator = {},
                    )
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .padding(top = 24.dp)
                    .fillMaxWidth()
                    .height(48.dp)
                    .pressable(0.96f, onClick = onUpdate)
                    .clip(RoundedCornerShape(50))
                    .background(AppAccent),
            ) {
                Text(
                    button,
                    color = Color.Black,
                    fontFamily = AppSans,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                )
            }
            Text(
                stringResource(R.string.age_assurance_intro_cta_not_now),
                color = AppText,
                fontFamily = AppSans,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.padding(top = 8.dp).pressable(0.96f, onClick = onLater).padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
    }
}
