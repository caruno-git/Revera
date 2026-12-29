/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Non-locked transition families (smooth fade-out blend, silence removal, fallback fade) for [OrpheonPolicy]. */
internal object OrpheonFallbackPlanners {
    /** A song whose end section really fades: about five seconds from a section, incoming from a section start. */
    fun smooth(ctx: OrpheonContext): List<OrpheonCandidate> {
        val a = ctx.a
        val b = ctx.b
        val t = ctx.t
        val fade = a.fadeOut?.takeIf { it.lengthSec >= t.smoothMinFadeSec }
            ?: return ctx.refuse(SegueLevel.SIMPLE_FADE, SegueCause.NO_CANDIDATE, "no long fade")
        val length = ctx.bounded(t.smoothSec)
            ?: return ctx.refuse(SegueLevel.SIMPLE_FADE, SegueCause.LENGTH_NOT_ALLOWED, "smooth")
        val latest = min(fade.toSec - length / 2, ctx.duration - length)
        val onSection = a.sections.filter { it >= fade.fromSec - t.smoothLeadSec && it >= ctx.exitFloor && it <= latest }
        val places = onSection.ifEmpty { listOf(fade.fromSec).filter { it >= ctx.exitFloor && it <= latest } }
        if (places.isEmpty()) return ctx.refuse(SegueLevel.SIMPLE_FADE, SegueCause.GUARDS, "smooth place")
        val entries = listOf(b.downbeatsSec.firstOrNull { it >= ctx.musicStartB - 0.1 } ?: ctx.musicStartB) +
            b.sections.filter { it > ctx.musicStartB && it <= t.entryUsualSec }
        val out = ArrayList<OrpheonCandidate>()
        for (style in OrpheonStyles.of(OrpheonFamily.SMOOTH, ctx.genre)) {
            for (place in places) for (entry in entries) {
                if (entry + length > b.durationSec) continue
                val weight = style.weight * if (ctx.genre in style.genres) 1.0 else t.genericWeight
                val score = (1 - (if (onSection.isEmpty()) t.costOffSection else 0.0) - t.costLateEntry * entry / t.entryLastSec) * weight
                if (score > t.minScore) {
                    out += OrpheonCandidate(style, place, entry, length, length, 0, 0, score + t.laterBonus * place / ctx.duration)
                }
            }
        }
        return out
    }

    /** The end of the outgoing song, as the music fades into nothing, butted against the next one's start. */
    fun silence(ctx: OrpheonContext): List<OrpheonCandidate> {
        val t = ctx.t
        // A song loud to its last second has no silence to remove: butting is a cut, the fade is kinder.
        val dead = ctx.duration - ctx.a.lastAboveSec(t.silenceTailDb)
        if (dead < t.silenceMinDeadSec) return ctx.refuse(SegueLevel.SIMPLE_FADE, SegueCause.GUARDS, "no dead air")
        val wanted = (dead + t.silenceLeadSec).coerceIn(t.silenceWindowMinSec, t.silenceWindowMaxSec)
        val length = ctx.bounded(wanted)?.takeIf { it in t.silenceWindowMinSec..t.silenceWindowMaxSec }
            ?: return ctx.refuse(SegueLevel.SIMPLE_FADE, SegueCause.LENGTH_NOT_ALLOWED, "silence")
        val place = onBeat(ctx, ctx.duration - length, 0.0)
        if (place < ctx.earliest || place < 0 || ctx.duration - place > ctx.b.durationSec) {
            return ctx.refuse(SegueLevel.SIMPLE_FADE, SegueCause.GUARDS, "silence place")
        }
        val style = OrpheonStyles.of(OrpheonFamily.SILENCE, ctx.genre).first()
        return listOf(OrpheonCandidate(style, place, 0.0, ctx.duration - place, ctx.duration - place, 0, 0, 1.0))
    }

    /**
     * The plain equal-power fade, centred on the end of the outgoing song's body: a quiet outro then plays
     * under the incoming song's start instead of before it. The safety margin gives way before the transition does.
     */
    fun fallback(ctx: OrpheonContext): List<OrpheonCandidate> {
        val t = ctx.t
        val style = OrpheonStyles.of(OrpheonFamily.FALLBACK, ctx.genre).first()
        val entry = max(0.0, ctx.musicStartB - t.fallbackLeadSec)
        fun place(from: Double): OrpheonCandidate? {
            val wanted = ctx.bounded(ctx.r.fadeSec ?: t.fallbackSec) ?: return null
            val at = max(from, min(onBeat(ctx, min(ctx.loudEndA - wanted / 2, ctx.duration - wanted), entry), ctx.duration - wanted))
            val length = minOf(wanted, ctx.duration - at, ctx.b.durationSec - entry)
            if (length < t.fallbackMinSec || !ctx.bounds.contains(length)) return null
            return OrpheonCandidate(style, at, entry, length, length, 0, 0, 1.0)
        }
        val c = place(ctx.earliest) ?: place(ctx.earliestAsked)
            ?: return ctx.refuse(SegueLevel.SIMPLE_FADE, SegueCause.NO_CANDIDATE, "no room")
        return listOf(c)
    }

    /**
     * Fades on the beat: shifts [at] by at most half a beat so the incoming song's first downbeat
     * lands on the outgoing song's pulse. Unchanged without [MixIdea.PHRASED_FADE] or a steady beat.
     */
    private fun onBeat(ctx: OrpheonContext, at: Double, entry: Double): Double {
        if (MixIdea.PHRASED_FADE !in ctx.ideas || ctx.a.beatsSec.size < 8 || ctx.b.downbeatsSec.isEmpty()) return at
        val beat = ctx.beatNear(ctx.a.beatsSec.last()) ?: return at
        val down = ctx.b.downbeatsSec.firstOrNull { it >= ctx.musicStartB - 0.1 && it >= entry } ?: return at
        val lands = at + (down - entry)
        val phase = (lands - ctx.a.beatsSec.last()) / beat
        val off = (phase - Math.rint(phase)) * beat
        return if (abs(off) <= ctx.t.snapMaxBeat * beat && at - off + 1e-6 < ctx.duration) at - off else at
    }
}
