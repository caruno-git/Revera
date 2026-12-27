/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Shared per-pair derived state and musical guards for [OrpheonPolicy]. */
internal class OrpheonContext(
    val a: SongMap,
    val b: SongMap,
    val r: OrpheonRequest,
    val only: String?,
) {
    val all = r.tuning
    val t = all.orpheon
    val bounds = r.durationBounds.forPlaybackRate(r.listenerRate.toDouble() / SegueFormat.RATE_NOMINAL)
    val ideas = MixIdea.of(all.ideas)
    val lanes = OrpheonLanes(all, ideas)
    val attempts = ArrayList<SegueAttempt>()
    val earliestAsked = r.earliestExitUs / 1e6
    val earliest = earliestAsked + t.safetySec
    val duration = a.durationSec
    val exitFloor = max(earliest, duration - max(0.0, min(t.exitLeadSec, (duration - t.exitShortSongSec) / 2)))
    val musicEndA = a.musicEndSec(t.silenceBelowMainDb)
    val musicStartB = b.musicStartSec(t.silenceBelowMainDb)

    /** Where the outgoing song's body ends: where a window should finish. */
    val loudEndA = a.musicEndSec(t.exitLoudDb)

    /** The family whose styles play: one both songs share, the general blends for any other pair. */
    val genre = pairGenre()
    val facts = SegueSideFacts(a.audioKey, a.gridKey, SegueMath.secToUs(a.durationSec)) to
        SegueSideFacts(b.audioKey, b.gridKey, SegueMath.secToUs(b.durationSec))

    /** The bar of each song around the junction: analysers disagree on the tempo more than on the bars. */
    val barA = medianBar(a, max(0, a.downbeatsSec.size - 16), a.downbeatsSec.size)
    val barB = medianBar(b, 0, min(b.downbeatsSec.size, 16))
    val phraseBars = phraseOf(barB)

    val leadVocalsA = a.vocals.filter { it.strength >= VOICE_LEAD }
    val leadVocalsB = b.vocals.filter { it.strength >= VOICE_LEAD }
    val cachedKeyCost = keyCost()
    val firstA = a.downbeatsSec.indexOfFirst { it >= a.musicStartSec(t.silenceBelowMainDb) - 0.1 }.coerceAtLeast(0)
    val firstB = b.downbeatsSec.indexOfFirst { it >= musicStartB - 0.1 }
    val quietOpeningFirst by lazy { if (firstB >= 0) quietOpening(firstB) else false }

    /** The bar of the incoming song's drop: the first one near its main level, the next one too; -1 when none. */
    val dropB: Int = run {
        val d = b.downbeatsSec
        var j = firstB
        if (j < 0) return@run -1
        while (j + 2 < d.size && d[j] <= t.entryLastSec) {
            val loud = b.loudness.main - t.dropLoudDb
            if (b.level(d[j], d[j + 1]) >= loud && b.level(d[j], d[j + 2]) >= loud) return@run j
            j++
        }
        -1
    }

    /** The incoming song has an intro: bars before its drop, clearly quieter than it. */
    val introB = dropB > firstB && b.level(b.downbeatsSec[firstB], b.downbeatsSec[dropB]) <= b.loudness.main - t.dropLoudDb - t.dropRiseDb

    fun refuse(level: SegueLevel, cause: SegueCause, detail: String = ""): List<OrpheonCandidate> {
        attempts += SegueAttempt(level, cause, detail)
        return emptyList()
    }

    fun bounded(wanted: Double): Double? {
        if (bounds.isUnbounded) return wanted
        return wanted.coerceIn(bounds.minSeconds, bounds.maxSeconds).takeIf { bounds.contains(it) }
    }

    /** Elapsed length of a window whose two sides ramp together, as [spanA] and [spanB] say. */
    fun lengthOf(spanA: Double, spanB: Double, rampEnd: Double): Double {
        val c0 = 1.0 / spanA
        val c1 = 1.0 / spanB
        return 1.0 / ((c0 + c1) / 2.0 * rampEnd + c1 * (1.0 - rampEnd))
    }

    /** The outgoing song's beat around [sec], when its beats are steady there; null leaves echo to engine default. */
    fun beatNear(sec: Double): Double? {
        val to = min(sec, a.beatsSec.lastOrNull() ?: return null)
        val bar = a.barSecAt(to)
        if (a.confidence.grid < t.minGridConfidence || !stable(a, to - t.snapBars * bar, to)) return null
        return bar / a.beatsPerBar
    }

    /** Where in [c]'s window a lead vocal of the incoming song starts while the outgoing one still has its own. */
    fun clashAt(c: OrpheonCandidate): Double? {
        if (MixIdea.VOCAL_CLEAR !in ideas) return null
        val outEnd = c.outSec + c.spanA
        val inEnd = c.inSec + c.spanB
        return b.vocals.filter { it.strength >= VOICE_LEAD && it.fromSec < inEnd && it.toSec > c.inSec }.mapNotNull { v ->
            val share = ((max(v.fromSec, c.inSec) - c.inSec) / c.spanB).coerceIn(0.0, 1.0)
            val atA = c.outSec + share * c.spanA
            share.takeIf { a.vocals.any { o -> o.strength >= VOICE_LEAD && o.fromSec < outEnd && o.toSec > atA } }
        }.minOrNull()
    }

    fun stable(s: SongMap, from: Double, to: Double): Boolean =
        s.beatStable(from, to, t.beatMaxIntervalDev, t.beatMaxResidualSec)

    /** Half or double time of the incoming song against the outgoing one, whichever brings the bars closest. */
    fun barRatio(): Double {
        if (barA <= 0 || barB <= 0) return RATIOS.minByOrNull { abs(b.tempoBpm.start * it / a.tempoBpm.end - 1) } ?: 1.0
        return RATIOS.minByOrNull { abs(ln(barB / it / barA)) } ?: 1.0
    }

    /** Bars to a phrase of a song: four, or eight when its bars are short, whichever lasts nearer [OrpheonTuning.phraseSec]. */
    fun phraseOf(bar: Double): Int =
        if (bar > 0 && abs(ln(8 * bar / t.phraseSec)) < abs(ln(4 * bar / t.phraseSec))) 8 else 4

    /** The incoming song's first phrase is a quiet opening: well under its main level, the next one clearly louder. */
    fun quietOpening(first: Int): Boolean {
        val d = b.downbeatsSec
        if (first + 2 * phraseBars >= d.size) return false
        val opening = b.level(d[first], d[first + phraseBars])
        return opening < b.loudness.main - t.openingQuietDb && b.level(d[first + phraseBars], d[first + 2 * phraseBars]) > opening + t.openingRiseDb
    }

    /** Style by energy: quiet openings favour blends, loud-to-loud favours short arrivals. */
    fun energyFavour(style: OrpheonStyle, first: Int): Double {
        if (MixIdea.ENERGY_STYLE !in ideas) return 1.0
        val blend = style.sound == StyleSound.FILTERED || style.sound == StyleSound.REVERB_OUT
        val d = b.downbeatsSec
        val opening = if (first + phraseBars < d.size) b.level(d[first], d[first + phraseBars]) else b.loudness.start
        val quiet = (if (first == firstB) quietOpeningFirst else quietOpening(first)) || opening < b.loudness.main - t.openingQuietDb
        val loud = opening >= b.loudness.main - t.energyLoudDb && a.level(loudEndA - 2 * barA, loudEndA) >= a.loudness.main - t.energyLoudDb
        return when {
            quiet -> if (blend) t.energyFavour else 1.0 / t.energyFavour
            loud -> if (blend) 1.0 / t.energyFavour else t.energyFavour
            else -> 1.0
        }
    }

    /** A hip-hop pair may lock over a wider tempo gap than any other. */
    fun gapLimit(): Double = if (bothHiphop() || !genreSure()) t.lockMaxGap else t.lockMaxGapOther

    /** Why this pair should not lock at all, null when it may. */
    fun refusal(): String? {
        if (!genreSure()) return "acoustic".takeIf { (a.acousticness ?: 0.0) > t.lockMaxAcoustic }
        val hiphop = bothHiphop()
        if ((a.acousticness ?: 0.0) > (if (hiphop) t.lockMaxAcoustic else t.lockMaxAcousticOther)) return "acoustic"
        if (!hiphop && (b.acousticness ?: 0.0) > t.lockMaxAcousticOther) return "acoustic"
        val least = min(danceable(a), danceable(b))
        return "not danceable".takeIf { least < if (hiphop) t.lockMinDanceHiphop else t.lockMinDanceability }
    }

    private fun sure(s: SongMap): Boolean = s.confidence.genre >= t.minGenreConfidence

    private fun pairGenre(): GenreFamily {
        val ga = if (sure(a)) a.genre else GenreFamily.OTHER
        val gb = if (sure(b)) b.genre else GenreFamily.OTHER
        return if (ga == gb) ga else GenreFamily.OTHER
    }

    private fun genreSure(): Boolean = a.confidence.genre >= t.genreGateConfidence && b.confidence.genre >= t.genreGateConfidence

    private fun bothHiphop(): Boolean = a.genre == GenreFamily.HIPHOP && b.genre == GenreFamily.HIPHOP

    private fun danceable(s: SongMap): Double = s.danceability ?: when (s.genre) {
        GenreFamily.DANCE -> t.assumeDance
        GenreFamily.HIPHOP -> t.assumeHiphop
        GenreFamily.POP -> t.assumePop
        GenreFamily.OTHER -> t.assumeOther
    }

    private fun medianBar(s: SongMap, from: Int, to: Int): Double {
        val gaps = (from until to - 1).map { s.downbeatsSec[it + 1] - s.downbeatsSec[it] }.sorted()
        return if (gaps.isEmpty()) 0.0 else gaps[gaps.size / 2]
    }

    /** Keys two or more Camelot numbers apart, scaled by melodicness; unknown counts as half. */
    private fun keyCost(): Double {
        if (!r.harmonic) return 0.0
        val ka = a.key.end ?: return 0.0
        val kb = b.key.start ?: return 0.0
        if (SegueMath.camelotWheelDistance(ka.code, kb.code) < 2) return 0.0
        val melodic = ((a.melodicness ?: UNKNOWN_DESCRIPTOR) + (b.melodicness ?: UNKNOWN_DESCRIPTOR)) / 2
        return t.costKey * melodic * min(a.confidence.key, b.confidence.key)
    }

    companion object {
        private val RATIOS = doubleArrayOf(1.0, 0.5, 2.0)

        /** From this strength a voice counts as a lead. */
        const val VOICE_LEAD = 0.5

        /** Cut-line thresholds for lead vocal protection. */
        const val VOICE_CUT_SEC = 0.5
        const val VOICE_GUESSED = 0.5
        const val VOICE_LAST_SEC = 2.0
        const val VOICE_LINE_SEC = 12.0

        /** A voice already singing when the window starts is less of a surprise than one starting inside it. */
        const val VOICE_ALREADY = 0.6

        /** An optional descriptor that is absent is unknown, not zero. */
        private const val UNKNOWN_DESCRIPTOR = 0.5
    }
}
