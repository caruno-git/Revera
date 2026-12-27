package com.music.spotui.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.myspoti.extensions.UiStyle
import app.myspoti.power.EnergySettings
import com.music.spotui.data.api.SupportReminder
import com.music.spotui.data.preferences.DynamicColorPref
import com.music.spotui.data.preferences.WallpaperPref
import com.music.spotui.extensions.ExtensionLook

/** The page: black with the AMOLED setting (an extension's look never undoes it), else a look's background or #121212. */
val AppBackground: Color get() =
    if (EnergySettings.oledBlack) Color.Black
    else ExtensionLook.color(UiStyle.BACKGROUND) ?: Color(0xFF121212)
/** What a page paints behind itself: [AppBackground], or transparent while wallpaper is active. */
val PageFill: Color get() = if (WallpaperPref.active) Color.Transparent else AppBackground
/** Far end of a header's fade into the page: [AppBackground], or transparent while wallpaper is active. */
val PageFade: Color get() = if (WallpaperPref.active) AppBackground.copy(alpha = 0f) else AppBackground
val GridBackground: Color get() = ExtensionLook.color(UiStyle.SURFACE) ?: tone(0xFF2A2A2A)
/** The accent (Spotify green, the colour chosen in the settings, the wallpaper's, or an extension's look). */
val AppPalette: Color get() = AppAccent
val AppAccent: Color get() =
    ExtensionLook.color(UiStyle.ACCENT) ?: DynamicColorPref.accent() ?: SupportReminder.accentColor

/** Primary text and icons. */
val AppText: Color get() = ExtensionLook.themeColor("text") ?: Color.White
/** Secondary text and icons. */
val AppMuted: Color get() = ExtensionLook.themeColor("muted") ?: Color(0xFFB3B3B3)
/** Destructive actions (delete, leave, block) and failures shown as text. */
val AppDestructive = Color(0xFFF15E6C)
/** What a tint is mixed with to make a header. */
val AppShade: Color = Color.Black

/** One of the palette's raised greys (#181818 ... #3E3E3E): "a bit raised from the page". */
fun tone(argb: Long): Color = Color(argb)

/** The cover's colour as a page header: darkened toward black, so the title stays readable. */
fun headerTint(tint: Color, amount: Float): Color = lerp(tint, Color.Black, amount)
