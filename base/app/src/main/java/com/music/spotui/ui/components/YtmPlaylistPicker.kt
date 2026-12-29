package com.music.spotui.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmActions
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.immersive.sheets.ImmersiveSheet
import com.music.spotui.ui.immersive.sheets.ImmersiveSheetHeader
import com.music.spotui.ui.immersive.sheets.ImmersiveSheetRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Server-provided editable playlists and add/remove commands, never Spotify playlist IDs. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun YtmPlaylistPicker(song: SongsModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uri = song.url.removePrefix("catalog:")
    var lists by remember(uri) { mutableStateOf<List<YtmActions.PlaylistOption>?>(null) }
    var error by remember(uri) { mutableStateOf(false) }
    var request by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(uri, request) {
        error = false
        try { lists = YtmRuntime.account.actions.playlists(uri) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
    }
    if (creating) {
        com.music.spotui.ui.screens.NameDialog(stringResource(R.string.create_playlist_content_description), "",
            stringResource(R.string.create_playlist_create_button), { creating = false }) { name ->
            creating = false; busy = true
            MyspotiRuntime.scope.launch {
                try { YtmRuntime.account.actions.createPlaylist(name, uri); request++ }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { Toast.makeText(context, R.string.playlist_change_refused, Toast.LENGTH_SHORT).show() }
                finally { busy = false }
            }
        }
    }
    val body: @Composable ColumnScope.() -> Unit = {
        ImmersiveSheetHeader(song.title, stringResource(R.string.context_menu_add_to_playlist), song.coverUri)
        FindInListField(query, { query = it }, stringResource(R.string.add_to_playlist_search_hint), Modifier.padding(horizontal = 20.dp))
        ImmersiveSheetRow(Icons.Rounded.Add, stringResource(R.string.create_playlist_content_description), enabled = !busy) { creating = true }
        if (lists == null && !error) Text(stringResource(R.string.loading_playlists), Modifier.padding(20.dp))
        if (error) ImmersiveSheetRow(Icons.Rounded.Refresh, stringResource(R.string.home_retry)) { request++ }
        val shown = remember(lists, query) { lists.orEmpty().filter { matchesFind(query, it.title) } }
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(shown.size, key = { "${shown[it].id}:$request" }) { index ->
                val pl = shown[index]
                val selected by produceState<Boolean?>(null, uri, pl.id, request) {
                    try { value = YtmRuntime.account.actions.contains(uri, pl) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = true }
                }
                ImmersiveSheetRow(if (selected == true) Icons.Rounded.CheckCircle else Icons.Rounded.AddCircleOutline,
                    pl.title, enabled = !busy && selected != null && (if (selected == true) pl.canRemove else pl.canAdd)) {
                    val add = selected != true
                    android.util.Log.d("ReveraYtmActions", "playlist action add=$add video=${uri.substringAfterLast(':')} playlist=${pl.id}")
                    busy = true
                    MyspotiRuntime.scope.launch {
                        try {
                            YtmRuntime.account.actions.inPlaylist(uri, pl, add)
                            android.util.Log.d("ReveraYtmActions", "playlist action completed add=$add playlist=${pl.id}")
                            request++
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            android.util.Log.w("ReveraYtmActions", "playlist action failed: ${e.javaClass.simpleName}")
                            Toast.makeText(context, R.string.playlist_change_refused, Toast.LENGTH_SHORT).show()
                        }
                        finally { busy = false }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    if (com.music.spotui.ui.navigation.isImmersive()) ImmersiveSheet(onDismiss, imageUrl = song.coverUri, content = body)
    else LookSheet(onDismissRequest = onDismiss, containerColor = com.music.spotui.ui.theme.tone(0xFF282828), content = body)
}
