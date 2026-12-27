package com.music.spotui.ui.screens

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import com.music.spotui.data.preferences.AutoEqCatalog
import com.music.spotui.data.preferences.AutoEqProfile
import com.music.spotui.data.preferences.HeadphoneProfile
import com.music.spotui.data.preferences.searchAutoEq
import com.music.spotui.data.preferences.AutoEqProfileParser
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.ui.components.FindInListField
import com.music.spotui.ui.components.LookSheet
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberAutoEqChooser(): () -> Unit {
    val context = LocalContext.current
    LaunchedEffect(context) {
        try {
            AutoEqCatalog.load(context.assets)
        } catch (e: IOException) {
            AppLog.d("AutoEQ preload deferred: ${e.message}")
        }
    }
    var open by rememberSaveable { mutableStateOf(false) }
    if (open) {
        AutoEqChooser(
            onSelect = { EqualizerPref.setAutoEqProfile(context, it); open = false },
            close = { open = false },
        )
    }
    return { open = true }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AutoEqChooser(onSelect: (AutoEqProfile) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var importError by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            val profile = withContext(Dispatchers.IO) {
                try {
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: "AutoEQ"
                    resolver.openInputStream(uri)?.use { input ->
                        val bytes = ByteArray(65_537)
                        var length = 0
                        while (length < bytes.size) {
                            val count = input.read(bytes, length, bytes.size - length)
                            if (count < 0) break
                            length += count
                        }
                        if (length == bytes.size) null else AutoEqProfileParser.parse(
                            name.substringBeforeLast('.'), String(bytes, 0, length, Charsets.UTF_8)
                        )
                    }
                } catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
            }
            importing = false
            if (profile == null) importError = true else onSelect(profile)
        }
    }
    var catalogError by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf(AutoEqCatalog.cached) }
    LaunchedEffect(context) {
        try {
            catalog = AutoEqCatalog.load(context.assets)
        } catch (_: IOException) {
            catalogError = true
        }
    }
    var result by remember { mutableStateOf<Pair<String, List<HeadphoneProfile>>?>(null) }
    LaunchedEffect(catalog, query) {
        val entries = catalog ?: return@LaunchedEffect
        if (query.isNotBlank()) result = query to withContext(Dispatchers.Default) { entries.searchAutoEq(query) }
    }
    val matches = if (query.isBlank()) catalog else result?.takeIf { it.first == query }?.second
    val scroll = rememberLazyListState()
    LaunchedEffect(query) { scroll.scrollToItem(0) }
    LookSheet(onDismissRequest = close, containerColor = AppBackground,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 18.dp)) {
            Text(stringResource(R.string.equalizer_autoeq), color = AppText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            FindInListField(query, { query = it }, stringResource(R.string.autoeq_search), Modifier.padding(vertical = 8.dp))
            TextButton(onClick = { importError = false; picker.launch(arrayOf("text/*", "application/octet-stream")) }, enabled = !importing) {
                Text(stringResource(R.string.autoeq_from_file), color = AppAccent)
            }
            if (importError) Text(stringResource(R.string.equalizer_autoeq_invalid), color = AppText)
            if (catalogError) Text(stringResource(R.string.page_load_failed), color = AppMuted)
            else if (matches == null || importing) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (matches.isEmpty()) Text(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, query), color = AppMuted)
            LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(matches.orEmpty(), key = { it.key }) { item ->
                    Column(Modifier.fillMaxWidth().clickable(enabled = !importing) {
                        onSelect(item.tuning())
                    }.padding(vertical = 10.dp)) {
                        Text(item.model, color = AppText, fontWeight = FontWeight.Medium)
                        Text(item.source, color = AppMuted, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
