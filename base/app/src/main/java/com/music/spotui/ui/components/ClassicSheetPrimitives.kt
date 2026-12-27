package com.music.spotui.ui.components

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.extensions.ACCOUNT_SOURCE
import com.music.spotui.extensions.BuiltinAudioSources
import com.music.spotui.extensions.Registry
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone

internal val ClassicSheetBackground: Color get() = tone(0xFF282828)
internal val ClassicPickerSheetBackground: Color get() = tone(0xFF1A1A1A)
internal val ClassicSheetDividerColor: Color get() = tone(0xFF3E3E3E)

internal val ClassicCoverShape4 = RoundedCornerShape(4.dp)
internal val ClassicPillShape = RoundedCornerShape(50)

internal val ClassicLikedGradient = Brush.linearGradient(
    listOf(Color(0xFF4A39EA), Color(0xFF868AE1)),
)

/** Maximum wait for a playlist picker before showing cached or fallback entries. */
internal const val PICKER_LOAD_TIMEOUT_MS = 15_000L

private val MainThreadHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

/** Posts [block] onto the main looper without allocating a fresh Handler per call. */
internal fun runOnMainThread(block: () -> Unit) {
    MainThreadHandler.post(block)
}

/** Posts a Toast on the main looper so it survives sheet dismissal or background callbacks. */
internal fun showMainThreadToast(context: Context, text: String, length: Int = Toast.LENGTH_SHORT) {
    runOnMainThread { Toast.makeText(context, text, length).show() }
}

/** True when [url] addresses a YouTube Music track (with or without the catalog: prefix). */
internal fun isYtmTrackUrl(url: String): Boolean =
    url.removePrefix("catalog:").startsWith("ytmusic:track:")

/** The 48 dp Liked Songs tile (heart on Spotify's gradient) shared by playlist pickers. */
@Composable
internal fun LikedSongsCoverBox() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(ClassicCoverShape4)
            .background(ClassicLikedGradient),
    ) {
        Icon(
            Icons.Default.Favorite,
            contentDescription = null,
            tint = AppText,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Standard dark-sheet outlined text field colors shared by Classic dialogs and sheets. */
@Composable
internal fun classicOutlinedFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedTextColor = AppText,
    unfocusedTextColor = AppText,
    cursorColor = AppAccent,
    focusedBorderColor = AppAccent,
    unfocusedBorderColor = Color(0xFF555555),
    focusedLabelColor = AppAccent,
    unfocusedLabelColor = AppMuted,
)

/** Inset 0.5 dp separator line inside Immersive grouped card surfaces. */
@Composable
internal fun ImmersiveCardDivider() {
    Box(
        Modifier
            .padding(start = 16.dp)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(Immersive.Separator),
    )
}

/** Standard Classic radio choice row with optional subtitle, used in quality and source pickers. */
@Composable
internal fun ClassicRadioOptionRow(
    label: String,
    selected: Boolean,
    detail: String? = null,
    detailColor: Color = AppMuted,
    minHeight: Dp = 56.dp,
    verticalPadding: Dp = 4.dp,
    labelFontSize: TextUnit = 16.sp,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = verticalPadding),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            modifier = Modifier.padding(horizontal = 8.dp),
            colors = RadioButtonDefaults.colors(selectedColor = AppAccent, unselectedColor = AppMuted),
        )
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, color = if (selected) AppAccent else AppText, fontSize = labelFontSize)
            if (detail != null) {
                Text(detail, color = detailColor, fontSize = 12.sp)
            }
        }
    }
}

/** Maps audio source IDs to user-facing display names. */
internal fun resolveAudioSourceNames(
    ids: List<String>,
    registry: Registry,
    accountName: String,
): Map<String, String> = ids.associateWith { id ->
    if (id == ACCOUNT_SOURCE) accountName
    else BuiltinAudioSources.name(id) ?: registry.find(id)?.name ?: id
}

/** Role subtitle ("Primary player" / "Secondary player") for built-in audio sources, or null. */
@Composable
internal fun audioSourceRoleLabel(id: String, primaryAccount: String): String? =
    when (BuiltinAudioSources.playerRole(id, primaryAccount)) {
        BuiltinAudioSources.PlayerRole.PRIMARY -> stringResource(R.string.sources_primary_player)
        BuiltinAudioSources.PlayerRole.SECONDARY -> stringResource(R.string.sources_secondary_player)
        BuiltinAudioSources.PlayerRole.NONE -> null
    }
