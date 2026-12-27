/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Beat-locked candidate enumeration and musical placement scoring for [OrpheonPolicy]. */
internal object OrpheonLockedPlanner {
    fun candidates(ctx: OrpheonContext): List<OrpheonCandidate> {
        val a = ctx.a
        val b = ctx.b
        val r = ctx.r
        val t = ctx.t
        val level = SegueLevel.LOCKED_SHORT
        if (a.confidence.grid < t.minGridConfidence || b.confidence.grid < t.minGridConfidence) {
            return ctx.refuse(level, SegueCause.NO_GRID, "low confidence")
        }
        if (a.downbeatsSec.size <= t.matchBars || b.downbeatsSec.size <= t.matchBars) {
            return ctx.refuse(level, SegueCause.NO_GRID, "too few bars")
        }
        if (a.beatsPerBar != b.beatsPerBar) {
            return ctx.refuse(level, SegueCause.NO_GRID, "bar lengths differ")
        }
        val ratio = ctx.barRatio()
        val gap = if (ctx.barA > 0 && ctx.barB > 0) abs(ln(ctx.barB / ratio / ctx.barA))
        else abs(ln(b.tempoBpm.start * ratio / a.tempoBpm.end))
        val listenerLimit = min(
            (r.maxRatePpm ?: Long.MAX_VALUE).toDouble() / SegueFormat.RATE_NOMINAL,
            if (MixIdea.GENTLE_TEMPO in ctx.ideas) t.gentleMaxRate else Double.MAX_VALUE,
        )
        // One style asked for by name is for listening to it: the pair's own gates do not apply.
        if (ctx.only == null) {
            if (gap > min(ctx.gapLimit(), listenerLimit)) {
                return ctx.refuse(level, SegueCause.TEMPO_OUT_OF_REACH, String.format(Locale.ROOT, "%.1f %%", gap * 100))
            }
            ctx.refusal()?.let { return ctx.refuse(level, SegueCause.GUARDS, it) }
        }
        val first = ctx.firstB
        if (first < 0) return ctx.refuse(level, SegueCause.NO_GRID, "no bar in the music")

        val out = ArrayList<OrpheonCandidate>()
        var noRate = 0
        var noLength = 0
        var noBeat = 0
        var noScore = 0
        val exitsCache = HashMap<Int, List<Int>>()
        val entriesCache = HashMap<Int, IntRange>()
        val stableA = HashMap<Long, Boolean>()
        val stableB = HashMap<Long, Boolean>()

        for (style in OrpheonStyles.of(OrpheonFamily.LOCKED, ctx.genre)) {
            val weight = style.weight * (if (ctx.genre in style.genres) 1.0 else t.genericWeight) * ctx.energyFavour(style, first)
            for (bars in style.bars) {
                if (bars > (r.maxBars ?: Int.MAX_VALUE)) continue
                val barsA = if (ratio == 2.0) bars * 2 else bars
                val barsB = if (ratio == 0.5) bars * 2 else bars
                val outs = exitsCache.getOrPut(barsA) { exits(ctx, barsA) }
                val ins = entriesCache.getOrPut(barsB) { entries(ctx, first, barsB) }
                for (i in outs) for (j in ins) {
                    val spanA = a.downbeatsSec[i + barsA] - a.downbeatsSec[i]
                    val spanB = b.downbeatsSec[j + barsB] - b.downbeatsSec[j]
                    if (spanA <= 0 || spanB <= 0) continue
                    val toOut = spanA / spanB - 1
                    val toIn = spanB / spanA - 1
                    val limitOut = min(if (style.longBlend) t.maxLong else t.outMaxShort, listenerLimit)
                    val limitIn = min(if (style.longBlend) t.maxLong else t.inMaxShort, listenerLimit)
                    if (abs(toOut) > limitOut || abs(toIn) > limitIn) {
                        noRate++
                        continue
                    }
                    val lengthSec = ctx.lengthOf(spanA, spanB, style.rampEnd)
                    if (lengthSec !in style.minSec..style.maxSec || !ctx.bounds.contains(lengthSec)) {
                        noLength++
                        continue
                    }
                    // Matching bars reach back before a short window on the way out, forward after it on the way in.
                    val fromA = a.downbeatsSec[max(0, i + barsA - max(barsA, t.matchBars))]
                    val toB = b.downbeatsSec[min(b.downbeatsSec.lastIndex, j + max(barsB, t.matchBars))]
                    if (!stableA.getOrPut(i.toLong() * 1000 + barsA) { ctx.stable(a, fromA, a.downbeatsSec[i + barsA]) }) {
                        noBeat++
                        continue
                    }
                    if (!stableB.getOrPut(j.toLong() * 1000 + barsB) { ctx.stable(b, b.downbeatsSec[j], toB) }) {
                        noBeat++
                        continue
                    }
                    // Shorter than the listener's mix length: still a candidate, but drawn far less often.
                    val drawWeight = if (lengthSec < (r.fadeSec ?: 0.0)) t.shortWeight else 1.0
                    val tempoShare = max(abs(toOut) / limitOut, abs(toIn) / limitIn)
                    val candidateScore = score(ctx, style, i, barsA, j, barsB, first, spanA, spanB, lengthSec, tempoShare)
                    if (candidateScore > t.minScore) {
                        out += OrpheonCandidate(style, a.downbeatsSec[i], b.downbeatsSec[j], spanA, spanB, bars, barsA, candidateScore, weight * drawWeight)
                    } else {
                        noScore++
                    }
                }
            }
        }
        if (out.isEmpty()) {
            ctx.attempts += SegueAttempt(level, SegueCause.NO_CANDIDATE, "rate $noRate, length $noLength, beat $noBeat, score $noScore")
        }
        // One style asked for by name is for listening to it: the gate does not apply.
        val best = out.maxByOrNull { it.score }
        if (ctx.only == null && best != null && best.score < t.lockMinScore) {
            return ctx.refuse(
                level,
                SegueCause.GUARDS,
                String.format(Locale.ROOT, "unsure %.2f (%s, out %.1f in %.1f)", best.score, best.style.id, best.outSec, best.inSec),
            )
        }
        return out
    }

    /** Bars of the outgoing song a window may start on: half phrases or every bar from [OrpheonContext.exitFloor]. */
    private fun exits(ctx: OrpheonContext, barsA: Int): List<Int> {
        val d = ctx.a.downbeatsSec
        val from = d.indices.firstOrNull { d[it] >= ctx.exitFloor - 1e-6 } ?: return emptyList()
        val hop = if (ctx.t.exitOnPhrase) max(1, ctx.phraseOf(ctx.barA) / 2) else 1
        return (from until d.size - barsA).filter { Math.floorMod(it - ctx.firstA, hop) == 0 }
    }

    /** Bars of the incoming song a window of [barsB] may start on: from [first] up to entryLastSec. */
    private fun entries(ctx: OrpheonContext, first: Int, barsB: Int): IntRange {
        val d = ctx.b.downbeatsSec
        var last = first
        while (last + 1 + barsB < d.size && d[last + 1] <= ctx.t.entryLastSec) last++
        return if (first + barsB < d.size) first..last else IntRange.EMPTY
    }

    private fun score(
        ctx: OrpheonContext,
        style: OrpheonStyle,
        i: Int,
        barsA: Int,
        j: Int,
        barsB: Int,
        first: Int,
        spanA: Double,
        spanB: Double,
        lengthSec: Double,
        tempoShare: Double,
    ): Double {
        val a = ctx.a
        val b = ctx.b
        val t = ctx.t
        val outSec = a.downbeatsSec[i]
        val outEnd = a.downbeatsSec[i + barsA]
        val inSec = b.downbeatsSec[j]
        val inEnd = b.downbeatsSec[j + barsB]
        val tempo = t.costTempo * tempoShare
        val voice = voiceCost(ctx, outSec, outEnd, inSec, inEnd, spanA, spanB)
        val key = ctx.cachedKeyCost
        // The window ends on the last bar line of the song's body: sooner leaves music unplayed, later mixes its tail.
        val bar = spanA / barsA
        val off = (outEnd - ctx.loudEndA) / bar
        var exit = if (off > t.exitSlackBars) t.costExitLate * (off - t.exitSlackBars)
        else t.costExitEarly * min(-off + t.exitSlackBars, t.exitEarlyBars).coerceAtLeast(0.0) / t.exitEarlyBars
        if (outEnd - ctx.musicEndA > bar) exit += t.costPastMusic * ((outEnd - ctx.musicEndA) / (4 * bar)).coerceIn(0.0, 1.0)
        if (a.level(outSec, outEnd) < a.loudness.main - t.quietWindowDb) exit += t.costQuietWindow
        val leaveA = outSec + spanA * style.handover(barsB) / barsB
        val cutStrength = ctx.leadVocalsA.maxStrength {
            it.fromSec < leaveA - OrpheonContext.VOICE_CUT_SEC &&
                it.toSec - leaveA in OrpheonContext.VOICE_LAST_SEC..OrpheonContext.VOICE_LINE_SEC
        }
        val cut = if (cutStrength > 0.0) {
            t.costCutVoice * cutStrength * ((a.confidence.vocals - OrpheonContext.VOICE_GUESSED) / (1 - OrpheonContext.VOICE_GUESSED)).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        // Where the outgoing song is gone, the incoming one must carry the music: left alone while quiet, energy sags.
        val d = b.downbeatsSec
        val hand = j + style.handover(barsB)
        val alone = b.level(d[min(hand, d.lastIndex - 1)], d[min(hand + 2, d.lastIndex)])
        val weak = t.costWeakHandover * ((b.loudness.main - t.dropLoudDb - alone) / t.weakHandoverDb).coerceIn(0.0, 1.0)
        val place = placementCost(ctx, style, j, barsB, first, hand)
        val late = if (inSec > t.entryUsualSec) t.costLateEntry * ((inSec - t.entryUsualSec) / (t.entryLastSec - t.entryUsualSec)).coerceIn(0.0, 1.0) else 0.0
        val length = if (style.targetSec > 0) t.costLength * abs(ln(lengthSec / style.targetSec)) else 0.0
        val cost = tempo + voice + key + exit + cut + weak + place + late + length
        val laterShare = ((outSec - ctx.exitFloor) / max(1.0, ctx.duration - ctx.exitFloor)).coerceIn(0.0, 1.0)
        val totalScore = (1 - cost).coerceAtLeast(0.0) + t.laterBonus * laterShare + t.earlierBonus * (1 - (inSec / t.entryLastSec).coerceIn(0.0, 1.0))
        OrpheonPolicy.trace?.invoke(
            String.format(
                Locale.ROOT,
                "%s|%s %-14s %d bars out %.1f in %.1f score %.3f = 1 - tempo %.2f voice %.2f key %.2f exit %.2f cut %.2f weak %.2f place %.2f late %.2f length %.2f",
                a.audioKey.take(8), b.audioKey.take(8), style.id, barsB, outSec, inSec, totalScore,
                tempo, voice, key, exit, cut, weak, place, late, length,
            ),
        )
        return totalScore
    }

    private fun placementCost(ctx: OrpheonContext, style: OrpheonStyle, j: Int, barsB: Int, first: Int, hand: Int): Double {
        val t = ctx.t
        var place = 0.0
        if (ctx.introB) {
            val fromDrop = hand - ctx.dropB
            place += when {
                fromDrop == 0 -> 0.0
                fromDrop == 1 -> t.costPastDrop
                fromDrop == -1 -> t.costNearDrop
                Math.floorMod(fromDrop, ctx.phraseBars) == 0 -> t.costHalfPhrase
                else -> t.costOffDrop
            }
            val loudUnder = hand - max(j, ctx.dropB)
            if (loudUnder > 0) place += t.costLoudUnder * (loudUnder.toDouble() / ctx.phraseBars).coerceAtMost(1.0)
            if (j > ctx.dropB) place += t.costLaterPhrase * ((j - ctx.dropB).toDouble() / ctx.phraseBars)
        } else {
            val arrival = j + style.arrive.bars(barsB) - first
            place += when {
                arrival % ctx.phraseBars == 0 -> 0.0
                arrival % (ctx.phraseBars / 2) == 0 -> t.costHalfPhrase
                else -> t.costOffPhrase
            }
            val phrase = arrival.toDouble() / ctx.phraseBars
            if (style.arrive == Arrival.START) {
                val quiet = if (first == ctx.firstB) ctx.quietOpeningFirst else ctx.quietOpening(first)
                place += if (arrival == 0) {
                    if (quiet) t.costQuietOpening else 0.0
                } else {
                    t.costLaterPhrase * (phrase - 1).coerceAtLeast(0.0) + if (quiet) 0.0 else t.costSkipOpening
                }
            } else {
                if (j == first) place += t.costNoRunUp
                place += t.costLaterPhrase * (phrase - 1).coerceAtLeast(0.0)
            }
        }
        return place
    }

    /** Incoming lead vocal starting in the window while the outgoing song still has its own lead vocal. */
    private fun voiceCost(
        ctx: OrpheonContext,
        outSec: Double,
        outEnd: Double,
        inSec: Double,
        inEnd: Double,
        spanA: Double,
        spanB: Double,
    ): Double {
        if (ctx.leadVocalsA.isEmpty() || ctx.leadVocalsB.isEmpty()) return 0.0
        val trust = min(ctx.a.confidence.vocals, ctx.b.confidence.vocals)
        var worst = 0.0
        for (v in ctx.leadVocalsB) {
            if (v.toSec <= inSec || v.fromSec >= inEnd) continue
            val already = v.fromSec < inSec
            val atA = outSec + (max(v.fromSec, inSec) - inSec) / spanB * spanA
            val other = ctx.leadVocalsA.maxStrength { it.fromSec < outEnd && it.toSec > atA }.takeIf { it > 0.0 } ?: continue
            worst = max(worst, min(v.strength, other) * if (already) OrpheonContext.VOICE_ALREADY else 1.0)
        }
        return ctx.t.costVoice * worst * trust * if (MixIdea.VOCAL_CLEAR in ctx.ideas) ctx.t.vocalClearFactor else 1.0
    }
}
