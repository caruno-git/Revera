/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.ui.DesktopAppLanguage
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraIcons
import app.revera.desktop.ui.look.DesktopThinSlider
import app.revera.desktop.ui.look.reveraPressable
import app.revera.desktop.ui.rememberDesktopFileImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_UI_SCALE = 0.75f
private const val MAX_UI_SCALE = 1.50f
private const val UI_SCALE_STEP = 0.05f
private const val DEFAULT_UI_SCALE = 1.00f
private const val MIN_WALLPAPER_DIM = 20
private const val MAX_WALLPAPER_DIM = 92
private const val MAX_WALLPAPER_BLUR_DP = 24
private val ScaleResetShape = RoundedCornerShape(4.dp)

@Composable
internal fun AppearanceLanguageAndScaleRows(
    settings: DesktopSettings,
    services: DesktopAppServices,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()

    val resolvedSystemNative = remember {
        DesktopAppLanguage.nativeName(DesktopAppLanguage.matchSystemLocale(java.util.Locale.getDefault()))
    }

    var scaleFraction by remember(settings.uiScale) {
        mutableFloatStateOf(scaleToFraction(settings.uiScale))
    }
    val snappedScale = remember(scaleFraction) {
        snapUiScale(MIN_UI_SCALE + scaleFraction * (MAX_UI_SCALE - MIN_UI_SCALE))
    }
    val scalePercent = (snappedScale * 100f).roundToInt()
    val isDefaultScale = abs(snappedScale - DEFAULT_UI_SCALE) < 0.005f

    SettingsActionRow(
        title = strings.t("settings.language_title"),
        description = strings.t("settings.language_desc"),
        icon = Icons.Rounded.Language,
        iconTint = Color(0xFF06B6D4),
    ) {
        DesktopLanguagePickerButton(
            selectedTag = settings.language,
            systemSubtitle = strings.tf("settings.language_system_desc", resolvedSystemNative),
            onSelect = { tag ->
                scope.launch { services.settings.update { it.copy(language = tag) } }
            },
        )
    }

    SettingsRowDivider()

    SettingsControlBlock(
        title = strings.t("settings.scale_title"),
        description = strings.t("settings.scale_desc"),
        icon = Icons.Rounded.OpenInFull,
        iconTint = Color(0xFF10B981),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "$scalePercent%",
                color = palette.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            DesktopThinSlider(
                value = scaleFraction.coerceIn(0f, 1f),
                onValueChange = { next -> scaleFraction = next.coerceIn(0f, 1f) },
                onValueChangeFinished = {
                    val target = snapUiScale(MIN_UI_SCALE + scaleFraction * (MAX_UI_SCALE - MIN_UI_SCALE))
                    scaleFraction = scaleToFraction(target)
                    scope.launch { services.settings.update { it.copy(uiScale = target) } }
                },
                activeColor = palette.accent,
                inactiveColor = Color.White.copy(alpha = 0.16f),
                modifier = Modifier.weight(1f),
            )
            CompactScaleResetButton(
                label = "${strings.t("settings.scale_reset")} (100%)",
                enabled = !isDefaultScale,
                onClick = {
                    scaleFraction = scaleToFraction(DEFAULT_UI_SCALE)
                    scope.launch { services.settings.update { it.copy(uiScale = DEFAULT_UI_SCALE) } }
                },
            )
        }
    }
}

@Composable
internal fun AppearanceWallpaperRows(
    settings: DesktopSettings,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
) {
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val wallpaperBitmap = rememberDesktopFileImage(settings.wallpaperPath)
    val hasWallpaper = !settings.wallpaperPath.isNullOrBlank()

    var dimFraction by remember(settings.wallpaperDimPercent) {
        mutableFloatStateOf(((settings.wallpaperDimPercent - MIN_WALLPAPER_DIM).toFloat() / (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).coerceIn(0f, 1f))
    }
    var blurFraction by remember(settings.wallpaperBlurDp) {
        mutableFloatStateOf((settings.wallpaperBlurDp.toFloat() / MAX_WALLPAPER_BLUR_DP).coerceIn(0f, 1f))
    }
    val dimPercentPreview = (MIN_WALLPAPER_DIM + dimFraction * (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).roundToInt()
    val blurDpPreview = (blurFraction * MAX_WALLPAPER_BLUR_DP).roundToInt()

    SettingsActionRow(
        title = strings.t("settings.wallpaper_title"),
        description = settings.wallpaperPath?.takeIf { it.isNotBlank() }?.let { File(it).name } ?: strings.t("settings.wallpaper_none"),
        icon = Icons.Rounded.Image,
        iconTint = Color(0xFFEC4899),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (wallpaperBitmap != null) {
                Image(wallpaperBitmap, strings.t("settings.wallpaper_title"), contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp, 30.dp).clip(RoundedCornerShape(4.dp)))
            }
            DesktopSecondaryButton(if (hasWallpaper) strings.t("settings.wallpaper_change") else strings.t("settings.wallpaper_pick"), icon = Icons.Rounded.Image, onClick = {
                scope.launch {
                    val chosen = withContext(Dispatchers.IO) { services.os.pickFile(strings.t("settings.wallpaper_title"), listOf("png", "jpg", "jpeg", "webp")) }
                    if (chosen != null) {
                        services.settings.update { it.copy(wallpaperPath = chosen.absolutePath) }
                        navigator.showStatus(chosen.name)
                    }
                }
            })
            if (hasWallpaper) {
                DesktopSecondaryButton(strings.t("settings.wallpaper_clear"), icon = Icons.Rounded.Close, onClick = {
                    scope.launch {
                        services.settings.update { it.copy(wallpaperPath = null) }
                        navigator.showStatus(strings.t("settings.wallpaper_none"))
                    }
                })
            }
        }
    }

    AnimatedVisibility(
        visible = hasWallpaper,
        enter = expandVertically(tween(180)) + fadeIn(tween(160)),
        exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsRowDivider()
            SettingsSliderRow(strings.t("settings.wallpaper_dim"), "$dimPercentPreview%", dimFraction, onValueChange = { dimFraction = it }, onValueChangeFinished = {
                val target = (MIN_WALLPAPER_DIM + dimFraction * (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).roundToInt()
                scope.launch { services.settings.update { it.copy(wallpaperDimPercent = target) } }
            })
            SettingsSliderRow(
                title = strings.t("settings.wallpaper_blur"),
                valueLabel = if (blurDpPreview == 0) strings.t("settings.off") else "$blurDpPreview dp",
                value = blurFraction,
                onValueChange = { blurFraction = it },
                onValueChangeFinished = {
                    val target = (blurFraction * MAX_WALLPAPER_BLUR_DP).roundToInt()
                    scope.launch { services.settings.update { it.copy(wallpaperBlurDp = target) } }
                },
            )
        }
    }
}

@Composable
internal fun AppearanceInterfaceControlsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
) {
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()

    SettingsGroup(
        title = strings.t("settings.controls_group"),
        subtitle = strings.t("settings.controls_desc"),
    ) {
        SettingsToggleRow(
            title = strings.t("settings.canvas_title"),
            description = strings.t("settings.canvas_desc"),
            checked = settings.showCanvasVideos,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showCanvasVideos = enabled) } }
            },
            icon = Icons.Rounded.SlowMotionVideo,
            iconTint = Color(0xFFEC4899),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_topbar_updates"),
            description = strings.t("settings.ctrl_topbar_updates_desc"),
            checked = settings.showTopBarUpdates,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showTopBarUpdates = enabled) } }
            },
            icon = Icons.Rounded.Notifications,
            iconTint = Color(0xFFF59E0B),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_topbar_friends"),
            description = strings.t("settings.ctrl_topbar_friends_desc"),
            checked = settings.showTopBarFriends,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showTopBarFriends = enabled) } }
            },
            icon = DesktopReveraIcons.Friends,
            iconTint = Color(0xFF38BDF8),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_player_now_playing"),
            description = strings.t("settings.ctrl_player_now_playing_desc"),
            checked = settings.showPlayerNowPlayingButton,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showPlayerNowPlayingButton = enabled) } }
            },
            icon = Icons.Rounded.PictureInPictureAlt,
            iconTint = Color(0xFFFF4F7B),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_player_lyrics"),
            description = strings.t("settings.ctrl_player_lyrics_desc"),
            checked = settings.showPlayerLyricsButton,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showPlayerLyricsButton = enabled) } }
            },
            icon = Icons.Rounded.Lyrics,
            iconTint = Color(0xFFA855F7),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_player_queue"),
            description = strings.t("settings.ctrl_player_queue_desc"),
            checked = settings.showPlayerQueueButton,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showPlayerQueueButton = enabled) } }
            },
            icon = Icons.AutoMirrored.Rounded.QueueMusic,
            iconTint = Color(0xFF3B82F6),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_player_dsp"),
            description = strings.t("settings.ctrl_player_dsp_desc"),
            checked = settings.showPlayerDspButton,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showPlayerDspButton = enabled) } }
            },
            icon = Icons.Rounded.Equalizer,
            iconTint = Color(0xFF14B8A6),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_player_devices"),
            description = strings.t("settings.ctrl_player_devices_desc"),
            checked = settings.showPlayerDevicesButton,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showPlayerDevicesButton = enabled) } }
            },
            icon = DesktopReveraIcons.Devices,
            iconTint = Color(0xFF22C55E),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_sidebar_whats_new"),
            description = strings.t("settings.ctrl_sidebar_whats_new_desc"),
            checked = settings.showSidebarWhatsNew,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showSidebarWhatsNew = enabled) } }
            },
            icon = Icons.Rounded.NewReleases,
            iconTint = Color(0xFFFB923C),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_sidebar_live_radio"),
            description = strings.t("settings.ctrl_sidebar_live_radio_desc"),
            checked = settings.showSidebarLiveRadio,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showSidebarLiveRadio = enabled) } }
            },
            icon = DesktopReveraIcons.Radio,
            iconTint = Color(0xFF60A5FA),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_sidebar_recents"),
            description = strings.t("settings.ctrl_sidebar_recents_desc"),
            checked = settings.showSidebarRecents,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showSidebarRecents = enabled) } }
            },
            icon = Icons.Rounded.History,
            iconTint = Color(0xFF818CF8),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.ctrl_sidebar_recap"),
            description = strings.t("settings.ctrl_sidebar_recap_desc"),
            checked = settings.showSidebarRecap,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(showSidebarRecap = enabled) } }
            },
            icon = Icons.Rounded.Insights,
            iconTint = Color(0xFFEC4899),
        )
    }
}

@Composable
internal fun AppearanceHomeFeedSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
) {
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()

    SettingsGroup(title = strings.t("settings.feed_group")) {
        SettingsToggleRow(
            title = strings.t("settings.hide_podcasts"),
            description = strings.t("settings.hide_podcasts_desc"),
            checked = settings.hidePodcasts,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(hidePodcasts = enabled) } }
            },
            icon = Icons.Rounded.Podcasts,
            iconTint = Color(0xFF14B8A6),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.hide_audiobooks"),
            description = strings.t("settings.hide_audiobooks_desc"),
            checked = settings.hideAudiobooks,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(hideAudiobooks = enabled) } }
            },
            icon = Icons.Rounded.AutoStories,
            iconTint = Color(0xFF8B5CF6),
        )
        SettingsRowDivider()
        SettingsToggleRow(
            title = strings.t("settings.hide_dj"),
            description = strings.t("settings.hide_dj_desc"),
            checked = settings.hideDj,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(hideDj = enabled) } }
            },
            icon = Icons.Rounded.SmartToy,
            iconTint = Color(0xFFF59E0B),
        )
    }
}

@Composable
private fun CompactScaleResetButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalReveraPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint = if (enabled) palette.textPrimary else palette.textMuted
    val bg = when {
        !enabled -> Color.White.copy(alpha = 0.04f)
        hovered -> Color.White.copy(alpha = 0.14f)
        else -> Color.White.copy(alpha = 0.08f)
    }

    Row(
        modifier = Modifier
            .height(28.dp)
            .clip(ScaleResetShape)
            .background(bg)
            .border(1.dp, palette.border, ScaleResetShape)
            .hoverable(interaction)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .reveraPressable(pressedScale = 0.95f, enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.RestartAlt,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

private fun scaleToFraction(scale: Float): Float =
    ((scale - MIN_UI_SCALE) / (MAX_UI_SCALE - MIN_UI_SCALE)).coerceIn(0f, 1f)

private fun snapUiScale(raw: Float): Float {
    val steps = ((raw - MIN_UI_SCALE) / UI_SCALE_STEP).roundToInt()
    return (MIN_UI_SCALE + steps * UI_SCALE_STEP).coerceIn(MIN_UI_SCALE, MAX_UI_SCALE)
}
