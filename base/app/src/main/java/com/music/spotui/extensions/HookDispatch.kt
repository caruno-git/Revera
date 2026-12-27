package com.music.spotui.extensions

import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.SharedHookSupport
import com.music.spotui.data.api.LyricsExtras
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics

/**
 * The order hooks are asked in, without Android: every extension providing the hook is asked
 * at once (each on its own thread, within its time limit), and the answers are taken in
 * priority order ([Registry.byPriority]: the user's order on the Installed tab, else
 * installation order), so the higher one wins a tie and a slow one never makes a quick one wait
 * longer than its own limit. Delegates concurrent scheduling to [SharedHookSupport].
 */
object HookDispatch {
    suspend fun <C, R : Any> audioSource(candidates: List<C>, ask: suspend (C) -> R?): Pair<C, R>? =
        firstInOrder(candidates, ask)

    /**
     * The first non-null answer in [candidates]' order. Answers behind it are not waited for
     * (they are cancelled); a failure is no answer.
     */
    suspend fun <C, R : Any> firstInOrder(candidates: List<C>, ask: suspend (C) -> R?): Pair<C, R>? =
        SharedHookSupport.firstInOrder(candidates, ask)

    /**
     * The first non-null answer in [candidates]' order, but a slow candidate does not hold back one
     * below it that already answered for longer than [graceMs]: once any answer is in, the ones
     * above it still asking get that long, then the highest answer in hand wins (the rest are
     * cancelled). With every candidate above it done, the answer is taken at once.
     */
    suspend fun <C, R : Any> firstInOrderWithin(candidates: List<C>, graceMs: Long, ask: suspend (C) -> R?): Pair<C, R>? =
        SharedHookSupport.firstInOrderWithin(candidates, graceMs, ask)

    /** The best answer by [rank] (higher is better), ties to the earlier candidate. Waits for all. */
    suspend fun <C, R : Any> bestInOrder(candidates: List<C>, rank: (R) -> Int, ask: suspend (C) -> R?): Pair<C, R>? =
        SharedHookSupport.bestInOrder(candidates, rank, ask)

    /**
     * Every candidate asked at once, the answers handed to [use] in rounds until it takes one
     * (non-null). A round starts once an answer is in, then waits [graceMs] at most for better
     * ones: it starts sooner when the best answer so far fits [bestFit] and every candidate before
     * it has answered. A round holds the answers not tried yet, best [fit] first, ties in
     * [candidates]' order; the answers that come in during [use] make the next round. The
     * candidates still asking are cancelled once [use] takes one or none is left to ask.
     */
    suspend fun <C, R : Any, T : Any> inRounds(
        candidates: List<C>,
        ask: suspend (C) -> R?,
        fit: (R) -> Int,
        bestFit: Int,
        graceMs: (bestSoFar: Int) -> Long,
        use: suspend (List<Pair<C, R>>) -> T?,
    ): T? = SharedHookSupport.inRounds(candidates, ask, fit, bestFit, graceMs, use)
}

/**
 * Lyrics from extensions next to the app's own: the extensions' answer is used when it is at
 * least as good (word by word > line by line > plain text; at the same level, with backing vocals
 * or a duet the other lacks), except against Spotify's own complete lyrics, which stay first at
 * the same level otherwise (they are what the official app shows, with colours).
 */
object LyricsMerge {
    /** Word by word 3, line by line 2, plain text 1. */
    fun level(l: Lyrics): Int = SharedHookSupport.lyricsLevel(l.synced, l.wordSynced)

    /** [level] first; at the same level, backing vocals of their own, then two singers, win the tie. */
    fun rank(l: Lyrics): Int = SharedHookSupport.lyricsRank(l.synced, l.wordSynced, LyricsExtras.hasBacks(l), l.hasDuet)

    /** Whether [own] is Spotify's own, complete lyrics. */
    fun isSpotifyComplete(own: Lyrics?): Boolean = own != null && own.colors != null && own.uncapped

    /** The better of the two; the translations, backing vocals and singers the other one carries are kept when the chosen has none. */
    fun choose(own: Lyrics?, fromExtension: Lyrics?): Lyrics? {
        if (fromExtension == null || fromExtension.isEmpty) return own
        if (own == null || own.isEmpty) return fromExtension
        val keptOwn = LyricsExtras.carry(own, fromExtension)
        val tookTheirs = fromExtension.copy(colors = own.colors).let { LyricsExtras.carry(it, own) }
        val mine = level(own)
        val theirs = level(fromExtension)
        return when {
            theirs > mine -> tookTheirs
            theirs < mine -> keptOwn
            // The same level: the one with backing vocals or a duet, once each has what it could take from the other.
            rank(tookTheirs) != rank(keptOwn) -> if (rank(tookTheirs) > rank(keptOwn)) tookTheirs else keptOwn
            isSpotifyComplete(own) -> keptOwn
            else -> tookTheirs
        }
    }

    /** An extension's checked answer as the app's lyrics. */
    fun toLyrics(r: LyricsResult): Lyrics = toLyrics(r, false)

    fun toLyrics(r: LyricsResult, trustedColors: Boolean): Lyrics = Lyrics(
        lines = r.lines.map { l ->
            LyricLine(
                timeMs = if (r.synced) l.startMs else 0,
                text = l.text,
                words = if (r.synced) l.words?.map { w -> LyricWord(w.startMs, w.endMs ?: 0, w.text) } else null,
                translation = l.translation, romanization = l.romanization, voice = l.voice, background = l.background,
                backgroundWords = if (r.synced) l.backgroundWords?.map { w -> LyricWord(w.startMs, w.endMs ?: 0, w.text) } else null,
            )
        },
        synced = r.synced,
        provider = r.provider,
        translationLanguage = r.translationLanguage,
        language = r.language,
        colors = r.colors?.takeIf { trustedColors }?.let { com.music.spotui.data.entity.LyricsColors(it[0], it[1], it[2]) },
        uncapped = r.uncapped,
    )
}
