/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.automix.segue

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Plays one side of a plan on that song's samples, in its source time: what it does to a sample is
 * fixed by where the sample is in the song, however long the player's buffers hold it afterwards.
 * Pure Kotlin, so the phone and the desktop render run the same sound. Decides nothing.
 */
class SegueDeck(
    private val plan: SeguePlan,
    private val side: LaneSide,
    private val sampleRate: Int,
    private val channels: Int,
    private val tuning: SegueTuning = SegueTuning(),
) {
    private val s = plan.side(side)
    private val level = curve(Target.LEVEL)
    private val bottom = curve(Target.SHELF_BOTTOM)
    private val core = curve(Target.BAND_CORE)
    private val top = curve(Target.SHELF_TOP)
    private val sweep = curve(Target.SWEEP_HZ)
    private val peak = curve(Target.SWEEP_PEAK)
    private val rise = curve(Target.RISE_HZ)
    private val bassBand = curve(Target.BASS_BAND)
    private val room = curve(Target.SEND_ROOM)
    private val echo = curve(Target.SEND_ECHO)
    private val usesSends = room != null || echo != null
    private val otherSends = plan.lanes.any {
        it.side != side && (it.target == Target.SEND_ROOM || it.target == Target.SEND_ECHO)
    }

    private fun curve(t: Target) = plan.lanes.firstOrNull { it.side == side && it.target == t }?.let(::LaneCurve)

    /** The other song's fader: this side's share of the headroom depends on it. */
    private val otherLevel = plan.lanes.firstOrNull { it.side != side && it.target == Target.LEVEL }?.let(::LaneCurve)

    private val shelfBass = Array(channels) { DeckShapeFilter() }
    private val bellCore = Array(channels) { DeckShapeFilter() }
    private val shelfTop = Array(channels) { DeckShapeFilter() }
    private val svf = Array(channels) { DeckSvf() }
    private val riseSvf = Array(channels) { DeckSvf() }

    /** The isolator: a split at the crossover, then each half once more, for fourth-order bands that sum flat. */
    private val isoSplit = Array(channels) { DeckSvf().also { it.tune(tuning.isolatorHz, sqrt(0.5), sampleRate) } }
    private val isoLow = Array(channels) { DeckSvf().also { it.tune(tuning.isolatorHz, sqrt(0.5), sampleRate) } }
    private val isoHigh = Array(channels) { DeckSvf().also { it.tune(tuning.isolatorHz, sqrt(0.5), sampleRate) } }
    private var isoMix = 0.0
    private var lastBassGain = Double.NaN
    private val isoStep = 1.0 / max(1.0, tuning.isolatorFadeUs * sampleRate / 1e6)
    private val sendCut = Array(channels) { DeckLowCut(tuning.sendLowCutHz, sampleRate) }
    private val echoes = if (echo != null) Array(channels) { DeckDelayLine(frames(plan.echoUs ?: tuning.echoDelayUs)) } else null
    private val rooms = if (room != null) Array(channels) { DeckRoomReverb(tuning, sampleRate) } else null

    private var lastGain = Double.NaN
    private val coreHz = sqrt(tuning.shelfLowHz * tuning.shelfHighHz)
    private var filterMix = 0.0
    private var riseMix = 0.0
    private var holdMix = 0.0
    private val holdStep = 1.0 / max(1.0, tuning.holdRampUs * sampleRate / 1e6)

    /** The plain song, smoothly, whatever the plan says from now on: the other song has stalled. */
    @Volatile var hold: Boolean = false

    /** [hold] has finished its ramp: only the plain song comes out. */
    val holdSettled: Boolean get() = holdMix >= 1.0

    private fun frames(us: Long) = max(1, (us * sampleRate / 1_000_000).toInt())

    private val timeMap = s.ramp?.let { SegueTimeMap(s, plan.span.lengthUs) }

    private val loopPlayer = SegueLoopPlayer(
        loops = if (side == LaneSide.OUTGOING) {
            plan.gestures.filter { it.kind == GestureKind.LOOP }.sortedBy { it.atUs }
        } else {
            emptyList()
        },
        sampleRate = sampleRate,
        channels = channels,
    )

    /** A send's tail outlives the window: both songs are kept under the ceiling until it has rung out. */
    private val tailEnd = tailUs(plan, tuning).let {
        if (it > 0) SegueFormat.T_MAX * (1.0 + it.toDouble() / plan.span.lengthUs) else 0.0
    }

    private val limiter = SegueHeadroomLimiter(
        side = side,
        sampleRate = sampleRate,
        channels = channels,
        tuning = tuning,
        level = level,
        otherLevel = otherLevel,
        usesSends = usesSends,
        otherSends = otherSends,
        tailEnd = tailEnd,
    )

    /** Position on the lanes' 0..1000000 scale of a source position. */
    private fun u(sourceUs: Double): Double =
        if (timeMap != null) timeMap.elapsedUs(sourceUs) / plan.span.lengthUs * SegueFormat.T_MAX
        else (sourceUs - s.anchorUs) * SegueFormat.RATE_NOMINAL / s.ratePpm / plan.span.lengthUs * SegueFormat.T_MAX

    private fun gain(u: Double): Double {
        val l = level ?: return 1.0
        return if (l.isNull(u)) 0.0 else SegueMath.dbToGain(l.value(u))
    }

    /** [x] holds [frames] interleaved frames, changed in place; [sourceUs] is the first frame's place in the song. */
    fun process(x: FloatArray, frames: Int, sourceUs: Long) {
        val block = max(1, tuning.blockFrames)
        var done = 0
        while (done < frames) {
            val n = min(block, frames - done)
            val atUs = sourceUs + done * 1e6 / sampleRate
            if (loopPlayer.active && !hold) loopPlayer.apply(x, done, n, atUs)
            runBlock(x, done, n, u(atUs), u(atUs + n * 1e6 / sampleRate))
            done += n
        }
        if (tuning.headroom.ceiling > 0 && !hold) limiter.limit(x, frames, sourceUs, ::u)
    }

    private fun runBlock(x: FloatArray, from: Int, n: Int, u0: Double, u1: Double) {
        val g1 = gain(u1)
        val g0 = if (lastGain.isNaN()) gain(u0) else lastGain
        val bassDb = bottom?.value(u1) ?: 0.0
        val coreDb = core?.value(u1) ?: 0.0
        val topDb = top?.value(u1) ?: 0.0
        val eqNeutral = bassDb == 0.0 && coreDb == 0.0 && topDb == 0.0
        for (c in 0 until channels) {
            shelfBass[c].lowShelf(tuning.shelfLowHz, bassDb, tuning.shelfQ, sampleRate)
            bellCore[c].bell(coreHz, coreDb, tuning.coreQ, sampleRate)
            shelfTop[c].highShelf(tuning.shelfHighHz, topDb, tuning.shelfQ, sampleRate)
        }
        val hz = sweep?.value(u1) ?: SegueFormat.SWEEP_OPEN_HZ
        val wantFilter = if (hz < SegueFormat.SWEEP_OPEN_HZ * 0.999) 1.0 else 0.0
        val q = sqrt(0.5) * (peak?.value(u1) ?: 1.0)
        if (sweep != null) for (f in svf) f.tune(hz, q, sampleRate)
        val riseHz = rise?.value(u1) ?: SegueFormat.RISE_OPEN_HZ
        val wantRise = if (riseHz > SegueFormat.RISE_OPEN_HZ * 1.001) 1.0 else 0.0
        if (rise != null) for (f in riseSvf) f.tune(riseHz, sqrt(0.5), sampleRate)
        // The isolator is in the chain while its band is anything but whole, faded in and out so the split's phase is never a jump.
        val bassGain1 = bassBand?.let { if (it.isNull(u1)) 1.0 else SegueMath.dbToGain(it.value(u1)) } ?: 1.0
        val bassGain0 = if (lastBassGain.isNaN()) bassGain1 else lastBassGain
        val wantIso = if (bassBand != null && (bassGain1 < 0.999 || bassGain0 < 0.999)) 1.0 else 0.0
        val roomSend0 = room?.value(u0) ?: 0.0
        val roomSend1 = room?.value(u1) ?: 0.0
        val echoSend0 = echo?.value(u0) ?: 0.0
        val echoSend1 = echo?.value(u1) ?: 0.0
        for (i in 0 until n) {
            val p = (i + 1.0) / n
            val gain = g0 + (g1 - g0) * p
            val mix = filterMix + (wantFilter - filterMix) * p
            val riseNow = riseMix + (wantRise - riseMix) * p
            holdMix = if (hold) min(1.0, holdMix + holdStep) else max(0.0, holdMix - holdStep)
            isoMix = if (wantIso > isoMix) min(wantIso, isoMix + isoStep) else max(wantIso, isoMix - isoStep)
            val isoNow = isoMix
            for (c in 0 until channels) {
                val k = (from + i) * channels + c
                val dry = x[k].toDouble()
                var src = dry
                if (bassBand != null) {
                    // Runs all along the lane, so its state is settled when it comes in.
                    val low = isoLow[c].run(isoSplit[c].run(dry))
                    isoHigh[c].run(isoSplit[c].high)
                    val split = (bassGain0 + (bassGain1 - bassGain0) * p) * low + isoHigh[c].high
                    if (isoNow > 0) src = dry + (split - dry) * isoNow
                }
                // Run even at 0 dB, where they return the input exactly, so a band's cut starts from a settled state.
                var y = shelfTop[c].run(bellCore[c].run(shelfBass[c].run(src)))
                if (sweep != null) {
                    val filtered = svf[c].run(y)
                    y += (filtered - y) * mix
                }
                if (rise != null) {
                    riseSvf[c].run(y)
                    y += (riseSvf[c].high - y) * riseNow
                }
                var out = y * gain
                if (usesSends) {
                    // Sends tap the signal before the fader: a tail outlives the song's level.
                    val send = sendCut[c].run(y)
                    echoes?.let { out += it[c].run(send * (echoSend0 + (echoSend1 - echoSend0) * p), tuning.echoFeedback) }
                    rooms?.let { out += it[c].run(send * (roomSend0 + (roomSend1 - roomSend0) * p)) }
                }
                x[k] = (
                    if (holdMix > 0) dry * holdMix + out * (1 - holdMix)
                    else if (gain == 1.0 && eqNeutral && mix == 0.0 && riseNow == 0.0 && isoNow == 0.0 && !usesSends) dry
                    else out
                    ).toFloat()
            }
        }
        lastGain = g1
        filterMix = wantFilter
        riseMix = wantRise
        lastBassGain = bassGain1
    }

    companion object {
        /** What this engine can execute. Anything else is refused and the transition is left to normal playback. */
        fun playable(p: SeguePlan): Boolean =
            p.span.clock == Clock.ELAPSED && p.gestures.all { it.kind == GestureKind.LOOP } && SegueValidator.structural(p).isEmpty()

        /** How long past the window the outgoing song must keep running for its sends to ring out. */
        fun tailUs(p: SeguePlan, t: SegueTuning = SegueTuning()): Long =
            if (p.lanes.any { it.side == LaneSide.OUTGOING && (it.target == Target.SEND_ROOM || it.target == Target.SEND_ECHO) }) t.sendTailUs else 0
    }
}
