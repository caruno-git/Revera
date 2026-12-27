package com.music.spotui.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.preferences.HeaderFontPref
import kotlinx.coroutines.launch

/** Shared controls in both looks; imported fonts apply to headings, not track rows or controls. */
@Composable
fun HeaderFontControls(text: Color, muted: Color) {
    for (kind in HeaderFontPref.Kind.entries) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var open by remember { mutableStateOf(false) }
        var importing by remember { mutableStateOf(false) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch {
                importing = true
                try {
                    if (!HeaderFontPref.install(context, kind, uri)) Toast.makeText(context, R.string.header_font_invalid, Toast.LENGTH_LONG).show()
                } finally { importing = false }
            }
        }
        val title = stringResource(if (kind == HeaderFontPref.Kind.ARTIST) R.string.header_font_artist else R.string.header_font_album)
        Column(Modifier.fillMaxWidth().clickable(enabled = !importing) { open = true }.padding(horizontal = 20.dp, vertical = 10.dp)) {
            Text(title, color = text, fontSize = 16.sp)
            Text(stringResource(if (importing) R.string.header_font_importing else fontLabel(HeaderFontPref.choice(kind))), color = muted, fontSize = 13.sp,
                fontFamily = HeaderFontPref.family(kind))
        }
        if (open) AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = { Column {
                for (choice in HeaderFontPref.choices.filter { it != "custom" || HeaderFontPref.hasCustom(kind) }) {
                    TextButton(onClick = { HeaderFontPref.select(kind, choice); open = false }) {
                        Text(stringResource(fontLabel(choice)))
                    }
                }
                TextButton(onClick = { open = false; launcher.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.header_font_import)) }
            } },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun fontLabel(choice: String): Int = when (choice) {
    "serif" -> R.string.header_font_serif
    "sans" -> R.string.header_font_sans
    "mono" -> R.string.header_font_mono
    "custom" -> R.string.header_font_custom
    else -> R.string.header_font_default
}
