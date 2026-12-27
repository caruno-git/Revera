package com.music.spotui.ui.look

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.ui.theme.AppSans

private val ClassicGrey = Color(0xFFB3B3B3)
private val ClassicGreen = Color(0xFF1DB954)
private val ClassicTop = Color(0xFF9A2A5C)
private val ClassicBottom = Color(0xFF2A0A1B)
private val ClassicTabsScrim = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Black))
private val ClassicPlayerBg = Brush.verticalGradient(listOf(ClassicTop, lerp(ClassicTop, ClassicBottom, 0.55f), ClassicBottom))

@Composable
internal fun ClassicDemo(clock: DemoClock) {
    val phases = rememberPhases(clock)
    val open by phases.open
    val lyrics by phases.lyrics
    val playing by phases.playing
    val mini = CoverRect(16f, 642f, 40f)
    val big = CoverRect(24f, 100f, 312f)
    Box(Modifier.fillMaxSize().background(Color(0xFF121212))) {
        ClassicHome()
        ClassicMini(playing, phases.progress, Modifier.align(Alignment.BottomCenter).padding(start = 8.dp, end = 8.dp, bottom = 70.dp))
        ClassicTabs(Modifier.align(Alignment.BottomCenter))
        if (open > 0f) ClassicPlayer(playing, phases, Modifier.graphicsLayer { translationY = (1f - open) * size.height })
        FlyingCover({ lerpCoverRect(mini, big, open) }, base = 312f, radius = 8.dp, shadow = false)
        if (open > 0f) ClassicLyricsCard(clock, phases, { open }, { lyrics })
    }
}

/** A home page like today's: filter chips, eight shortcuts, a shelf of covers. */
@Composable
private fun ClassicHome() {
    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 48.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(32.dp).background(Color(0xFFFF8A65), CircleShape))
            listOf(R.string.look_demo_all, R.string.look_demo_music, R.string.look_demo_podcasts).forEachIndexed { i, label ->
                Text(
                    stringResource(label),
                    color = if (i == 0) Color.Black else Color.White,
                    fontSize = 13.sp,
                    fontFamily = AppSans,
                    modifier = Modifier.background(if (i == 0) ClassicGreen else Color(0xFF2A2A2A), CircleShape).padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        for (row in 0 until 4) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (col in 0 until 2) {
                    val i = row * 2 + col
                    Row(
                        Modifier.weight(1f).height(56.dp).background(Color(0xFF2A2A2A), RoundedCornerShape(4.dp)).clip(RoundedCornerShape(4.dp)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DemoTile(i, Modifier.size(56.dp))
                        Text(
                            DemoShelf[i],
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = AppSans,
                            maxLines = 2,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.look_demo_section), color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold, fontFamily = AppSans)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (i in 0 until 3) Column(Modifier.width(140.dp)) {
                DemoTile(i + 3, Modifier.size(140.dp).clip(RoundedCornerShape(4.dp)))
                Text(
                    DemoShelf[(i + 5) % DemoShelf.size],
                    color = ClassicGrey,
                    fontSize = 12.sp,
                    fontFamily = AppSans,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun ClassicMini(playing: Boolean, progress: State<Float>, modifier: Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .background(lerp(ClassicTop, Color.Black, 0.3f), RoundedCornerShape(6.dp))
            .clip(RoundedCornerShape(6.dp)),
    ) {
        Row(Modifier.fillMaxSize().padding(start = 56.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(DemoSong.TITLE, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = AppSans, maxLines = 1)
                Text(DemoSong.ARTIST, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, fontFamily = AppSans, maxLines = 1)
            }
            DemoGlyph(R.drawable.ic_devices, 22.dp)
            Spacer(Modifier.width(18.dp))
            DemoPlayGlyph(playing, 30.dp, Color.White)
        }
        Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 8.dp).height(2.dp)) {
            drawRect(Color.White.copy(alpha = 0.25f))
            drawRect(Color.White, size = Size(size.width * progress.value, size.height))
        }
    }
}

@Composable
private fun ClassicTabs(modifier: Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .height(66.dp)
            .background(ClassicTabsScrim),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(
            R.drawable.ic_home_filled to R.string.navigationbar_musicappitems_home_title,
            R.drawable.ic_search_big to R.string.navigationbar_musicappitems_search_title,
            R.drawable.ic_library_big to R.string.navigationbar_musicappitems_yourlibrary_title,
        ).forEachIndexed { i, (icon, label) ->
            val tint = if (i == 0) Color.White else ClassicGrey
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DemoGlyph(icon, 26.dp, tint)
                Text(stringResource(label), color = tint, fontSize = 10.sp, fontFamily = AppSans, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

/** Today's player: the cover's colour over the whole screen, a white round play button. */
@Composable
private fun ClassicPlayer(playing: Boolean, phases: DemoPhases, modifier: Modifier) {
    val seconds by phases.seconds
    Column(
        modifier
            .fillMaxSize()
            .background(ClassicPlayerBg)
            .padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(40.dp))
        Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            DemoGlyph(Icons.Rounded.KeyboardArrowDown, 30.dp)
            Text(
                DemoSong.ALBUM,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = AppSans,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            DemoGlyph(Icons.Rounded.MoreVert, 24.dp)
        }
        Spacer(Modifier.height(24.dp + 312.dp + 40.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(DemoSong.TITLE, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = AppSans, maxLines = 1)
                Text(DemoSong.ARTIST, color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp, fontFamily = AppSans, maxLines = 1)
            }
            DemoGlyph(R.drawable.ic_add, 26.dp)
        }
        Spacer(Modifier.height(16.dp))
        ClassicSeekBar(phases.progress)
        DemoTimeRow(seconds, Color.White.copy(alpha = 0.7f), AppSans, 11.sp)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            DemoGlyph(R.drawable.ic_shuffle, 24.dp)
            DemoGlyph(R.drawable.ic_skip_prev, 34.dp)
            Box(Modifier.size(64.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
                DemoPlayGlyph(playing, 36.dp, Color.Black)
            }
            DemoGlyph(R.drawable.ic_skip_next, 34.dp)
            DemoGlyph(R.drawable.ic_repeat, 24.dp)
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DemoGlyph(R.drawable.ic_devices, 20.dp, Color.White.copy(alpha = 0.8f))
            Spacer(Modifier.weight(1f))
            DemoGlyph(R.drawable.ic_share, 20.dp, Color.White.copy(alpha = 0.8f))
            Spacer(Modifier.width(24.dp))
            DemoGlyph(Icons.Rounded.QueueMusic, 22.dp, Color.White.copy(alpha = 0.8f))
        }
    }
}

/** Today's seek bar: a 3dp track and a small white thumb. */
@Composable
private fun ClassicSeekBar(progress: State<Float>) {
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        val y = size.height / 2f
        val track = 3.dp.toPx()
        val x = size.width * progress.value
        drawRoundRect(Color.White.copy(alpha = 0.3f), Offset(0f, y - track / 2), Size(size.width, track), CornerRadius(track))
        drawRoundRect(Color.White, Offset(0f, y - track / 2), Size(x, track), CornerRadius(track))
        drawCircle(Color.White, 6.dp.toPx(), Offset(x, y))
    }
}

/**
 * The lyrics card under the controls: it peeks at the bottom of the player and, when the lyrics
 * open, grows into the full-screen page (sung words white, the rest dark, a whole word at a time).
 */
@Composable
private fun ClassicLyricsCard(clock: DemoClock, phases: DemoPhases, open: () -> Float, lyrics: () -> Float) {
    val song = clock.song
    val playing by phases.playing
    val active by phases.active
    val sungWords by remember { derivedStateOf { DemoSong.lines.sumOf { l -> l.words.count { it.startMs <= song.longValue } } } }
    val heights = remember { mutableStateListOf(0, 0, 0) }
    val scroll by animateFloatAsState(heights.take(active).sum().toFloat(), tween(450), label = "classicScroll")
    val peekTop = 688f
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val f = lyrics()
                val inset = 16.dp.toPx() * (1f - f)
                translationY = (1f - open()) * size.height + (peekTop * (1f - f)).dp.toPx()
                scaleX = (size.width - inset * 2) / size.width
                transformOrigin = TransformOrigin(0.5f, 0f)
                shape = RoundedCornerShape((12f * (1f - f)).dp)
                clip = true
            }
            .background(DemoSong.lyricsBackground),
    ) {
        Text(
            stringResource(R.string.lyrics_card_title),
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = AppSans,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp).graphicsLayer { alpha = 1f - lyrics() * 2f },
        )
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).graphicsLayer { alpha = (lyrics() * 2f - 0.6f).coerceIn(0f, 1f) }) {
            Spacer(Modifier.height(40.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                DemoGlyph(Icons.Rounded.KeyboardArrowDown, 30.dp)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(DemoSong.TITLE, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = AppSans)
                    Text(DemoSong.ARTIST, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, fontFamily = AppSans)
                }
                DemoGlyph(Icons.Rounded.MoreVert, 24.dp)
            }
            Spacer(Modifier.height(36.dp))
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
                Column(Modifier.graphicsLayer { translationY = -scroll }) {
                    var before = 0
                    DemoSong.lines.forEachIndexed { index, line ->
                        val first = before
                        before += line.words.size
                        Text(
                            buildAnnotatedString {
                                line.words.forEachIndexed { i, w ->
                                    if (i > 0) append(" ")
                                    withStyle(SpanStyle(color = if (first + i < sungWords) Color.White else DemoSong.lyricsText)) { append(w.text) }
                                }
                            },
                            fontSize = 26.sp,
                            lineHeight = 33.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = AppSans,
                            modifier = Modifier.padding(bottom = 18.dp).onSizeChanged { heights[index] = it.height },
                        )
                    }
                }
            }
            ClassicSeekBar(phases.progress)
            DemoTimeRow(phases.seconds.value, Color.White.copy(alpha = 0.8f), AppSans, 11.sp)
            Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 36.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(56.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
                    DemoPlayGlyph(playing, 32.dp, Color.Black)
                }
            }
        }
    }
}
