/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt at edc1e6f.
 * Modified for Myspoti / Revera.
 */
package com.music.spotui.ui.immersive.lyrics

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.ui.components.rememberLyricsAppearance
import com.music.spotui.ui.components.secondaryClick
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.shell.LocalLiteGlass
import com.music.spotui.ui.look.GLOW_ALPHA
import com.music.spotui.ui.look.GLOW_ROOM
import com.music.spotui.ui.look.INACTIVE_SCALE
import com.music.spotui.ui.look.LINE_FALLOFF_ALPHA
import com.music.spotui.ui.look.LINE_FALLOFF_BLUR
import com.music.spotui.ui.look.LYRIC_EASING
import com.music.spotui.ui.look.LYRIC_SETTLE_MS
import com.music.spotui.ui.look.SweptLyricLine
import com.music.spotui.ui.look.UNSUNG_ALPHA
import com.music.spotui.ui.look.lastPress
import com.music.spotui.ui.look.tapTime
import kotlin.math.abs

private const val BLUR_SWITCH_MS = 200
private const val BROWSING_ALPHA = 0.8f
private const val PRESSED_SCALE = 0.96f

private val GAP_ROW_HEIGHT = 40.dp
private val GAP_ROW_SPACING = 16.dp
private const val GAP_DOTS = 3
private val GAP_DOT_SIZE = 13.dp
private val GAP_DOT_GAP = 5.dp
private const val GAP_DOT_REST = 0.25f
private const val GAP_REST_SCALE = 0.76f
private const val GAP_RUNNING = -1f

/** A translated line: well below the lyric's 30 sp, so the sung words stay the focus. */
private val TRANSLATION_STYLE = Immersive.Lyric.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)

/** A romanized line: a translation's size, in italics as a transliteration is set, so the two never read alike. */
private val ROMANIZATION_STYLE = TRANSLATION_STYLE.copy(fontStyle = FontStyle.Italic)

/** The backing vocals: a little smaller than a translation, and drawn dimmer still (see [PanelBackground]). */
private val BACKGROUND_STYLE = Immersive.Lyric.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium)
private const val BACKGROUND_ALPHA = 0.7f

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PanelRow(
    index: Int,
    row: PanelLine,
    synced: Boolean,
    activeRow: Int,
    focusLine: Int,
    run: ScrollRun,
    since: FloatState,
    browsing: Boolean,
    blurOk: Boolean,
    glowing: Boolean,
    clock: MutableLongState,
    noteMeasurer: TextMeasurer,
    /** The line in the reader's language, shown small under it; null when there is none. */
    translation: String?,
    /** The romanization under the line is shown (the row has one to show: see [PanelLine.romanization]). */
    romanizing: Boolean,
    /** The song has two singers: see [endLane]. */
    duet: Boolean,
    /** Opens the Genius note on this line; null when Genius has none. */
    onNote: (() -> Unit)?,
    onHold: (() -> Unit)?,
    /** Picked to be shared: the row sits on a soft pill. */
    selected: Boolean,
    /** Set while lines are being picked: a tap selects this row instead of seeking. */
    onPick: (() -> Unit)?,
    onSeek: (Long) -> Unit,
) {
    if (!synced && row.isGap) {
        Spacer(Modifier.height(14.dp))
        return
    }

    // Off the line being sung, not off the line the panel is heading for. Brightness is what
    // says "these are the words right now", so it cannot run ahead of them.
    val offset = if (activeRow < 0) 0 else index - activeRow
    val isActive = synced && index == activeRow
    val step = abs(offset).coerceAtMost(LINE_FALLOFF_ALPHA.lastIndex)
    // Blur follows the line switch (focusLine), not the first word's start: the new line
    // clears and the old one blurs back in the same short tween. Reduce motion drops blur.
    val focusStep = (if (focusLine < 0) 0 else abs(index - focusLine))
        .coerceAtMost(LINE_FALLOFF_BLUR.lastIndex)
    // These three animate on every line change: they are read in the row's layer (see `shape`),
    // so a line settling redraws the rows it touches without recomposing them and their text.
    val blur = animateDpAsState(
        targetValue = when {
            !synced || !blurOk || browsing || (focusLine >= 0 && index == focusLine) -> 0.dp
            else -> LINE_FALLOFF_BLUR[focusStep]
        },
        animationSpec = tween(BLUR_SWITCH_MS, easing = LYRIC_EASING),
        label = "lyricBlur",
    )
    val lineAlpha = animateFloatAsState(
        targetValue = when {
            !synced -> 0.95f
            isActive || selected -> 1f
            browsing -> BROWSING_ALPHA
            else -> LINE_FALLOFF_ALPHA[step]
        },
        animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
        label = "lyricAlpha",
    )

    if (row.isGap) {
        GapRow(row, clock, isActive, blur, lineAlpha, onSeek)
        return
    }

    val appearance = rememberLyricsAppearance()
    val baseStyle = if (synced) Immersive.Lyric else Immersive.Lyric.copy(fontSize = 26.sp, lineHeight = 33.sp)
    val style = baseStyle.copy(fontSize = baseStyle.fontSize * appearance.scale, lineHeight = baseStyle.lineHeight * appearance.scale)
    val lane = endLane(row, duet)
    val lineStyle = remember(style, row.text, lane) { voiceStyle(style, row.text, lane) }
    val sung = offset < 0
    val behind = if (run.delta >= 0f) index - focusLine else focusLine - index
    val staggerDelay = behind.coerceIn(0, STAGGER_STEPS) * STAGGER_FRACTION * run.durationMs
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var pressAt by remember { mutableStateOf(Offset.Zero) }
    var pressWidth by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val scale = animateFloatAsState(
        targetValue = when {
            pressed -> PRESSED_SCALE
            isActive || !synced -> 1f
            else -> INACTIVE_SCALE
        },
        animationSpec = tween(
            durationMillis = if (pressed) 120 else LYRIC_SETTLE_MS,
            easing = LYRIC_EASING,
        ),
        label = "lyricScale",
    )
    val glow by animateFloatAsState(
        targetValue = if (isActive && glowing) GLOW_ALPHA else 0f,
        animationSpec = tween(durationMillis = 420),
        label = "lyricGlow",
    )
    val pickedFill by animateColorAsState(
        if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent,
        tween(180),
        label = "lyricPicked",
    )
    val liteGlass = LocalLiteGlass.current
    val blurEffectCache = remember { BlurEffectCache() }
    val shape = Modifier
        .fillMaxWidth()
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
            // Anchored to the left edge (the right one for the second singer), so the words don't
            // slide sideways under the highlight.
            transformOrigin = TransformOrigin(if (lane == true) 1f else 0f, 0.5f)
            alpha = lineAlpha.value
            // Held back against the list's own movement: rows with nothing to catch up on never read `since`.
            translationY = if (staggerDelay <= 0f) {
                0f
            } else {
                val elapsed = since.floatValue
                run.delta * (
                    LYRIC_EASING.transform((elapsed / run.durationMs).coerceIn(0f, 1f)) -
                        LYRIC_EASING.transform(((elapsed - staggerDelay) / run.durationMs).coerceIn(0f, 1f))
                    )
            }
            renderEffect = if (liteGlass) null else blurEffectCache.get(blur.value.toPx())
        }
        .clip(RoundedCornerShape(10.dp))
        .background(pickedFill)
        .then(if (onNote != null) Modifier.drawWithCache {
            val text = measureNoteLine(noteMeasurer, row.text, lineStyle, size.width.toInt(), GLOW_ROOM.roundToPx())
            val room = GLOW_ROOM.toPx()
            val padH = NOTE_PILL_PAD_H.toPx()
            val inset = NOTE_PILL_INSET.toPx()
            val radius = CornerRadius(NOTE_PILL_RADIUS.toPx())
            val pills = (0 until text.lineCount).mapNotNull { i ->
                val left = text.getLineLeft(i)
                val right = text.getLineRight(i)
                if (right - left < 1f) null
                else Rect(room + left - padH, room + text.getLineTop(i) + inset, room + right + padH, room + text.getLineBottom(i) - inset)
            }
            onDrawBehind {
                pills.forEach { r -> drawRoundRect(NOTE_PILL_COLOR, r.topLeft, r.size, radius) }
            }
        } else Modifier)
        .secondaryClick(onHold)
        .lastPress { at, size -> pressAt = at; pressWidth = size.width }
        .combinedClickable(
            enabled = synced || onHold != null || onPick != null,
            interactionSource = interaction,
            indication = null,
            onLongClick = onHold,
            onClick = {
                if (onPick != null) onPick()
                else if (synced) {
                    val room = with(density) { GLOW_ROOM.roundToPx() }
                    val laid = measureNoteLine(noteMeasurer, row.text, lineStyle, pressWidth, room)
                    onSeek(tapTime(row.swept, laid, pressAt - Offset(room.toFloat(), room.toFloat())))
                }
            },
        )

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(shape) {
            NoteLayout(
                text = row.text,
                style = lineStyle,
                measurer = noteMeasurer,
                onNote = onNote,
            ) {
                PanelVoice(
                    row = row,
                    clock = clock,
                    style = lineStyle,
                    isActive = isActive,
                    sung = sung,
                    synced = synced,
                    browsing = browsing,
                    glowAlpha = glow,
                    room = GLOW_ROOM,
                    lane = lane,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val romanized = row.romanization.takeIf { romanizing }
            if (row.background != null) {
                PanelBackground(
                    row = row,
                    clock = clock,
                    style = secondaryStyle(
                        BACKGROUND_STYLE.copy(
                            fontSize = BACKGROUND_STYLE.fontSize * appearance.scale,
                            lineHeight = BACKGROUND_STYLE.lineHeight * appearance.scale,
                        ),
                        lane,
                    ),
                    isActive = isActive,
                    sung = sung,
                    synced = synced,
                    lane = lane,
                    modifier = Modifier.fillMaxWidth().padding(
                        start = GLOW_ROOM,
                        end = GLOW_ROOM,
                        bottom = if (romanized != null || translation != null) 4.dp else GLOW_ROOM,
                    ),
                )
            }
            if (romanized != null) {
                Text(
                    text = romanized,
                    style = secondaryStyle(
                        ROMANIZATION_STYLE.copy(
                            fontSize = ROMANIZATION_STYLE.fontSize * appearance.scale,
                            lineHeight = ROMANIZATION_STYLE.lineHeight * appearance.scale,
                        ),
                        lane,
                    ),
                    color = Immersive.TextSecondary,
                    modifier = Modifier.fillMaxWidth().padding(
                        start = GLOW_ROOM,
                        end = GLOW_ROOM,
                        bottom = if (translation != null) 10.dp else GLOW_ROOM,
                    ),
                )
            }
            if (translation != null) {
                Text(
                    text = translation,
                    style = secondaryStyle(
                        TRANSLATION_STYLE.copy(
                            fontSize = TRANSLATION_STYLE.fontSize * appearance.scale,
                            lineHeight = TRANSLATION_STYLE.lineHeight * appearance.scale,
                        ),
                        lane,
                    ),
                    color = Immersive.TextSecondary,
                    modifier = Modifier.fillMaxWidth().padding(start = GLOW_ROOM, end = GLOW_ROOM, bottom = GLOW_ROOM),
                )
            }
        }
    }
}

/**
 * One voice of a row: the whole line lit at once, or swept word by word where the source has
 * word timings.
 */
@Composable
private fun PanelVoice(
    row: PanelLine,
    clock: MutableLongState,
    style: TextStyle,
    isActive: Boolean,
    sung: Boolean,
    synced: Boolean,
    browsing: Boolean,
    glowAlpha: Float,
    room: Dp,
    lane: Boolean?,
    modifier: Modifier = Modifier,
) {
    val color by animateColorAsState(
        targetValue = rememberLyricsAppearance().color(if (isActive || !synced) Color.White else Immersive.TextSecondary.copy(alpha = 0.85f)),
        label = "lyricLineColor",
    )
    if (row.isWordSynced && synced) {
        val tail by animateFloatAsState(
            targetValue = if (sung) 1f else UNSUNG_ALPHA,
            label = "lyricTail",
        )
        SweptLyricLine(
            line = row.swept,
            clock = clock,
            style = style,
            dimAlpha = tail,
            modifier = modifier,
            glowAlpha = if (browsing) 0f else glowAlpha,
            glowRoom = room,
            feather = isActive,
            color = color,
            alignEnd = lane == true,
            laneLocked = lane != null,
        )
    } else {
        val lit by animateFloatAsState(
            targetValue = if (!synced || sung || isActive) 1f else UNSUNG_ALPHA,
            label = "lyricLit",
        )
        Text(
            text = row.text,
            style = style,
            color = color.copy(alpha = lit),
            modifier = modifier.padding(room),
        )
    }
}

/**
 * The backing vocals under a line: swept word by word where the source times them, else lit
 * whole with their line. Smaller than the words and drawn at [BACKGROUND_ALPHA] of them.
 */
@Composable
private fun PanelBackground(
    row: PanelLine,
    clock: MutableLongState,
    style: TextStyle,
    isActive: Boolean,
    sung: Boolean,
    synced: Boolean,
    lane: Boolean?,
    modifier: Modifier = Modifier,
) {
    val color by animateColorAsState(
        targetValue = rememberLyricsAppearance().color(if (isActive || !synced) Color.White else Immersive.TextSecondary.copy(alpha = 0.85f)),
        label = "lyricBackgroundColor",
    )
    val dimmer = modifier.graphicsLayer { alpha = BACKGROUND_ALPHA }
    val swept = row.backgroundSwept
    if (swept != null && synced) {
        val tail by animateFloatAsState(if (sung) 1f else UNSUNG_ALPHA, label = "lyricBackgroundTail")
        SweptLyricLine(
            line = swept,
            clock = clock,
            style = style,
            dimAlpha = tail,
            modifier = dimmer,
            rise = false,
            color = color,
            alignEnd = lane == true,
            laneLocked = lane != null,
        )
    } else {
        val lit by animateFloatAsState(if (!synced || sung || isActive) 1f else UNSUNG_ALPHA, label = "lyricBackgroundLit")
        Text(text = row.background.orEmpty(), style = style, color = color.copy(alpha = lit), modifier = dimmer)
    }
}

/**
 * A break counts itself out rather than being marked: three dots lighting in turn across the
 * interlude, so a long one reads as time running down. The row itself opens and closes with
 * the break, so the list carries no dead space through the verses either side of it.
 */
@Composable
private fun GapRow(
    row: PanelLine,
    clock: MutableLongState,
    isActive: Boolean,
    blur: State<Dp>,
    lineAlpha: State<Float>,
    onSeek: (Long) -> Unit,
) {
    val until = row.untilMs
    // How far through the break the song is, held at 0 before it and 1 after: the dots read
    // the clock only while it is running, so a break that is not playing never redraws.
    val gapFill = remember(row, until, clock) {
        derivedStateOf(structuralEqualityPolicy()) {
            val now = clock.longValue
            when {
                now <= row.timeMs -> 0f
                now >= until -> 1f
                else -> GAP_RUNNING
            }
        }
    }
    val swell by animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = tween(durationMillis = if (isActive) 400 else 350, easing = LYRIC_EASING),
        label = "gapSwell",
    )
    val liteGlass = LocalLiteGlass.current
    val gapBlurCache = remember { BlurEffectCache() }
    val instrumental = stringResource(R.string.immersive_lyrics_instrumental)
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .height((GAP_ROW_HEIGHT + GAP_ROW_SPACING) * swell)
            .clipToBounds(),
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    renderEffect = if (liteGlass) null else gapBlurCache.get(blur.value.toPx())
                }
                .clip(RoundedCornerShape(10.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    onSeek(row.timeMs)
                }
                .padding(GLOW_ROOM)
                .size(width = GAP_DOT_SIZE * 3 + GAP_DOT_GAP * 2, height = GAP_DOT_SIZE)
                .graphicsLayer {
                    val grow = GAP_REST_SCALE + (1f - GAP_REST_SCALE) * swell
                    scaleX = grow
                    scaleY = grow
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    alpha = lineAlpha.value * swell
                }
                .drawBehind {
                    val span = (until - row.timeMs).coerceAtLeast(1L)
                    val through = gapFill.value.takeUnless { it == GAP_RUNNING }
                        ?: ((clock.longValue - row.timeMs).toFloat() / span).coerceIn(0f, 1f)
                    val radius = GAP_DOT_SIZE.toPx() / 2f
                    val stride = (GAP_DOT_SIZE + GAP_DOT_GAP).toPx()
                    repeat(GAP_DOTS) { dot ->
                        val lit = (through * GAP_DOTS - dot).coerceIn(0f, 1f)
                        drawCircle(
                            color = Color.White.copy(alpha = GAP_DOT_REST + (1f - GAP_DOT_REST) * lit),
                            radius = radius,
                            center = Offset(radius + dot * stride, size.height / 2f),
                        )
                    }
                }
                .semantics { contentDescription = instrumental },
        )
    }
}
