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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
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
private const val BUNDLED_MANROPE_RESOURCE = "fonts/app_sans.ttf"
private const val BUNDLED_INTER_RESOURCE = "fonts/inter.ttf"
private val VariableFontWeights = listOf(400, 500, 600, 700, 800)

private object DesktopThemeFonts {
    val manrope: FontFamily by lazy {
        loadVariableFontFamily(
            resourcePath = BUNDLED_MANROPE_RESOURCE,
            opticalSize = null,
        )
    }

    val inter: FontFamily by lazy {
        loadVariableFontFamily(
            resourcePath = BUNDLED_INTER_RESOURCE,
            opticalSize = 14f,
        )
    }

    // Both bundled typefaces are variable fonts; setting the wght axis avoids default hairline 200 rendering.
    private fun loadVariableFontFamily(
        resourcePath: String,
        opticalSize: Float?,
    ): FontFamily {
        val resourcePresent =
            Thread.currentThread().contextClassLoader?.getResource(resourcePath) != null ||
                DesktopThemeFonts::class.java.classLoader?.getResource(resourcePath) != null
        if (!resourcePresent) {
            return FontFamily.SansSerif
        }
        return runCatching {
            val fonts = VariableFontWeights.map { weight ->
                val settings = if (opticalSize != null) {
                    FontVariation.Settings(
                        FontVariation.weight(weight),
                        FontVariation.Setting("opsz", opticalSize),
                    )
                } else {
                    FontVariation.Settings(FontVariation.weight(weight))
                }
                Font(
                    resource = resourcePath,
                    weight = FontWeight(weight),
                    variationSettings = settings,
                )
            }
            FontFamily(fonts)
        }.getOrElse { FontFamily.SansSerif }
    }
}

private fun resolveDesktopFontFamily(settings: DesktopSettings): FontFamily =
    when (settings.fontChoice) {
        DesktopFontChoice.SYSTEM -> FontFamily.SansSerif
        DesktopFontChoice.INTER -> DesktopThemeFonts.inter
        DesktopFontChoice.MANROPE -> if (settings.themeMode == DesktopThemeMode.IMMERSIVE) {
            DesktopThemeFonts.inter
        } else {
            DesktopThemeFonts.manrope
        }
    }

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
            val pageColor = Color(0xFF14141A)
            DesktopUiPalette(
                outerFrame = Color(0xFF0E0E13),
                page = pageColor,
                pageFill = if (hasWallpaper) Color.Transparent else pageColor,
                sidebar = Color(0xFF0E0E14),
                surface = Color(0xFF1C1C24),
                surfaceRaised = Color(0xFF252530),
                surfaceHover = Color(0xFF2F2F3D),
                border = Color.White.copy(alpha = 0.10f),
                separator = Color.White.copy(alpha = 0.09f),
                glassFill = Color(0xE0181822),
                glassEdge = Color.White.copy(alpha = 0.14f),
                accent = userAccent,
                onAccent = readableInkOn(userAccent),
                textPrimary = Color.White,
                textSecondary = Color(0xFFD5D5E2),
                textMuted = Color(0xFFB8B8C8),
                destructive = Color(0xFFF15E6C),
                warning = Color(0xFFF5A623),
                playerBar = Color(0xFF101016),
                isAmoled = false,
                isImmersive = false,
                liteGpuMode = false,
                hasWallpaper = hasWallpaper,
            )
        }

        DesktopThemeMode.AMOLED -> DesktopUiPalette(
            outerFrame = Color.Black,
            page = Color.Black,
            pageFill = Color.Black,
            sidebar = Color.Black,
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
            liteGpuMode = false,
            hasWallpaper = false,
        )

        DesktopThemeMode.IMMERSIVE -> {
            val effectiveAccent = adaptiveAccent ?: if (userAccent == ReveraDefaultAccent) {
                ReveraImmersiveDefaultAccent
            } else {
                userAccent
            }
            // Authentic Revera Immersive uses a pure black page ground; glass is reserved for floating chrome.
            DesktopUiPalette(
                outerFrame = Color.Black,
                page = Color.Black,
                pageFill = if (hasWallpaper) Color.Transparent else Color.Black,
                sidebar = Color(0xFF070709),
                surface = Color(0xFF15151A),
                surfaceRaised = Color(0xFF1D1D23),
                surfaceHover = Color(0xFF27272F),
                border = Color.White.copy(alpha = 0.10f),
                separator = Color.White.copy(alpha = 0.08f),
                glassFill = Color(0x9E121218),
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
                liteGpuMode = false,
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

private fun buildDesktopTypography(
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
    val fontFamily = remember(settings.fontChoice, settings.themeMode) {
        resolveDesktopFontFamily(settings)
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
