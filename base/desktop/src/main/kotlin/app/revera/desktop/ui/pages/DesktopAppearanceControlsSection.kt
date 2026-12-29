/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.ViewSidebar
import androidx.compose.material.icons.rounded.AcUnit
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
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.WebAsset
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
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
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.ReveraStandardEasing
import app.revera.desktop.ui.rememberDesktopFileImage
import app.revera.desktop.ui.shell.DesktopTabularNumsFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_UI_SCALE = 0.75f
private const val MAX_UI_SCALE = 1.50f
private const val UI_SCALE_STEP = 0.05f
private const val DEFAULT_UI_SCALE = 1.00f
private const val MIN_WALLPAPER_DIM = 20
private const val MAX_WALLPAPER_DIM = 92
private const val MAX_WALLPAPER_BLUR_DP = 24
private val WallpaperThumbShape = RoundedCornerShape(8.dp)

@Composable
internal fun AppearanceLanguageAndScaleRows(
    settings: DesktopSettings,
    services: DesktopAppServices,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()

    val resolvedSystemNative = remember {
        DesktopAppLanguage.nativeName(DesktopAppLanguage.matchSystemLocale(Locale.getDefault()))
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
        iconTint = palette.textSecondary,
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
        iconTint = palette.textSecondary,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "$scalePercent%",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(fontFeatureSettings = DesktopTabularNumsFeature),
                modifier = Modifier.widthIn(min = 44.dp),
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
                inactiveColor = palette.surfaceHover,
                modifier = Modifier.weight(1f),
            )
            SettingsActionButton(
                label = "${strings.t("settings.scale_reset")} (100%)",
                icon = Icons.Rounded.RestartAlt,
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
    val palette = LocalReveraPalette.current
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
        iconTint = palette.textSecondary,
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (wallpaperBitmap != null) {
                Image(
                    bitmap = wallpaperBitmap,
                    contentDescription = strings.t("settings.wallpaper_title"),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.align(Alignment.CenterVertically).size(52.dp, 34.dp).clip(WallpaperThumbShape),
                )
            }
            SettingsActionButton(
                label = if (hasWallpaper) strings.t("settings.wallpaper_change") else strings.t("settings.wallpaper_pick"),
                icon = Icons.Rounded.Image,
                onClick = {
                    scope.launch {
                        val chosen = withContext(Dispatchers.IO) {
                            services.os.pickFile(strings.t("settings.wallpaper_title"), listOf("png", "jpg", "jpeg", "webp"))
                        }
                        if (chosen != null) {
                            services.settings.update { it.copy(wallpaperPath = chosen.absolutePath) }
                            navigator.showStatus(chosen.name)
                        }
                    }
                },
            )
            if (hasWallpaper) {
                SettingsActionButton(
                    label = strings.t("settings.wallpaper_clear"),
                    icon = Icons.Rounded.Close,
                    onClick = {
                        scope.launch {
                            services.settings.update { it.copy(wallpaperPath = null) }
                            navigator.showStatus(strings.t("settings.wallpaper_none"))
                        }
                    },
                )
            }
        }
    }

    AnimatedVisibility(
        visible = hasWallpaper,
        enter = if (palette.liteGpuMode) {
            EnterTransition.None
        } else {
            expandVertically(tween(170, easing = ReveraEaseOut)) + fadeIn(tween(140, easing = ReveraEaseOut))
        },
        exit = if (palette.liteGpuMode) {
            ExitTransition.None
        } else {
            shrinkVertically(tween(130, easing = ReveraStandardEasing)) + fadeOut(tween(100, easing = ReveraStandardEasing))
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsRowDivider()
            SettingsSliderRow(
                title = strings.t("settings.wallpaper_dim"),
                valueLabel = "$dimPercentPreview%",
                value = dimFraction,
                onValueChange = { dimFraction = it },
                onValueChangeFinished = {
                    val target = (MIN_WALLPAPER_DIM + dimFraction * (MAX_WALLPAPER_DIM - MIN_WALLPAPER_DIM)).roundToInt()
                    scope.launch { services.settings.update { it.copy(wallpaperDimPercent = target) } }
                },
            )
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
internal fun AppearanceDisplayToggleRows(
    settings: DesktopSettings,
    services: DesktopAppServices,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val iconTint = palette.textSecondary

    SettingsToggleRow(
        title = strings.t("settings.canvas_title"),
        description = strings.t("settings.canvas_desc"),
        checked = settings.showCanvasVideos,
        onCheckedChange = { enabled ->
            scope.launch { services.settings.update { it.copy(showCanvasVideos = enabled) } }
        },
        icon = Icons.Rounded.SlowMotionVideo,
        iconTint = iconTint,
    )
    SettingsRowDivider()
    SettingsToggleRow(
        title = if (strings.isRussian) "\u0417\u0438\u043C\u043D\u0438\u0439 \u0441\u043D\u0435\u0433\u043E\u043F\u0430\u0434" else "Winter Snowfall",
        description = if (strings.isRussian) {
            "\u041C\u044F\u0433\u043A\u0438\u0435 \u0441\u043D\u0435\u0436\u0438\u043D\u043A\u0438 \u043D\u0430 \u043F\u0430\u043D\u0435\u043B\u044F\u0445 \u0438 \u044D\u043B\u0435\u043C\u0435\u043D\u0442\u0430\u0445 \u043E\u043A\u043D\u0430."
        } else {
            "Render gentle falling snow particles across window chrome."
        },
        checked = settings.snowfallEnabled,
        onCheckedChange = { enabled ->
            scope.launch { services.settings.update { it.copy(snowfallEnabled = enabled) } }
        },
        icon = Icons.Rounded.AcUnit,
        iconTint = iconTint,
    )
}

@Composable
internal fun AppearanceInterfaceControlsSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
    forceExpandControls: Boolean = false,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val iconTint = palette.textSecondary

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(modifier = Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = strings.t("settings.controls_group"),
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = strings.t("settings.controls_desc"),
                color = palette.textMuted,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }

        SettingsAdvancedAccordion(
            title = if (strings.isRussian) "\u0412\u0435\u0440\u0445\u043D\u044F\u044F \u043F\u0430\u043D\u0435\u043B\u044C" else "Top Bar",
            subtitle = if (strings.isRussian) "\u041D\u043E\u0432\u0438\u043D\u043A\u0438 \u0438 \u0430\u043A\u0442\u0438\u0432\u043D\u043E\u0441\u0442\u044C \u0434\u0440\u0443\u0437\u0435\u0439" else "Updates and friend activity buttons",
            forceExpand = forceExpandControls,
            icon = Icons.Rounded.WebAsset,
        ) {
            SettingsToggleRow(
                title = strings.t("settings.ctrl_topbar_updates"),
                description = strings.t("settings.ctrl_topbar_updates_desc"),
                checked = settings.showTopBarUpdates,
                onCheckedChange = { enabled ->
                    scope.launch { services.settings.update { it.copy(showTopBarUpdates = enabled) } }
                },
                icon = Icons.Rounded.Notifications,
                iconTint = iconTint,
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
                iconTint = iconTint,
            )
        }

        SettingsAdvancedAccordion(
            title = if (strings.isRussian) "\u0411\u043E\u043A\u043E\u0432\u0430\u044F \u043F\u0430\u043D\u0435\u043B\u044C" else "Sidebar",
            subtitle = if (strings.isRussian) "\u041D\u043E\u0432\u0438\u043D\u043A\u0438, \u0440\u0430\u0434\u0438\u043E, \u043D\u0435\u0434\u0430\u0432\u043D\u0438\u0435 \u0438 \u0438\u0442\u043E\u0433\u0438" else "What's New, Live Radio, Recents, and Recap shortcuts",
            forceExpand = forceExpandControls,
            icon = Icons.AutoMirrored.Rounded.ViewSidebar,
        ) {
            SettingsToggleRow(
                title = strings.t("settings.ctrl_sidebar_whats_new"),
                description = strings.t("settings.ctrl_sidebar_whats_new_desc"),
                checked = settings.showSidebarWhatsNew,
                onCheckedChange = { enabled ->
                    scope.launch { services.settings.update { it.copy(showSidebarWhatsNew = enabled) } }
                },
                icon = Icons.Rounded.NewReleases,
                iconTint = iconTint,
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
                iconTint = iconTint,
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
                iconTint = iconTint,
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
                iconTint = iconTint,
            )
        }

        SettingsAdvancedAccordion(
            title = if (strings.isRussian) "\u041F\u0430\u043D\u0435\u043B\u044C \u043F\u043B\u0435\u0435\u0440\u0430" else "Player Bar",
            subtitle = if (strings.isRussian) "\u0421\u0435\u0439\u0447\u0430\u0441 \u0438\u0433\u0440\u0430\u0435\u0442, \u0442\u0435\u043A\u0441\u0442, \u043E\u0447\u0435\u0440\u0435\u0434\u044C, \u0437\u0432\u0443\u043A \u0438 \u0443\u0441\u0442\u0440\u043E\u0439\u0441\u0442\u0432\u0430" else "Now Playing, Lyrics, Queue, Equalizer, and Devices",
            forceExpand = forceExpandControls,
            icon = Icons.Rounded.PlayCircle,
        ) {
            SettingsToggleRow(
                title = strings.t("settings.ctrl_player_now_playing"),
                description = strings.t("settings.ctrl_player_now_playing_desc"),
                checked = settings.showPlayerNowPlayingButton,
                onCheckedChange = { enabled ->
                    scope.launch { services.settings.update { it.copy(showPlayerNowPlayingButton = enabled) } }
                },
                icon = Icons.Rounded.PictureInPictureAlt,
                iconTint = iconTint,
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
                iconTint = iconTint,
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
                iconTint = iconTint,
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
                iconTint = iconTint,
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
                iconTint = iconTint,
            )
        }
    }
}

@Composable
internal fun AppearanceHomeFeedSection(
    settings: DesktopSettings,
    services: DesktopAppServices,
) {
    val palette = LocalReveraPalette.current
    val strings = LocalReveraStrings.current
    val scope = rememberCoroutineScope()
    val iconTint = palette.textSecondary

    SettingsGroup(title = strings.t("settings.feed_group")) {
        SettingsToggleRow(
            title = strings.t("settings.hide_podcasts"),
            description = strings.t("settings.hide_podcasts_desc"),
            checked = settings.hidePodcasts,
            onCheckedChange = { enabled ->
                scope.launch { services.settings.update { it.copy(hidePodcasts = enabled) } }
            },
            icon = Icons.Rounded.Podcasts,
            iconTint = iconTint,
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
            iconTint = iconTint,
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
            iconTint = iconTint,
        )
    }
}

private fun scaleToFraction(scale: Float): Float =
    ((scale - MIN_UI_SCALE) / (MAX_UI_SCALE - MIN_UI_SCALE)).coerceIn(0f, 1f)

private fun snapUiScale(raw: Float): Float {
    val steps = ((raw - MIN_UI_SCALE) / UI_SCALE_STEP).roundToInt()
    return (MIN_UI_SCALE + steps * UI_SCALE_STEP).coerceIn(MIN_UI_SCALE, MAX_UI_SCALE)
}
