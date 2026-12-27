package com.music.spotui.ui.theme

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.myspoti.power.DisplayModeInfo
import app.myspoti.power.DisplayModes
import app.myspoti.power.EnergySettings
import com.music.spotui.data.preferences.DynamicColorPref
import com.music.spotui.extensions.ExtensionLook
import com.music.spotui.video.MusicVideoController

/**
 * Dark palette so Material components (switches, sliders, dialogs, spinners, text fields, menus)
 * stay consistent: accent on black, #121212 background, #1F1F1F/#282828 raised surfaces,
 * #B3B3B3 secondary text, and no tonal tint on elevated surfaces.
 */
private fun spotifyColorScheme(accent: Color, background: Color) = darkColorScheme(
    primary = accent, onPrimary = Color.Black,
    primaryContainer = accent, onPrimaryContainer = Color.Black,
    secondary = Color.White, onSecondary = Color.Black,
    secondaryContainer = Color(0xFF2A2A2A), onSecondaryContainer = Color.White,
    tertiary = accent, onTertiary = Color.Black,
    background = background, onBackground = Color.White,
    surface = background, onSurface = Color.White,
    surfaceVariant = Color(0xFF2A2A2A), onSurfaceVariant = Color(0xFFB3B3B3),
    surfaceTint = Color.Transparent,
    surfaceDim = background, surfaceBright = Color(0xFF2A2A2A),
    surfaceContainerLowest = background, surfaceContainerLow = Color(0xFF181818),
    surfaceContainer = Color(0xFF1F1F1F), surfaceContainerHigh = Color(0xFF282828),
    surfaceContainerHighest = Color(0xFF3E3E3E),
    inverseSurface = Color.White, inverseOnSurface = Color.Black, inversePrimary = accent,
    outline = Color(0xFF727272), outlineVariant = Color(0xFF3E3E3E),
    error = Color(0xFFF3727F), onError = Color.Black, scrim = Color.Black,
)

private class AppliedWindowTheme {
    var chromeSet = false
    var bgArgb = Int.MIN_VALUE
    var refreshCap = Float.NaN
    var preferHighRefresh: Boolean? = null
}

private fun applyWindowTheme(
    view: View,
    applied: AppliedWindowTheme,
    bgArgb: Int,
    refreshCap: Float,
    preferHighRefresh: Boolean,
) {
    val window = (view.context as? Activity)?.window ?: return
    // The screen mode: 120 Hz when asked for (and the phone is not hot), 60 with the saver or the heat.
    // Set only when it changes: each change lays the window out again.
    if (applied.refreshCap != refreshCap || applied.preferHighRefresh != preferHighRefresh) {
        applied.refreshCap = refreshCap
        applied.preferHighRefresh = preferHighRefresh
        val display = view.display
        val modeId = if (display == null) 0 else {
            val m = display.mode
            DisplayModes.pick(
                display.supportedModes.map { DisplayModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) },
                DisplayModeInfo(m.modeId, m.physicalWidth, m.physicalHeight, m.refreshRate),
                refreshCap,
                preferHighRefresh,
            )
        }
        val attrs = window.attributes
        if (attrs.preferredRefreshRate != refreshCap || attrs.preferredDisplayModeId != modeId) {
            window.attributes = attrs.apply { preferredRefreshRate = refreshCap; preferredDisplayModeId = modeId }
        }
    }
    if (!applied.chromeSet) {
        applied.chromeSet = true
        window.statusBarColor = Color.Transparent.toArgb()
        val controller = WindowCompat.getInsetsController(window, view)
        // White icons on the dark palette.
        controller.isAppearanceLightStatusBars = false
        // B19: keep the navigation bar transparent with light icons under the always-dark UI.
        window.navigationBarColor = Color.Transparent.toArgb()
        // Without this Android lays its own translucent scrim on a transparent bar (API 29+),
        // which showed as a differently coloured strip under the full-screen Canvas.
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        controller.isAppearanceLightNavigationBars = false
    }
    // Behind the first frame and under overscroll: the palette's page colour.
    if (applied.bgArgb != bgArgb) {
        applied.bgArgb = bgArgb
        window.setBackgroundDrawable(ColorDrawable(bgArgb))
    }
}

@Composable
fun SpotuiTheme(content: @Composable () -> Unit) {
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val policy = energy.policy
    LaunchedEffect(policy.videoMaxHeight, policy.allowBackgroundLookups) {
        MusicVideoController.onEnergyPolicyChanged()
    }
    // A new wallpaper recreates the activity: its accent is read again (Material You, see DynamicColorPref).
    val configuration = LocalConfiguration.current
    remember(configuration) { DynamicColorPref.refresh() }
    // Dark only, like Spotify: a saved choice from the withdrawn light palette is ignored.
    val accent = AppAccent
    val background = AppBackground
    val visualScheme: ColorScheme = remember(accent, background) { spotifyColorScheme(accent, background) }
    val bgArgb = background.toArgb()
    val refreshCap = policy.displayRefreshCap
    val preferHighRefresh = policy.preferHighRefresh
    val view = LocalView.current
    if (!view.isInEditMode) {
        val applied = remember(view) { AppliedWindowTheme() }
        SideEffect { applyWindowTheme(view, applied, bgArgb, refreshCap, preferHighRefresh) }
    }

    MaterialTheme(colorScheme = visualScheme, typography = Typography) {
        // Bare Text() uses LocalTextStyle, which MaterialTheme does NOT derive
        // from the typography — so provide Montserrat as the global default so
        // every screen picks it up without touching each Text call.
        // An extension's look may make the text a little smaller or larger (ui.styles.text.scale).
        val density = LocalDensity.current
        val scale = ExtensionLook.textScale
        val effectiveDensity = remember(density, scale) {
            if (scale == 1f) density else Density(density.density, density.fontScale * scale)
        }
        CompositionLocalProvider(LocalDensity provides effectiveDensity) {
            val baseTextStyle = LocalTextStyle.current
            val fontFamily = Montserrat
            val textStyle = remember(baseTextStyle, fontFamily) {
                baseTextStyle.copy(fontFamily = fontFamily, letterSpacing = (-0.2).sp)
            }
            ProvideTextStyle(value = textStyle, content = content)
        }
    }
}
