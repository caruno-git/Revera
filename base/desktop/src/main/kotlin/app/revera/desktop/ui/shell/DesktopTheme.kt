/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.shell

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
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
import app.revera.desktop.ui.DesktopUiPalette
import app.revera.desktop.ui.LocalReveraPalette

private val ReveraDefaultAccent = Color(0xFF1DB954)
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

// Luminance 0.179 is the WCAG crossover keeping >= 4.5:1 text contrast on any accent.
internal fun readableInkOn(background: Color): Color =
    if (background.luminance() >= 0.179f) Color(0xFF08080A) else Color.White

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
            val pageColor = Color(0xFF121212)
            DesktopUiPalette(
                outerFrame = Color(0xFF000000),
                page = pageColor,
                pageFill = if (hasWallpaper) Color.Transparent else pageColor,
                sidebar = Color(0xFF121212),
                surface = Color(0xFF181818),
                surfaceRaised = Color(0xFF242424),
                surfaceHover = Color(0xFF2A2A2A),
                border = Color(0xFF282828),
                separator = Color.White.copy(alpha = 0.08f),
                glassFill = Color(0xD81C1C22),
                glassEdge = Color.White.copy(alpha = 0.10f),
                accent = userAccent,
                onAccent = readableInkOn(userAccent),
                textPrimary = Color.White,
                textSecondary = Color(0xFFB3B3B3),
                textMuted = Color(0xFF9A9AA2),
                destructive = Color(0xFFF15E6C),
                warning = Color(0xFFF5A623),
                playerBar = Color(0xFF000000),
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
            textSecondary = Color(0xFFBEBEC7),
            textMuted = Color(0xFF9A9AA5),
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
            // Keep surface tint restrained so text stays above WCAG AA contrast across bright covers.
            val tint = if (settings.liteGpuMode) 0.02f else 0.055f
            val pageColor = lerp(Color(0xFF0A0A0D), effectiveAccent, tint * 0.55f)
            DesktopUiPalette(
                outerFrame = Color.Black,
                page = pageColor,
                pageFill = if (hasWallpaper) Color.Transparent else pageColor,
                sidebar = lerp(Color(0xFF0E0E13), effectiveAccent, tint * 0.45f),
                surface = lerp(Color(0xFF16161C), effectiveAccent, tint * 0.70f),
                surfaceRaised = lerp(Color(0xFF22222A), effectiveAccent, tint * 0.85f),
                surfaceHover = lerp(Color(0xFF2B2B35), effectiveAccent, tint),
                border = Color.White.copy(alpha = 0.11f),
                separator = Color.White.copy(alpha = 0.10f),
                glassFill = Color(0xD824242C),
                glassEdge = Color.White.copy(alpha = 0.13f),
                accent = effectiveAccent,
                onAccent = readableInkOn(effectiveAccent),
                textPrimary = Color.White,
                textSecondary = Color(0xFFC2C2CC),
                textMuted = Color(0xFF9E9EA8),
                destructive = Color(0xFFFF453A),
                warning = Color(0xFFF5A623),
                playerBar = Color(0xFF08080B),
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
    val colorScheme = remember(palette) { buildMaterialColorScheme(palette) }
    val typography = remember(fontFamily, palette) { buildDesktopTypography(fontFamily, palette) }
    val contextMenuRepresentation = remember(palette) {
        DefaultContextMenuRepresentation(
            backgroundColor = if (palette.isImmersive) palette.glassFill else palette.surfaceRaised,
            textColor = palette.textPrimary,
            itemHoverColor = palette.surfaceHover,
            disabledTextColor = palette.textMuted,
        )
    }

    CompositionLocalProvider(
        LocalReveraPalette provides palette,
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
    val ink = readableInkOn(accent)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val corner = minOf(w, h) * 0.26f
        drawRoundRect(
            color = accent,
            topLeft = Offset.Zero,
            size = Size(w, h),
            cornerRadius = CornerRadius(corner, corner),
        )
        val stroke = minOf(w, h) * 0.115f
        val leftX = w * 0.34f
        val topY = h * 0.24f
        val bottomY = h * 0.76f
        val midY = h * 0.52f
        drawLine(
            color = ink,
            start = Offset(leftX, topY),
            end = Offset(leftX, bottomY),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawArc(
            color = ink,
            startAngle = -90f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(leftX - w * 0.04f, topY),
            size = Size(w * 0.36f, midY - topY),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawLine(
            color = ink,
            start = Offset(leftX + w * 0.14f, midY),
            end = Offset(w * 0.68f, bottomY),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
