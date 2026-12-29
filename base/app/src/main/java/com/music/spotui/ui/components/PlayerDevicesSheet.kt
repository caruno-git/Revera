package com.music.spotui.ui.components

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.api.JamAvailability
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.music.spotui.cast.CastDeviceRows
import com.music.spotui.cast.CastDiscovery
import com.music.spotui.cast.CastPlayback
import com.music.spotui.connect.LanDeviceRows
import com.music.spotui.connect.LanDiscovery
import com.music.spotui.data.DataSaver
import com.music.spotui.data.preferences.getStreamingQuality
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

private val BadgeShape6 = RoundedCornerShape(6.dp)
private val CardShape12 = RoundedCornerShape(12.dp)
private val CardShape16 = RoundedCornerShape(16.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DevicesSheetContent(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var devices by remember { mutableStateOf<List<SongPlayer.ConnectDevice>?>(null) }
    var quality by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { devices = SongPlayer.devices() }
    val remote = SongPlayer.activeDevice.value
    val route = rememberAudioRoute()
    val headphones = remote == null && route.kind != AudioRoute.Kind.SPEAKER
    if (quality) QualitySheet(onDismiss = { quality = false })
    LookSheet(onDismissRequest = onDismiss, containerColor = ClassicSheetBackground) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.listen_on),
                color = AppText,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            // The output playing now, the song, and its quality (tap: what plays, and change it).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(CardShape16)
                    .background(tone(0xFF333333))
                    .padding(16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            activeDeviceLabel(),
                            color = AppText,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (remote == null) {
                            Text(
                                stringResource(streamingLabel(getStreamingQuality(context, DataSaver.metered))),
                                color = Color(0xFFDDDDDD),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .clip(BadgeShape6)
                                    .background(Color(0xFF4A4A4A))
                                    .clickable { quality = true }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    val title = Graph.currentSongState.title.value
                    if (title.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            Icon(Icons.Default.Equalizer, null, tint = AppAccent, modifier = Modifier.size(16.dp))
                            Text(
                                "$title — ${Graph.currentSongState.singer.value}",
                                color = AppAccent,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
                Icon(
                    when {
                        CastPlayback.device.value != null -> Icons.Default.Cast
                        remote != null -> deviceIconForType(remote.type)
                        headphones -> Icons.Default.Headphones
                        else -> Icons.Default.Smartphone
                    },
                    contentDescription = null,
                    tint = AppAccent,
                    modifier = Modifier.padding(start = 12.dp).size(40.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            val list = devices
            val self = list?.firstOrNull { it.isSelf }
            // This phone's speaker: from headphones (the system's output picker), or back from a Connect device.
            if (remote != null || headphones) {
                DeviceRow(Icons.Default.Smartphone, stringResource(R.string.connect_phone_is_self), null) {
                    if (remote != null) self?.let { SongPlayer.transferTo(it) } else AudioRoute.pickOutput(context)
                    onDismiss()
                }
            }
            // The headphones this phone plays into, while a Connect device has the music.
            if (remote != null && route.kind != AudioRoute.Kind.SPEAKER || headphones) {
                DeviceRow(
                    Icons.Default.Headphones,
                    if (route.kind == AudioRoute.Kind.BLUETOOTH) route.name.ifBlank { stringResource(R.string.label_bluetooth) }
                    else stringResource(R.string.headphones),
                    if (route.kind == AudioRoute.Kind.BLUETOOTH) stringResource(R.string.label_bluetooth) else null,
                    current = headphones,
                ) {
                    if (remote != null) self?.let { SongPlayer.transferTo(it) } else AudioRoute.pickOutput(context)
                    onDismiss()
                }
            }
            if (list == null) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AppAccent, modifier = Modifier.size(28.dp))
                }
            } else {
                list.filter { !it.isSelf && !it.isActive }.forEach { d ->
                    DeviceRow(deviceIconForType(d.type), d.name, null) {
                        SongPlayer.transferTo(d)
                        onDismiss()
                    }
                }
                if (list.none { !it.isSelf } &&
                    !headphones &&
                    remote == null &&
                    CastDiscovery.devices.isEmpty() &&
                    LanDiscovery.devices.isEmpty() &&
                    CastPlayback.device.value == null
                ) {
                    Text(
                        stringResource(R.string.no_devices),
                        color = AppText.copy(alpha = 0.7f),
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
            // Spotify Connect devices of the network that are not logged in to the account yet.
            LanDeviceRows()
            // Cast devices, for Myspoti's own songs (Spotify's go through Spotify Connect above).
            CastDeviceRows(onDismiss)
            JamSection(onDismiss)
            // Bluetooth: pair or pick headphones and speakers in the system settings.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .clip(CardShape12)
                    .background(tone(0xFF333333))
                    .clickable { AudioRoute.openBluetooth(context) }
                    .padding(14.dp),
            ) {
                Icon(Icons.Default.Bluetooth, null, tint = AppAccent, modifier = Modifier.size(26.dp))
                Text(
                    stringResource(R.string.label_bluetooth),
                    color = AppAccent,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun DeviceRow(
    icon: ImageVector,
    name: String,
    detail: String?,
    current: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (current) AppAccent else AppText, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(16.dp))
        Column {
            Text(name, color = if (current) AppAccent else AppText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (detail != null) Text(detail, color = AppMuted, fontSize = 13.sp)
        }
    }
}

/** Spotify Jam: listen together. Free accounts can join (Spotify keeps starting one to Premium). */
@Composable
private fun JamSection(onDismiss: () -> Unit) {
    val jam = MyspotiRuntime.api.jam
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session by jam.session.collectAsState()
    val availability by produceState<JamAvailability?>(null) {
        value = try {
            jam.refresh()
            jam.availability()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            JamAvailability.UNKNOWN
        }
    }
    fun failed() = Toast.makeText(context, context.getString(R.string.jam_failed), Toast.LENGTH_SHORT).show()
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.jam_title), color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        val s = session
        if (s != null) {
            Text(
                stringResource(R.string.jam_members, s.members.size),
                color = AppAccent,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            // A member: where the music plays, as Spotify let this phone in (see JamSession.listensHere).
            if (!s.isHost) {
                Text(
                    stringResource(if (s.listensHere) R.string.jam_plays_here else R.string.jam_plays_on_host),
                    color = AppMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                )
            }
            Text(
                stringResource(R.string.jam_invite),
                color = AppText,
                fontSize = 15.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        scope.launch {
                            val url = try {
                                jam.inviteLink()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            } ?: return@launch failed()
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                    .padding(vertical = 10.dp),
            )
            Text(
                stringResource(R.string.jam_leave),
                color = AppText,
                fontSize = 15.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        scope.launch {
                            try {
                                if (s.isHost) jam.end() else jam.leave()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                AppLog.d("jam: leave failed: ${e.message}")
                            }
                            onDismiss()
                        }
                    }
                    .padding(vertical = 10.dp),
            )
            return@Column
        }
        if (availability == JamAvailability.AVAILABLE) {
            Text(
                stringResource(R.string.jam_start),
                color = AppAccent,
                fontSize = 15.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        scope.launch {
                            val ok = try {
                                jam.start()
                                true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                            if (!ok) failed()
                        }
                    }
                    .padding(vertical = 10.dp),
            )
        }
        // Spotify refuses to start a Jam on a free account (FREE_USER_NOT_ALLOWED); joining one works.
        if (availability == JamAvailability.RESTRICTED && session == null) {
            Text(
                stringResource(R.string.jam_start_premium),
                color = AppMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
        // Join: scan the QR code another phone shows in its Jam.
        Text(
            stringResource(R.string.jam_scan),
            color = AppAccent,
            fontSize = 15.sp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    GmsBarcodeScanning.getClient(context).startScan()
                        .addOnSuccessListener { code -> joinJam(context, code.rawValue.orEmpty(), onDismiss) }
                        // No scanner on this phone (Play services missing or too old): say so.
                        .addOnFailureListener { failed() }
                }
                .padding(vertical = 10.dp),
        )
        // Join: an invite link copied from a message.
        Text(
            stringResource(R.string.jam_paste_link),
            color = AppAccent,
            fontSize = 15.sp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                    val raw = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    joinJam(context, raw, onDismiss)
                }
                .padding(vertical = 10.dp),
        )
    }
}

/**
 * Joins the Jam of the invite [raw] (a link, a QR code's text) on the app's scope, not the sheet's.
 * Reported: "Spotify refused the Jam" while the phone was in it: the sheet closes as soon as the
 * Jam's device shows up, which cancelled the join still waiting on the page, and that cancellation
 * was shown as a failure. Only an answer Spotify refused (or a link that is not one) says so now.
 */
private fun joinJam(context: Context, raw: String, onDismiss: () -> Unit) {
    fun failed() = Toast.makeText(context.applicationContext, context.getString(R.string.jam_failed), Toast.LENGTH_SHORT).show()
    onDismiss()
    MyspotiRuntime.scope.launch {
        // A short link (spotify.link) is followed to its token first.
        val token = JamLinks.token(raw)
            ?: return@launch withContext(Dispatchers.Main) { failed() }
        try {
            MyspotiRuntime.api.jam.join(token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.d("jam: join failed: ${e.message}")
            withContext(Dispatchers.Main) { failed() }
        }
    }
}

/** Jam invite codes: `open.spotify.com/socialsession/<token>`, or a spotify.link short link to it. */
private object JamLinks {
    private val http = OkHttpClient.Builder().followRedirects(true).build()
    private val SocialSessionUrlRegex = Regex("socialsession/([A-Za-z0-9_-]+)")
    private val SocialSessionUriRegex = Regex("spotify:socialsession:([A-Za-z0-9_-]+)")
    private val SocialSessionHtmlRegex = Regex("https://open\\.spotify\\.com/socialsession/[A-Za-z0-9_-]+")

    suspend fun token(raw: String): String? {
        val url = if (raw.contains("spotify.link") || raw.contains("spoti.fi")) resolve(raw) ?: raw else raw
        SocialSessionUrlRegex.find(url)?.let { return it.groupValues[1] }
        SocialSessionUriRegex.find(url)?.let { return it.groupValues[1] }
        return null
    }

    /** Where a short link leads (its final URL after redirects). */
    private suspend fun resolve(link: String): String? = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(link).header("user-agent", "Mozilla/5.0").build()).execute().use { r ->
                val final = r.request.url.toString()
                // Some short links answer with a page that holds the target in a meta refresh / link.
                if (final.contains("socialsession")) final
                else SocialSessionHtmlRegex.find(r.body.string())?.value ?: final
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SleepTimerSheetContent(onDismiss: () -> Unit) {
    val active = SongPlayer.sleepEndsAt.value != null
    LookSheet(onDismissRequest = onDismiss, containerColor = ClassicSheetBackground) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.context_menu_sleep_timer),
                color = AppText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            val endOfTrack = stringResource(R.string.context_menu_sleep_timer_end_of_track)
            val options = buildList {
                for (m in listOf(5, 10, 15, 30, 45)) add(stringResource(R.string.sleep_minutes, m) to m)
                add(stringResource(R.string.mute_chat_duration_one_hour) to 60)
                add(endOfTrack to 0)
            }
            options.forEach { (label, minutes) ->
                Text(
                    label,
                    color = AppText,
                    fontSize = 16.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            SongPlayer.setSleepTimer(minutes)
                            onDismiss()
                        }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
            if (active) {
                Text(
                    stringResource(R.string.context_menu_sleep_timer_turn_off),
                    color = AppAccent,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            SongPlayer.setSleepTimer(null)
                            onDismiss()
                        }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        }
    }
}
