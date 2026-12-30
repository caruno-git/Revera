/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import app.revera.desktop.contracts.DesktopAppServices
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.look.DesktopLayerBackdrop
import app.revera.desktop.ui.look.DesktopMeshGradient
import app.revera.desktop.ui.look.ReveraEaseOut
import app.revera.desktop.ui.look.desktopBackdropSource
import app.revera.desktop.ui.look.reveraLiquidGlass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

private val ImmersiveDrawerShape = RoundedCornerShape(16.dp)
private val DrawerHairlineColor = Color.White.copy(alpha = 0.12f)
private const val KEYBOARD_SEEK_STEP_MS = 5_000L
private const val KEYBOARD_VOLUME_STEP = 0.05f

private data class FullscreenScrimProfile(
    val meshScrimAlpha: Float,
    val extraVeilAlpha: Float,
)

private fun resolveFullscreenScrim(meshColors: List<Color>): FullscreenScrimProfile {
    if (meshColors.isEmpty()) return FullscreenScrimProfile(meshScrimAlpha = 0.46f, extraVeilAlpha = 0f)
    val maxLuma = meshColors.maxOf { it.luminance() }
    val maxChannel = meshColors.maxOf { maxOf(it.red, it.green, it.blue) }
    val maxChroma = meshColors.maxOf { color ->
        maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)
    }
    // Clamp bright or intense monochrome covers (such as #E50000) so text stays >= 4.5:1.
    val brightBoost = ((maxLuma - 0.24f) / 0.46f).coerceIn(0f, 1f)
    val intenseChromaBoost = if (maxChannel > 0.68f && maxChroma > 0.45f) {
        ((maxChannel - 0.68f) / 0.24f).coerceIn(0f, 1f) * 0.85f
    } else {
        0f
    }
    val intensity = maxOf(brightBoost, intenseChromaBoost)
    return FullscreenScrimProfile(
        meshScrimAlpha = 0.46f + intensity * 0.16f,
        extraVeilAlpha = intensity * 0.20f,
    )
}

internal fun formatImmersiveContextLabel(
    track: DesktopAudioTrack?,
    nowPlayingLabel: String,
): String {
    if (track == null) return nowPlayingLabel
    if (track.isLive) return "LIVE"
    return track.album.trim()
        .takeIf { it.isNotEmpty() && !it.equals(track.title, ignoreCase = true) }
        ?: nowPlayingLabel
}

internal fun isImmersiveLosslessTrack(
    track: DesktopAudioTrack?,
    statsCodec: String,
    statsBitDepth: Int,
): Boolean {
    if (track == null || track.isLive) return false
    val codec = statsCodec.trim().ifBlank { track.codec.orEmpty().trim() }.uppercase(Locale.ROOT)
    val bitDepth = statsBitDepth.takeIf { it > 16 } ?: track.bitDepth?.takeIf { it > 16 }
    return bitDepth != null ||
        codec.contains("FLAC") ||
        codec.contains("ALAC") ||
        codec.contains("WAV") ||
        codec.contains("PCM")
}

@Composable
internal fun ImmersiveBackdropAtmosphere(
    backdrop: DesktopLayerBackdrop,
    meshColors: List<Color>,
    coverBitmap: ImageBitmap?,
    trackKey: String?,
    liteGpu: Boolean,
    modifier: Modifier = Modifier,
) {
    val scrimProfile = remember(meshColors) { resolveFullscreenScrim(meshColors) }
    val backdropMod = if (liteGpu) {
        modifier.fillMaxSize().background(Color.Black)
    } else {
        modifier.fillMaxSize().desktopBackdropSource(backdrop, Color.Black)
    }
    Box(modifier = backdropMod) {
        DesktopMeshGradient(
            colors = meshColors,
            artwork = coverBitmap,
            modifier = Modifier.fillMaxSize(),
            trackKey = trackKey,
            liteGpuMode = liteGpu,
            continuous = false,
            blurRadius = 74.dp,
            scrimAlpha = scrimProfile.meshScrimAlpha,
        )
        Canvas(modifier = Modifier.fillMaxSize()) {
            val edgeRadius = size.maxDimension * 0.76f
            if (edgeRadius > 0f) {
                drawRect(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.58f to Color.Black.copy(alpha = 0.10f),
                            1.0f to Color.Black.copy(alpha = 0.36f),
                        ),
                        center = Offset(size.width * 0.48f, size.height * 0.46f),
                        radius = edgeRadius,
                    ),
                )
            }
            if (scrimProfile.extraVeilAlpha > 0f) {
                drawRect(color = Color.Black.copy(alpha = scrimProfile.extraVeilAlpha))
            }
        }
    }
}

internal class DesktopKeyboardSeekAccumulator(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val windowMs: Long = 600L,
) {
    private var lastTrackId: String? = null
    private var lastTargetMs: Long = -1L
    private var lastSeekAtMs: Long = 0L

    fun nextTargetMs(
        trackId: String?,
        currentPositionMs: Long,
        durationMs: Long,
        deltaMs: Long,
    ): Long {
        val now = clockMs()
        val base = if (
            trackId != null &&
            trackId == lastTrackId &&
            lastTargetMs >= 0L &&
            (now - lastSeekAtMs) <= windowMs
        ) {
            lastTargetMs
        } else {
            currentPositionMs
        }
        val target = (base + deltaMs).coerceIn(0L, durationMs.coerceAtLeast(0L))
        lastTrackId = trackId
        lastTargetMs = target
        lastSeekAtMs = now
        return target
    }
}

internal fun Modifier.immersiveKeyboardShortcuts(
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    scope: CoroutineScope,
    onToggleView: (ImmersiveRightView) -> Unit,
    seekAccumulator: DesktopKeyboardSeekAccumulator = DesktopKeyboardSeekAccumulator(),
): Modifier {
    fun isModalBlocking(): Boolean =
        navigator.createPlaylistDialogOpen.value ||
            navigator.addToPlaylistTrack.value != null ||
            navigator.trackCreditsTarget.value != null

    fun adjustVolume(delta: Float) {
        scope.launch {
            val cur = services.playback.playback.value
            services.playback.setVolume((cur.volume + delta).coerceIn(0f, 1f))
        }
    }

    fun seekBy(deltaMs: Long) {
        val cur = services.playback.playback.value
        val activeTrack = cur.currentTrack ?: return
        val duration = cur.durationMs.takeIf { it > 0L } ?: activeTrack.durationMs
        if (activeTrack.isLive || duration <= 0L) return
        val target = seekAccumulator.nextTargetMs(
            trackId = activeTrack.id,
            currentPositionMs = cur.positionMs,
            durationMs = duration,
            deltaMs = deltaMs,
        )
        scope.launch { services.playback.seekTo(target) }
    }

    return this
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val ctrlOrMeta = event.isCtrlPressed || event.isMetaPressed
            val noModifiers = !ctrlOrMeta && !event.isAltPressed && !event.isShiftPressed
            if (noModifiers && event.key == Key.F11) {
                navigator.setImmersiveFullscreen(false)
                return@onPreviewKeyEvent true
            }
            if (noModifiers && event.key == Key.Escape && !isModalBlocking() && !navigator.isTextInputFocused) {
                navigator.setImmersiveFullscreen(false)
                return@onPreviewKeyEvent true
            }
            if (ctrlOrMeta && !event.isAltPressed) {
                when (event.key) {
                    Key.DirectionLeft -> {
                        scope.launch { services.playback.previous() }
                        return@onPreviewKeyEvent true
                    }
                    Key.DirectionRight -> {
                        scope.launch { services.playback.next() }
                        return@onPreviewKeyEvent true
                    }
                    Key.DirectionUp -> {
                        adjustVolume(KEYBOARD_VOLUME_STEP)
                        return@onPreviewKeyEvent true
                    }
                    Key.DirectionDown -> {
                        adjustVolume(-KEYBOARD_VOLUME_STEP)
                        return@onPreviewKeyEvent true
                    }
                }
            }
            false
        }
        .onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val noModifiers = !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
            if (!noModifiers || navigator.isTextInputFocused || isModalBlocking()) return@onKeyEvent false
            when (event.key) {
                Key.Spacebar -> {
                    scope.launch { services.playback.togglePlayPause() }
                    true
                }
                Key.M -> {
                    scope.launch {
                        val cur = services.playback.playback.value
                        val effectivelyMuted = cur.muted || cur.volume <= 0.001f
                        services.playback.setMuted(!effectivelyMuted)
                    }
                    true
                }
                Key.DirectionLeft -> {
                    seekBy(-KEYBOARD_SEEK_STEP_MS)
                    true
                }
                Key.DirectionRight -> {
                    seekBy(KEYBOARD_SEEK_STEP_MS)
                    true
                }
                Key.DirectionUp -> {
                    adjustVolume(KEYBOARD_VOLUME_STEP)
                    true
                }
                Key.DirectionDown -> {
                    adjustVolume(-KEYBOARD_VOLUME_STEP)
                    true
                }
                Key.L -> {
                    onToggleView(ImmersiveRightView.LYRICS)
                    true
                }
                Key.Q -> {
                    onToggleView(ImmersiveRightView.QUEUE)
                    true
                }
                Key.E -> {
                    onToggleView(ImmersiveRightView.DSP)
                    true
                }
                Key.D -> {
                    onToggleView(ImmersiveRightView.DEVICES)
                    true
                }
                Key.I -> {
                    onToggleView(ImmersiveRightView.CREDITS)
                    true
                }
                Key.N -> {
                    onToggleView(ImmersiveRightView.NOW_PLAYING)
                    true
                }
                Key.S -> {
                    onToggleView(ImmersiveRightView.STATS)
                    true
                }
                else -> false
            }
        }
}

@Composable
internal fun ImmersiveRightStage(
    rightView: ImmersiveRightView,
    track: DesktopAudioTrack?,
    coverSeed: Color?,
    liteGpu: Boolean,
    services: DesktopAppServices,
    navigator: DesktopNavigator,
    modifier: Modifier = Modifier,
) {
    var lastDrawerView by remember { mutableStateOf(ImmersiveRightView.QUEUE) }
    if (rightView != ImmersiveRightView.LYRICS) {
        lastDrawerView = rightView
    }

    AnimatedContent(
        targetState = rightView == ImmersiveRightView.LYRICS,
        modifier = modifier,
        transitionSpec = {
            if (liteGpu) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(tween(180, easing = ReveraEaseOut)) togetherWith fadeOut(tween(130))
            }
        },
        label = "immersiveStageMode",
    ) { isLyricsView ->
        if (isLyricsView) {
            DesktopLyricsContent(
                services = services,
                largeTypography = true,
                modifier = Modifier.fillMaxSize(),
                navigator = navigator,
                transparentHeader = true,
                minimalFullscreenChrome = true,
            )
        } else {
            // Focal glass surface #2 (R-10 cap): one translucent adaptive dark glass drawer.
            val drawerTint = remember(coverSeed) { resolveImmersiveDrawerTint(coverSeed) }
            val drawerMod = if (liteGpu) {
                Modifier
                    .fillMaxSize()
                    .clip(ImmersiveDrawerShape)
                    .background(drawerTint.copy(alpha = 0.86f), ImmersiveDrawerShape)
                    .border(0.5.dp, DrawerHairlineColor, ImmersiveDrawerShape)
            } else {
                Modifier
                    .fillMaxSize()
                    .reveraLiquidGlass(
                        shape = ImmersiveDrawerShape,
                        tint = drawerTint,
                        elevated = false,
                        refraction = false,
                        rim = false,
                        useBackdrop = true,
                        liteGpuMode = false,
                    )
                    .border(0.5.dp, DrawerHairlineColor, ImmersiveDrawerShape)
            }

            Box(modifier = drawerMod) {
                ProvideImmersiveGlassDrawerPalette(coverSeed = coverSeed) {
                    val activeDrawer = if (rightView == ImmersiveRightView.LYRICS) lastDrawerView else rightView
                    AnimatedContent(
                        targetState = activeDrawer,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            if (liteGpu) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                fadeIn(tween(150)) togetherWith fadeOut(tween(110))
                            }
                        },
                        label = "immersiveDrawerPanel",
                    ) { panelView ->
                        val fill = Modifier.fillMaxSize()
                        when (panelView) {
                            ImmersiveRightView.QUEUE -> DesktopQueuePanel(services, navigator, modifier = fill, showCloseButton = false)
                            ImmersiveRightView.DSP -> DesktopDspPanel(services, navigator, modifier = fill, showCloseButton = false)
                            ImmersiveRightView.DEVICES -> DesktopDevicesPanel(services, navigator, modifier = fill, showCloseButton = false)
                            ImmersiveRightView.NOW_PLAYING -> DesktopNowPlayingPanel(services, navigator, modifier = fill)
                            ImmersiveRightView.CREDITS -> DesktopTrackCreditsContent(
                                track = track,
                                services = services,
                                modifier = fill,
                                navigator = navigator,
                            )
                            ImmersiveRightView.STATS -> DesktopStatsPanel(services, navigator, modifier = fill, showCloseButton = false)
                            ImmersiveRightView.FRIENDS -> DesktopFriendsPanel(services, navigator, modifier = fill, showCloseButton = false)
                            ImmersiveRightView.DEBUG -> DesktopDebugPanel(services, navigator, modifier = fill)
                            ImmersiveRightView.LYRICS -> Unit
                        }
                    }
                }
            }
        }
    }
}
