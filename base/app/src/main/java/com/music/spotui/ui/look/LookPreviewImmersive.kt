package com.music.spotui.ui.look

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.VolumeDown
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import kotlin.math.abs
import kotlin.math.min

/** The pale tint lines take once they are not the one being sung (the cover's lightest colour). */
private val ImmersiveTint = Color(0xFFF2D3E4)
private val Glass = Color(0xFF2C2C34)
private val ImmersiveSheetShape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
private val LyricsEdgeMask = Brush.verticalGradient(
    0f to Color.Transparent,
    0.12f to Color.Black,
    0.82f to Color.Black,
    1f to Color.Transparent,
)

@Composable
internal fun ImmersiveDemo(clock: DemoClock, still: Boolean) {
    val phases = rememberPhases(clock)
    val open by phases.open
    val lyrics by phases.lyrics
    val playing by phases.playing
    val pause by rememberPauseScale(playing)
    val mini = CoverRect(26f, 624f, 36f)
    val big = CoverRect(28f, 66f, 304f)
    val header = CoverRect(24f, 52f, 48f)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        ImmersiveHome()
        ImmersiveMini(playing, Modifier.align(Alignment.BottomCenter).padding(start = 14.dp, end = 14.dp, bottom = 88.dp))
        ImmersiveTabs(Modifier.align(Alignment.BottomCenter).padding(start = 14.dp, end = 14.dp, bottom = 18.dp))
        if (open > 0f) ImmersivePreviewPlayer(clock, phases, still, { lyrics }, Modifier.graphicsLayer {
            translationY = (1f - open) * size.height
            shape = ImmersiveSheetShape
            clip = true
        })
        FlyingCover(
            rect = { lerpCoverRect(lerpCoverRect(mini, big, open), header, lyrics) },
            base = 304f,
            radius = 12.dp,
            shadow = open > 0.5f,
            // Only the big cover steps back; the mini one and the lyrics header stay put.
            pause = { 1f + (pause - 1f) * open * (1f - lyrics) },
        )
    }
}

/** A home page in the Immersive look: a big title, a row of large cards, a shelf. */
@Composable
private fun ImmersiveHome() {
    val text = TextStyle(fontFamily = ImmersiveSans, color = Color.White)
    Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, top = 54.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.navigationbar_musicappitems_home_title),
                style = text,
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Box(Modifier.size(34.dp).background(Color(0xFF7E57C2), CircleShape))
        }
        Text(stringResource(R.string.look_demo_section), style = text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (i in 0 until 2) Box(Modifier.size(width = 220.dp, height = 280.dp).clip(RoundedCornerShape(14.dp))) {
                DemoTile(i + 2, Modifier.fillMaxSize())
                Text(
                    DemoShelf[i + 1],
                    style = text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.BottomStart).padding(14.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (i in 0 until 3) Column(Modifier.width(150.dp)) {
                DemoTile(i + 5, Modifier.size(150.dp).clip(RoundedCornerShape(10.dp)))
                Text(
                    DemoShelf[(i + 3) % DemoShelf.size],
                    style = text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun ImmersiveMini(playing: Boolean, modifier: Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(Glass.copy(alpha = 0.92f), CircleShape)
            .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            .padding(start = 60.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(DemoSong.TITLE, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, fontFamily = ImmersiveSans, maxLines = 1)
            Text(DemoSong.ARTIST, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, fontFamily = ImmersiveSans, maxLines = 1)
        }
        DemoPlayGlyph(playing, 30.dp, Color.White)
        Spacer(Modifier.width(12.dp))
        DemoGlyph(Icons.Rounded.FastForward, 28.dp)
    }
}

/** Floating, translucent tabs, with search in a bubble of its own. */
@Composable
private fun ImmersiveTabs(modifier: Modifier) {
    Row(modifier.fillMaxWidth().height(62.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(Glass.copy(alpha = 0.9f), CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                .padding(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(
                Icons.Rounded.Home to R.string.navigationbar_musicappitems_home_title,
                Icons.Rounded.LibraryMusic to R.string.navigationbar_musicappitems_yourlibrary_title,
            ).forEachIndexed { i, (icon, label) ->
                val tint = if (i == 0) Color.White else Color.White.copy(alpha = 0.7f)
                Column(
                    Modifier.weight(1f).fillMaxHeight().background(if (i == 0) Color.White.copy(alpha = 0.14f) else Color.Transparent, CircleShape),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    DemoGlyph(icon, 24.dp, tint)
                    Text(stringResource(label), color = tint, fontSize = 10.sp, fontFamily = ImmersiveSans, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
        Box(
            Modifier.size(62.dp).background(Glass.copy(alpha = 0.9f), CircleShape).border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { DemoGlyph(Icons.Rounded.Search, 26.dp) }
    }
}

/** A disc of frosted white behind a small glyph (the star and the menu). */
@Composable
private fun GlassDisc(icon: ImageVector) {
    Box(Modifier.size(30.dp).background(Color.White.copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) {
        DemoGlyph(icon, 20.dp)
    }
}

/**
 * The Immersive player over the cover's mesh. When the lyrics open, the cover goes up to the
 * corner, the title moves beside it and the lyrics take the middle; the bar, the transport, the
 * volume and the bottom row stay where they are.
 */
@Composable
private fun ImmersivePreviewPlayer(clock: DemoClock, phases: DemoPhases, still: Boolean, lyrics: () -> Float, modifier: Modifier) {
    val seconds by phases.seconds
    val progress by phases.progress
    val playing by phases.playing
    val text = TextStyle(fontFamily = ImmersiveSans, color = Color.White)
    val faint = Color.White.copy(alpha = 0.55f)
    Box(modifier.fillMaxSize()) {
        MeshGradientBackground(DemoSong.mesh, animated = !still)
        Box(Modifier.align(Alignment.TopCenter).padding(top = 10.dp).size(width = 38.dp, height = 5.dp).background(Color.White.copy(alpha = 0.45f), CircleShape))
        Row(
            Modifier.padding(start = 28.dp, end = 28.dp).offset(y = 394.dp).graphicsLayer { alpha = 1f - lyrics() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(DemoSong.TITLE, style = text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(DemoSong.ARTIST, style = text, color = Color.White.copy(alpha = 0.62f), fontSize = 20.sp, maxLines = 1)
            }
            GlassDisc(Icons.Rounded.StarOutline)
            Spacer(Modifier.width(10.dp))
            GlassDisc(Icons.Rounded.MoreHoriz)
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = lyrics() }) {
            Row(Modifier.padding(start = 24.dp + 48.dp + 12.dp, top = 54.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(DemoSong.TITLE, style = text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(DemoSong.ARTIST, style = text, color = Color.White.copy(alpha = 0.62f), fontSize = 15.sp, maxLines = 1)
                }
                GlassDisc(Icons.Rounded.StarOutline)
                Spacer(Modifier.width(10.dp))
                GlassDisc(Icons.Rounded.MoreHoriz)
            }
            ImmersiveLyrics(clock, phases, Modifier.padding(top = 112.dp, start = 24.dp - GLOW_ROOM, end = 24.dp - GLOW_ROOM).height(336.dp))
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp).offset(y = 452.dp)) {
            ThinSlider(value = progress, onValueChange = {}, idleHeight = 6.dp)
            DemoTimeRow(seconds, faint, ImmersiveSans, 12.sp, FontWeight.Medium)
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                DemoGlyph(Icons.Rounded.FastRewind, 44.dp)
                DemoPlayGlyph(playing, 58.dp, Color.White)
                DemoGlyph(Icons.Rounded.FastForward, 44.dp)
            }
            Spacer(Modifier.height(26.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                DemoGlyph(Icons.Rounded.VolumeDown, 18.dp, faint)
                Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    ThinSlider(value = 0.62f, onValueChange = {}, idleHeight = 6.dp)
                }
                DemoGlyph(Icons.Rounded.VolumeUp, 18.dp, faint)
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp).background(Color.White.copy(alpha = 0.24f * lyrics()), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { DemoGlyph(Icons.Rounded.Lyrics, 22.dp, Color.White.copy(alpha = 0.85f)) }
                Spacer(Modifier.weight(1f))
                DemoGlyph(Icons.Rounded.Speaker, 22.dp, Color.White.copy(alpha = 0.85f))
                Spacer(Modifier.weight(1f))
                DemoGlyph(Icons.Rounded.FormatListBulleted, 22.dp, Color.White.copy(alpha = 0.85f))
            }
        }
    }
}

/** Big bold lines swept word by word, the others tinted, blurred and set back, the edges faded. */
@Composable
private fun ImmersiveLyrics(clock: DemoClock, phases: DemoPhases, modifier: Modifier) {
    val active by phases.active
    val heights = remember { mutableStateListOf(0, 0, 0) }
    val spec = tween<Float>(LYRIC_SETTLE_MS, easing = LYRIC_EASING)
    val scroll by animateFloatAsState(heights.take(active).sum().toFloat(), spec, label = "immersiveScroll")
    val style = TextStyle(fontFamily = ImmersiveSans, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp)
    Box(
        modifier
            .fillMaxWidth()
            .clipToBounds()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(
                    LyricsEdgeMask,
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        Column(Modifier.graphicsLayer { translationY = 56.dp.toPx() - scroll }) {
            DemoSong.lines.forEachIndexed { index, line ->
                val distance = min(abs(index - active), LINE_FALLOFF_ALPHA.size - 1)
                val alpha by animateFloatAsState(LINE_FALLOFF_ALPHA[distance], spec, label = "lineAlpha")
                val blur by animateFloatAsState(LINE_FALLOFF_BLUR[distance].value, spec, label = "lineBlur")
                val scale by animateFloatAsState(if (distance == 0) 1f else INACTIVE_SCALE, spec, label = "lineScale")
                val tail by animateFloatAsState(if (index < active) 1f else UNSUNG_ALPHA, label = "lineTail")
                SweptLyricLine(
                    line = line,
                    clock = clock.song,
                    style = style,
                    dimAlpha = tail,
                    color = if (distance == 0) Color.White else ImmersiveTint,
                    glowAlpha = if (distance == 0) GLOW_ALPHA else 0f,
                    glowRoom = GLOW_ROOM,
                    feather = distance == 0,
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .onSizeChanged { heights[index] = it.height }
                        .graphicsLayer {
                            this.alpha = alpha
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                        .then(if (blur > 0.05f) Modifier.blur(blur.dp) else Modifier),
                )
            }
        }
    }
}
