package com.music.spotui.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlin.math.sign

/**
 * The Classic player as a row of three cards, [the song before, the song playing, the next one]:
 * the background (or the Canvas), the cover and the title go along with a swipe, and the
 * neighbour's come in beside them. The covers' [pager] holds where the swipe is.
 */
@Stable
internal class PlayerCards(val pager: PagerState, previous: SongsModel?, next: SongsModel?) {
    /** The neighbours, held while a swipe is on: the queue can change under it. */
    var previous by mutableStateOf(previous)
        private set
    var next by mutableStateOf(next)
        private set

    /** The song a swipe left for the card the pager rests on, until the pager is back in the middle. */
    var leftSong by mutableStateOf<Int?>(null)
        private set

    /** Goes up with each song that came in by a swipe: its card is on screen already, so nothing fades in. */
    var arrivals = 0
        internal set

    /** Side by side (a tablet, a phone on its side), the cover alone goes with the swipe. */
    var slides by mutableStateOf(true)

    /** Goes up with each neighbour's colour that comes in, for the draws that read [tint]. */
    var tints by mutableIntStateOf(0)

    /** The swipe landed on a neighbour while [songId] was on screen. */
    fun landed(songId: Int) { leftSong = songId }

    /** The song swiped to is the one playing now, and the pager still rests on the neighbour's page. */
    fun arrived(songId: Int): Boolean = leftSong.let { it != null && it != songId }

    /** How far the cards are, in cards: 1 on the next song, -1 on the one before. */
    fun position(): Float = if (slides) pager.currentPage - 1 + pager.currentPageOffsetFraction else 0f

    /** The neighbour of the page [side] (-1, 1). */
    fun neighbour(side: Int): SongsModel? = when (side) { -1 -> previous; 1 -> next; else -> null }

    /** The colour of the cover on the page [side], once known. */
    fun tint(side: Int): Color? = tints.let { neighbour(side)?.coverUri?.let(Palette::cachedFirst) }

    /** Back to the middle page with these neighbours, once no swipe is on (nor one landed that [landed] was not told of). */
    suspend fun settle(previous: SongsModel?, next: SongsModel?) {
        while (true) {
            snapshotFlow { !pager.isScrollInProgress && (pager.currentPage == 1 || leftSong != null) }.first { it }
            try {
                if (pager.currentPage != 1 || pager.currentPageOffsetFraction != 0f) pager.scrollToPage(1)
                break
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive() // A new swipe took the pager: after it, then.
            }
        }
        this.previous = previous
        this.next = next
        leftSong = null
    }
}

/** The cards around the song [songId]. */
@Composable
internal fun rememberPlayerCards(songId: Int, previous: SongsModel?, next: SongsModel?): PlayerCards {
    val pager = rememberPagerState(initialPage = 1, pageCount = { 3 })
    val cards = remember(pager) { PlayerCards(pager, previous, next) }
    remember(songId) { if (cards.arrived(songId)) cards.arrivals++ }
    LaunchedEffect(songId, previous, next, cards.leftSong) {
        // Landed, and the song not there yet: its card stays. One that never comes (nothing before
        // this song, a skip refused) gives the place back to the song playing.
        if (cards.leftSong == songId) delay(LANDING_MAX_MS)
        cards.settle(previous, next)
    }
    NeighbourTint(cards, cards.previous?.coverUri)
    NeighbourTint(cards, cards.next?.coverUri)
    return cards
}

/** The colour of a neighbour's cover, ahead of the swipe; with the data saver on, when one begins. */
@Composable
private fun NeighbourTint(cards: PlayerCards, coverUri: String?) {
    val context = LocalContext.current
    val saving = DataSaver.active
    LaunchedEffect(cards, coverUri, saving) {
        if (coverUri.isNullOrBlank() || Palette.cachedFirst(coverUri) != null) return@LaunchedEffect
        if (saving) snapshotFlow { cards.pager.isScrollInProgress }.first { it }
        Palette().extractFirstColorFromImageUrl(context, coverUri) { cards.tints++ }
    }
}

/**
 * [content] on the card of the song playing, [shift] cards of [cardPx] away, and during a swipe
 * [neighbour] (null: the song is not known) on the card coming in, on the same bottom line.
 */
@Composable
internal fun OnPlayerCards(
    cards: PlayerCards,
    shift: () -> Float,
    cardPx: Float,
    neighbour: @Composable (SongsModel?) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val side by remember(shift) { derivedStateOf { sign(shift()).toInt() } }
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().graphicsLayer { translationX = -shift() * cardPx },
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
        if (side != 0) Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .graphicsLayer { translationX = (side - shift()) * cardPx }
                .clearAndSetSemantics {}, // On its way in only: read out once it is the song playing.
        ) { neighbour(cards.neighbour(side)) }
    }
}

/** The cards' backgrounds: the cover's colour at the top, fading to near-black. */
internal class CardBackdrops {
    private val current = BackdropBrushCache()
    private val neighbour = BackdropBrushCache()

    /** The current card in [top], [shift] cards away, and the one coming in beside it in [neighbourTop]. */
    fun DrawScope.draw(top: Color, shift: Float, neighbourTop: (side: Int) -> Color?) {
        val side = sign(shift).toInt()
        translate(left = -shift * size.width) { drawRect(current.get(top)) }
        if (side != 0) translate(left = (side - shift) * size.width) { drawRect(neighbour.get(neighbourTop(side) ?: top)) }
    }
}

/** The gradient's bottom: near-black with a hint of blue, like the official page. */
private val PLAYER_BASE = Color(0xFF0F1114)

/** Caches the player backdrop gradient across draw frames when the top colour has not changed. */
private class BackdropBrushCache {
    private var lastTop: Color = Color.Unspecified
    private var lastBrush: Brush? = null

    fun get(top: Color): Brush {
        val cached = lastBrush
        if (cached != null && top == lastTop) return cached
        val created = Brush.verticalGradient(
            0f to top,
            0.55f to lerp(top, PLAYER_BASE, 0.40f),
            0.80f to lerp(top, PLAYER_BASE, 0.78f),
            1f to PLAYER_BASE,
        )
        lastTop = top
        lastBrush = created
        return created
    }
}

/** How long a card swiped to waits for its song. */
private const val LANDING_MAX_MS = 3_000L
