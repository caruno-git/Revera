package com.music.spotui.ui.immersive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import app.myspoti.extensions.UiStyle
import app.myspoti.power.EnergySettings
import com.music.spotui.data.api.SupportReminder
import com.music.spotui.data.preferences.WallpaperPref
import com.music.spotui.extensions.ExtensionLook
import com.music.spotui.ui.look.ImmersiveDisplay
import com.music.spotui.ui.look.ImmersiveSans

/*
 * The Immersive look's tokens, shared by every Immersive screen so they read as one app:
 * a black page, Inter, large bold titles, rounded covers, translucent "glass" bars and an
 * accent taken from the playing cover where there is one.
 */
object Immersive {
    private val DefaultRaised = Color(0xFF1C1C1E)
    private val DefaultAccent = Color(0xFFFF4F7B)

    // Colours.
    /** Black, or an extension's look background (unless the AMOLED setting is on). */
    val Page: Color get() = if (EnergySettings.oledBlack) Color.Black
        else ExtensionLook.color(UiStyle.BACKGROUND) ?: Color.Black

    /** What a page paints behind itself: [Page], or nothing while the wallpaper shows (see WallpaperPref). For a whole page's background only. */
    val PageFill: Color get() = if (WallpaperPref.active) Color.Transparent else Page

    /** The far end of a header's fade into the page: [Page], or the same colour with no alpha while the wallpaper shows. */
    val PageFade: Color get() = if (WallpaperPref.active) Page.copy(alpha = 0f) else Page

    val Raised: Color get() = ExtensionLook.color(UiStyle.SURFACE) ?: DefaultRaised
    val Separator = Color.White.copy(alpha = 0.10f)

    // A theme's text and muted colours (Settings > Themes), else the app's white at three strengths.
    val Text: Color get() = ExtensionLook.themeColor("text") ?: Color.White
    val TextSecondary: Color get() = ExtensionLook.themeColor("muted") ?: Color.White.copy(alpha = 0.60f)
    val TextTertiary: Color get() = ExtensionLook.themeColor("muted")?.copy(alpha = 0.65f) ?: Color.White.copy(alpha = 0.38f)

    var trackAccent by mutableStateOf<Color?>(null)

    fun accentFromPalette(colors: List<Color>): Color? {
        val best = colors
            .filter { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) >= 0.06f }
            .maxByOrNull { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) }
            ?: return null
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(best.toArgb(), hsl)
        hsl[1] = (hsl[1] * 1.4f).coerceIn(0.62f, 0.92f)
        hsl[2] = hsl[2].coerceIn(0.58f, 0.70f)
        return Color(ColorUtils.HSLToColor(hsl))
    }

    val Accent: Color get() = ExtensionLook.color(UiStyle.ACCENT)
        ?: SupportReminder.run { if (immersiveAccentChosen) immersiveAccent.color else (trackAccent ?: DefaultAccent) }

    val GlassFill = Color(0xFF2C2C34).copy(alpha = 0.88f)
    val GlassEdge = Color.White.copy(alpha = 0.12f)

    /** The red of a destructive swipe, menu entry or confirmation (Leave, Remove, an error). */
    val Destructive = Color(0xFFFF453A)

    // Shapes.
    val CoverSmall: Shape = RoundedCornerShape(6.dp)
    val CoverMedium: Shape = RoundedCornerShape(10.dp)
    val CoverLarge: Shape = RoundedCornerShape(14.dp)
    val Card = RoundedCornerShape(14.dp)
    val Button: Shape = RoundedCornerShape(14.dp)

    // Type (Inter, or the phone's system font when chosen in the settings: AppFontPref).
    private class Type(
        val sans: FontFamily,
        val display: FontFamily,
        val text: Color,
        val secondary: Color,
    ) {
        private val base = TextStyle(fontFamily = sans, color = text)
        private val shown = TextStyle(fontFamily = display, color = text)
        val largeTitle = shown.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold)
        val title = shown.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
        val headline = shown.copy(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold)
        val body = base.copy(fontSize = 16.sp, lineHeight = 21.sp)
        val bodyStrong = body.copy(fontWeight = FontWeight.SemiBold)
        val subhead = base.copy(fontSize = 14.sp, lineHeight = 19.sp, color = secondary)
        val caption = base.copy(fontSize = 12.sp, lineHeight = 16.sp, color = secondary)
        val lyric = shown.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
    }

    // Rebuilt only when the active font or theme text colours change. Reading the font and colours
    // reads their Compose state, so any screen drawn with these styles redraws when they change.
    @Volatile private var type: Type? = null
    private fun type(): Type {
        val sans = ImmersiveSans
        val display = ImmersiveDisplay
        val text = Text
        val secondary = TextSecondary
        return type?.takeIf {
            it.sans === sans && it.display === display && it.text == text && it.secondary == secondary
        } ?: Type(sans, display, text, secondary).also { type = it }
    }

    val LargeTitle: TextStyle get() = type().largeTitle
    val Title: TextStyle get() = type().title
    val Headline: TextStyle get() = type().headline
    val Body: TextStyle get() = type().body
    val BodyStrong: TextStyle get() = type().bodyStrong
    val Subhead: TextStyle get() = type().subhead
    val Caption: TextStyle get() = type().caption
    val Lyric: TextStyle get() = type().lyric

    // Spacing.
    val Gutter = 20.dp
    val RowHeight = 60.dp

    /** Room the floating tab bar and mini player take at the bottom of every page. */
    val BottomChrome = 170.dp
}

/** A translucent bar or capsule (tab bar, mini player, menus). */
fun Modifier.glass(shape: Shape = CircleShape): Modifier =
    this.background(Immersive.GlassFill, shape).border(1.dp, Immersive.GlassEdge, shape)
