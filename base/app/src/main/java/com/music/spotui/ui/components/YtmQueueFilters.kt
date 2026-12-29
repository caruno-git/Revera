package com.music.spotui.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.ytmusic.YtmQueueRecommendations
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.di.YtmWebPlayback
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The server's actual queue filters, shared by Classic and Immersive. */
@Composable
internal fun YtmQueueFilters(immersive: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val source = SongPlayer.nowPlaying.value.uri
    val api = remember { YtmQueueRecommendations(YtmRuntime.account.api) }
    var filters by remember(source) { mutableStateOf<List<YtmQueueRecommendations.Filter>>(emptyList()) }
    var selected by remember(source) { mutableStateOf<String?>(null) }
    var loading by remember(source) { mutableStateOf(true) }
    var busy by remember(source) { mutableStateOf(false) }
    var failed by remember(source) { mutableStateOf(false) }
    var attempt by remember(source) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(source, attempt) {
        loading = true; failed = false
        try {
            val page = api.load(source)
            filters = page.filters
            // Loading choices leaves the existing queue intact; select a chip only after applying it.
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (loading || busy) CircularProgressIndicator(Modifier.padding(8.dp).size(16.dp), strokeWidth = 2.dp, color = AppAccent)
            if (loading) Text(stringResource(R.string.ytm_queue_filters_loading), color = AppText, fontSize = 12.sp)
            filters.forEach { filter ->
                val active = filter.id == selected
                val background = if (active) { if (immersive) Color.White else AppAccent }
                    else if (immersive) Color.White.copy(alpha = 0.14f) else tone(0xFF2A2A2A)
                Text(filter.title, fontSize = 12.sp, color = if (active) Color.Black else AppText,
                    modifier = Modifier.clip(CircleShape).background(background)
                        .selectable(active, enabled = !busy && !loading, role = Role.RadioButton) {
                            if (filter.id == selected) return@selectable
                            busy = true; failed = false
                            scope.launch {
                                try {
                                    val page = api.load(source, filter)
                                    if (SongPlayer.nowPlaying.value.uri != source) return@launch
                                    check(page.tracks.isNotEmpty()) { "Empty queue filter" }
                                    if (com.music.spotui.di.LocalPlayer.active.value)
                                        com.music.spotui.di.YtmDownloadRadio.replaceRecommendations(page.tracks.map(Graph.api::songOf))
                                    else YtmWebPlayback.replaceRecommendations(page.tracks.map(Graph.api::songOf))
                                    selected = filter.id
                                    Toast.makeText(context, context.getString(R.string.ytm_queue_filter_applied, filter.title), Toast.LENGTH_SHORT).show()
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { failed = true }
                                finally { busy = false }
                            }
                        }.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
        if (!loading && (failed || filters.isEmpty())) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (failed) R.string.ytm_queue_filters_error else R.string.ytm_queue_filters_empty),
                Modifier.weight(1f), color = AppText, fontSize = 12.sp)
            TextButton(onClick = { attempt++ }, enabled = !busy) { Text(stringResource(R.string.home_retry)) }
        }
    }
}

/** A pending radio request is visible even before it has supplied any queue rows. */
@Composable
internal fun YtmRadioQueueStatus(loading: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = AppAccent)
        Text(stringResource(if (loading) R.string.ytm_radio_queue_loading else R.string.ytm_queue_filters_error),
            Modifier.weight(1f), color = AppText, fontSize = 13.sp)
        if (!loading) TextButton(onClick = { YtmWebPlayback.retryRadio() }) { Text(stringResource(R.string.home_retry)) }
    }
}
