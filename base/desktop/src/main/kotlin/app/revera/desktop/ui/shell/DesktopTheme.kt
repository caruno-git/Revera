/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.DefaultContextMenuRepresentation
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.sp
import app.revera.desktop.contracts.DesktopFontChoice
import app.revera.desktop.contracts.DesktopSettings
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopStringsLoader
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette
import app.revera.desktop.ui.LocalReveraStrings
import app.revera.desktop.ui.look.DesktopReveraBrandLogo

private val ReveraDefaultAccent = Color(0xFFFF4F7B)
private val ReveraImmersiveDefaultAccent = Color(0xFFFF4F7B)

val LocalReveraTypography = staticCompositionLocalOf { Typography() }

private data class FontWeightResource(
    val resourcePath: String,
    val weight: FontWeight,
)

private val ManropeFontResources = listOf(
    FontWeightResource("fonts/Manrope-Regular.ttf", FontWeight.Normal),
    FontWeightResource("fonts/Manrope-Medium.ttf", FontWeight.Medium),
    FontWeightResource("fonts/Manrope-SemiBold.ttf", FontWeight.SemiBold),
    FontWeightResource("fonts/Manrope-Bold.ttf", FontWeight.Bold),
    FontWeightResource("fonts/Manrope-Bold.ttf", FontWeight.ExtraBold),
)

private val InterFontResources = listOf(
    FontWeightResource("fonts/Inter-Regular.ttf", FontWeight.Normal),
    FontWeightResource("fonts/Inter-Medium.ttf", FontWeight.Medium),
    FontWeightResource("fonts/Inter-SemiBold.ttf", FontWeight.SemiBold),
    FontWeightResource("fonts/Inter-Bold.ttf", FontWeight.Bold),
    FontWeightResource("fonts/Inter-Bold.ttf", FontWeight.ExtraBold),
)

internal object DesktopThemeFonts {
    val manrope: FontFamily by lazy {
        loadStaticFontFamily(
            resources = ManropeFontResources,
            fallbackResource = "fonts/app_sans.ttf",
        )
    }

    val inter: FontFamily by lazy {
        loadStaticFontFamily(
            resources = InterFontResources,
            fallbackResource = "fonts/inter.ttf",
        )
    }

    fun resolve(choice: DesktopFontChoice): FontFamily = when (choice) {
        DesktopFontChoice.MANROPE -> manrope
        DesktopFontChoice.INTER -> inter
        DesktopFontChoice.SYSTEM -> FontFamily.SansSerif
    }

    internal fun hasResource(resourcePath: String): Boolean =
        Thread.currentThread().contextClassLoader?.getResource(resourcePath) != null ||
            DesktopThemeFonts::class.java.classLoader?.getResource(resourcePath) != null

    private fun loadStaticFontFamily(
        resources: List<FontWeightResource>,
        fallbackResource: String,
    ): FontFamily {
        val available = resources.filter { hasResource(it.resourcePath) }
        if (available.isNotEmpty()) {
            return runCatching {
                FontFamily(
                    available.map { spec ->
                        Font(
                            resource = spec.resourcePath,
                            weight = spec.weight,
                        )
                    },
                )
            }.getOrElse { FontFamily.SansSerif }
        }
        if (hasResource(fallbackResource)) {
            return runCatching {
                FontFamily(
                    Font(resource = fallbackResource, weight = FontWeight.Normal),
                    Font(resource = fallbackResource, weight = FontWeight.Medium),
                    Font(resource = fallbackResource, weight = FontWeight.SemiBold),
                    Font(resource = fallbackResource, weight = FontWeight.Bold),
                )
            }.getOrElse { FontFamily.SansSerif }
        }
        return FontFamily.SansSerif
    }
}

fun resolveDesktopFontFamily(choice: DesktopFontChoice): FontFamily = DesktopThemeFonts.resolve(choice)

// Luminance 0.1791 is the WCAG crossover keeping >= 4.5:1 ink contrast on any opaque accent.
internal fun readableInkOn(background: Color): Color =
    if (background.luminance() >= 0.1791f) Color.Black else Color.White

private fun resolveUserAccent(accentArgb: Long): Color {
    val alpha = (accentArgb ushr 24) and 0xFFL
    if (alpha == 0L) {
        return ReveraDefaultAccent
    }
    return Color(accentArgb.toInt())
}

fun buildDesktopPalette(
    settings: DesktopSettings,
    adaptiveAccent: Color? = null,
): DesktopUiPalette {
    val userAccent = resolveUserAccent(settings.accentArgb)
    val hasWallpaper = !settings.wallpaperPath.isNullOrBlank() && settings.themeMode != DesktopThemeMode.AMOLED
    return when (settings.themeMode) {
        DesktopThemeMode.DARK -> {
            // Classic Spotify Desktop visual language: pure #000000 shell frame with #121212 rounded panel cards.
            val pageColor = Color(0xFF121212)
            DesktopUiPalette(
                outerFrame = Color.Black,
                page = pageColor,
                pageFill = if (hasWallpaper) Color.Transparent else pageColor,
                sidebar = Color(0xFF121212),
                surface = Color(0xFF181818),
                surfaceRaised = Color(0xFF242424),
                surfaceHover = Color(0xFF2A2A2A),
                border = Color.White.copy(alpha = 0.09f),
                separator = Color.White.copy(alpha = 0.08f),
                glassFill = Color(0xE0181818),
                glassEdge = Color.White.copy(alpha = 0.12f),
                accent = userAccent,
                onAccent = readableInkOn(userAccent),
                textPrimary = Color.White,
                textSecondary = Color(0xFFD4D4DC),
                textMuted = Color(0xFFB3B3BC),
                destructive = Color(0xFFF15E6C),
                warning = Color(0xFFF5A623),
                playerBar = Color.Black,
                isAmoled = false,
                isImmersive = false,
                liteGpuMode = settings.liteGpuMode,
                hasWallpaper = hasWallpaper,
            )
        }

        DesktopThemeMode.AMOLED -> DesktopUiPalette(
            outerFrame = Color.Black,
            page = Color.Black,
            pageFill = Color.Black,
            sidebar = Color(0xFF050506),
            surface = Color(0xFF0E0E10),
            surfaceRaised = Color(0xFF18181C),
            surfaceHover = Color(0xFF222228),
            border = Color(0xFF22222A),
            separator = Color.White.copy(alpha = 0.08f),
            glassFill = Color(0xE0101014),
            glassEdge = Color.White.copy(alpha = 0.10f),
            accent = userAccent,
            onAccent = readableInkOn(userAccent),
            textPrimary = Color.White,
            textSecondary = Color(0xFFD2D2DE),
            textMuted = Color(0xFFB4B4C2),
            destructive = Color(0xFFFF5C6C),
            warning = Color(0xFFF5A623),
            playerBar = Color.Black,
            isAmoled = true,
            isImmersive = false,
            liteGpuMode = settings.liteGpuMode,
            hasWallpaper = false,
        )

        DesktopThemeMode.IMMERSIVE -> {
            val effectiveAccent = adaptiveAccent ?: if (userAccent == ReveraDefaultAccent) {
                ReveraImmersiveDefaultAccent
            } else {
                userAccent
            }
            // Authentic Revera Immersive: pure black canvas with refractive Liquid Glass floating chrome.
            DesktopUiPalette(
                outerFrame = Color.Black,
                page = Color.Black,
                // Transparent page lets the ambient artwork glow sit behind content and glass chrome.
                pageFill = Color.Transparent,
                sidebar = Color(0xFF0A0A0E),
                surface = Color(0xFF15151A),
                surfaceRaised = Color(0xFF1D1D23),
                surfaceHover = Color(0xFF27272F),
                border = Color.White.copy(alpha = 0.10f),
                separator = Color.White.copy(alpha = 0.08f),
                glassFill = Color(0x9916161C),
                glassEdge = Color.White.copy(alpha = 0.16f),
                accent = effectiveAccent,
                onAccent = readableInkOn(effectiveAccent),
                textPrimary = Color.White,
                textSecondary = Color(0xFFD2D2DE),
                textMuted = Color(0xFFB4B4C2),
                destructive = Color(0xFFFF453A),
                warning = Color(0xFFF5A623),
                playerBar = Color(0xFF0B0B0F),
                isAmoled = false,
                isImmersive = true,
                liteGpuMode = settings.liteGpuMode,
                hasWallpaper = hasWallpaper,
            )
        }
    }
}

private fun buildMaterialColorScheme(palette: DesktopUiPalette): ColorScheme = darkColorScheme(
    primary = palette.accent,
    onPrimary = palette.onAccent,
    primaryContainer = palette.surfaceRaised,
    onPrimaryContainer = palette.textPrimary,
    secondary = palette.textPrimary,
    onSecondary = palette.page,
    secondaryContainer = palette.surfaceRaised,
    onSecondaryContainer = palette.textPrimary,
    tertiary = palette.accent,
    onTertiary = palette.onAccent,
    background = palette.page,
    onBackground = palette.textPrimary,
    surface = palette.surface,
    onSurface = palette.textPrimary,
    surfaceVariant = palette.surfaceRaised,
    onSurfaceVariant = palette.textSecondary,
    surfaceTint = Color.Transparent,
    surfaceDim = palette.sidebar,
    surfaceBright = palette.surfaceHover,
    surfaceContainerLowest = palette.sidebar,
    surfaceContainerLow = palette.page,
    surfaceContainer = palette.surface,
    surfaceContainerHigh = palette.surfaceRaised,
    surfaceContainerHighest = palette.surfaceHover,
    inverseSurface = palette.textPrimary,
    inverseOnSurface = palette.page,
    inversePrimary = palette.accent,
    outline = palette.border,
    outlineVariant = palette.separator,
    error = palette.destructive,
    onError = Color.White,
    scrim = Color.Black,
)

fun buildDesktopTypography(
    fontFamily: FontFamily,
    palette: DesktopUiPalette,
): Typography = Typography(
    displaySmall = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.6).sp,
        color = palette.textPrimary,
    ),
    headlineMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp,
        color = palette.textPrimary,
    ),
    headlineSmall = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
        color = palette.textPrimary,
    ),
    titleLarge = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        color = palette.textPrimary,
    ),
    titleMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = palette.textPrimary,
    ),
    titleSmall = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = palette.textPrimary,
    ),
    bodyLarge = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = palette.textPrimary,
    ),
    bodyMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = palette.textPrimary,
    ),
    bodySmall = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = palette.textSecondary,
    ),
    labelLarge = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = palette.textPrimary,
    ),
    labelMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = palette.textSecondary,
    ),
    labelSmall = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
        color = palette.textMuted,
    ),
)

@Composable
fun ReveraDesktopTheme(
    settings: DesktopSettings,
    adaptiveAccent: Color? = null,
    content: @Composable () -> Unit,
) {
    val palette = remember(
        settings.themeMode,
        settings.accentArgb,
        settings.liteGpuMode,
        settings.wallpaperPath,
        adaptiveAccent,
    ) {
        buildDesktopPalette(settings, adaptiveAccent)
    }
    val fontFamily = remember(settings.fontChoice) {
        resolveDesktopFontFamily(settings.fontChoice)
    }
    val strings = remember(settings.language) {
        DesktopStringsLoader.resolve(settings.language)
    }
    val colorScheme = remember(palette) { buildMaterialColorScheme(palette) }
    val typography = remember(fontFamily, palette) { buildDesktopTypography(fontFamily, palette) }
    val contextMenuRepresentation = remember(palette) {
        DefaultContextMenuRepresentation(
            backgroundColor = if (palette.isImmersive) palette.glassFill.copy(alpha = 0.92f) else palette.surfaceRaised,
            textColor = palette.textPrimary,
            itemHoverColor = palette.surfaceHover,
            disabledTextColor = palette.textMuted,
        )
    }

    CompositionLocalProvider(
        LocalReveraPalette provides palette,
        LocalReveraStrings provides strings,
        LocalReveraTypography provides typography,
        LocalContextMenuRepresentation provides contextMenuRepresentation,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
        ) {
            val baseStyle = LocalTextStyle.current
            val resolvedStyle = remember(baseStyle, fontFamily, palette.textPrimary) {
                baseStyle.copy(
                    fontFamily = fontFamily,
                    color = palette.textPrimary,
                )
            }
            ProvideTextStyle(value = resolvedStyle, content = content)
        }
    }
}

@Composable
internal fun ReveraBrandMark(
    accent: Color,
    modifier: Modifier = Modifier,
) {
    DesktopReveraBrandLogo(
        accent = accent,
        modifier = modifier,
    )
}
