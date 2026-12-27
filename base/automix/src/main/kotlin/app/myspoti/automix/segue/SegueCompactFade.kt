/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import app.myspoti.automix.DurationBounds
import app.myspoti.automix.MixPlanner
import app.myspoti.automix.TrackAnalysis
import kotlin.math.max
import kotlin.math.min

/** Plain-fade placement and quiet-arrival coverage for the compact segue policy. */
internal object CompactFadePlacement {
    /**
     * Where the outgoing song's music ends for the plain fade: the end of its last bar at least as
     * loud as [CompactTuning.fadeEndDb], moved by [CompactTuning.fadeEndOffsetUs]; a song without
     * bars, or with none that loud, ends with its content.
     */
    fun fadeEnd(a: TrackAnalysis, t: SegueTuning): Double {
        for (i in a.bars - 1 downTo 0) {
            if (a.barDb[i] >= t.compact.fadeEndDb) return a.barEnd(i) + t.compact.fadeEndOffsetUs / 1e6
        }
        return a.contentEnd
    }

    /**
     * The plain fade: centred on the end of the outgoing song's music ([fadeEnd]), cut by the end of
     * its file and never shorter than the floor there; the incoming song starts a little before its
     * first sound.
     */
    fun fadePlace(
        a: TrackAnalysis,
        b: TrackAnalysis,
        t: SegueTuning,
        earliestUs: Long = 0,
        bounds: DurationBounds = DurationBounds(),
        playbackRate: Double = 1.0,
    ): CompactPolicy.FadePlace? {
        if (!bounds.isUnbounded) {
            if (bounds.minUs > bounds.maxUs) return null
            val entry = max(0L, SegueMath.secToUs(b.contentStart) - t.compact.fadeLeadUs)
            val wanted = t.compact.fadeUs.coerceIn(bounds.minUs, bounds.maxUs)
            val start = max(max(0L, earliestUs), min(SegueMath.secToUs(fadeEnd(a, t)) - wanted / 2, SegueMath.secToUs(a.duration) - wanted))
            val length = minOf(wanted, SegueMath.secToUs(a.duration) - start, SegueMath.secToUs(b.duration) - entry)
            return if (bounds.containsUs(length)) {
                coverQuietArrival(a, b, t, earliestUs, bounds, playbackRate, CompactPolicy.FadePlace(start, length, entry))
            } else {
                null
            }
        }
        val durationUs = SegueMath.secToUs(a.duration)
        val endUs = SegueMath.secToUs(fadeEnd(a, t))
        val start = max(max(0L, earliestUs), min(endUs - t.compact.fadeUs / 2, durationUs - t.compact.fadeMinUs))
        val length = min(t.compact.fadeUs, durationUs - start)
        if (length <= 0) return null
        val entry = max(0L, SegueMath.secToUs(b.contentStart) - t.compact.fadeLeadUs)
        if (entry + length > SegueMath.secToUs(b.duration)) return null
        return coverQuietArrival(a, b, t, earliestUs, bounds, playbackRate, CompactPolicy.FadePlace(start, length, entry))
    }

    /**
     * Engineering guards, independent of reference-player measurements: retain the incoming
     * opening, but keep A underneath a clear early rise rather than finish before that rise.
     * A full measured arrival bar must fit in at most 12 listener seconds. No cue or gain changes.
     */
    private fun coverQuietArrival(
        a: TrackAnalysis,
        b: TrackAnalysis,
        t: SegueTuning,
        earliestUs: Long,
        bounds: DurationBounds,
        playbackRate: Double,
        original: CompactPolicy.FadePlace,
    ): CompactPolicy.FadePlace {
        if (b.bars < 3 || !playbackRate.isFinite() || playbackRate <= 0) return original
        val first = (0 until b.bars).firstOrNull { b.barEnd(it) > original.entryUs / 1e6 } ?: return original
        // Extend only to bridge an actual energy deficit while A is still musically present.
        // Already soft endings keep their original fade; use the existing music-end level guard.
        val outgoing = LocalLevels.level(a, original.exitUs / 1e6, (original.exitUs + original.lengthUs) / 1e6) ?: return original
        val opening = LocalLevels.level(b, original.entryUs / 1e6, (original.entryUs + original.lengthUs) / 1e6) ?: return original
        if (outgoing < t.compact.fadeEndDb || outgoing < opening + 12.0) return original
        val initial = b.barDb[first].toDouble()
        val body = MixPlanner.summary(b).loud
        // A substantial quiet opening and a nine-dB rise, sustained for two measured bars.
        if (!initial.isFinite() || initial > body - 12.0) return original
        val limit = min(bounds.maxUs, SegueMath.secToUs(12.0 * playbackRate))
        for (i in first + 1 until b.bars - 1) {
            val target = SegueMath.secToUs(b.barEnd(i)) - original.entryUs
            if (target > limit) break
            val level = b.barDb[i].toDouble()
            val next = b.barDb[i + 1].toDouble()
            if (!level.isFinite() || !next.isFinite() || level < body - 12.0 || next < body - 12.0 ||
                level < initial + 9.0 || next < initial + 9.0
            ) continue
            if (target <= original.lengthUs || !bounds.containsUs(target)) return original
            val end = original.exitUs + original.lengthUs
            val exit = end - target
            if (exit < max(SegueMath.secToUs(a.contentStart), max(0L, earliestUs)) ||
                original.entryUs + target > SegueMath.secToUs(b.duration)
            ) return original
            val overlap = MixPlanner.coVocal(
                a, exit / 1e6, end / 1e6,
                b, original.entryUs / 1e6, (original.entryUs + target) / 1e6,
            )
            if (overlap.total > 0.5) return original
            return CompactPolicy.FadePlace(exit, target, original.entryUs)
        }
        return original
    }
}
