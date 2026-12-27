/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.automix

import app.myspoti.automix.DurationBounds
import app.myspoti.automix.MixPlan
import app.myspoti.automix.MixPlanner
import app.myspoti.automix.TrackAnalysis
import app.myspoti.automix.segue.GenreFamily
import app.myspoti.automix.segue.SegueAttempt
import app.myspoti.automix.segue.SegueCause
import app.myspoti.automix.segue.SegueDecision
import app.myspoti.automix.segue.SegueDeck
import app.myspoti.automix.segue.SegueFormat
import app.myspoti.automix.segue.SegueLevel
import app.myspoti.automix.segue.SeguePolicy
import app.myspoti.automix.segue.SegueRequest
import app.myspoti.automix.segue.SegueTuning

/** Maps [AutoMix] listener preferences to [MixPlanner.Settings] and [SeguePolicy] requests. */
internal object AutoMixPlannerBridge {
    /** The tempo gap the Orpheon planner may close when the listener asks for the narrowest range. */
    private const val ORPHEON_NARROW_TEMPO = 0.06

    private fun configuredDurationBounds(): DurationBounds = DurationBounds(
        minSeconds = AutoMix.minDurationSeconds.toDouble(),
        maxSeconds = if (AutoMix.maxDurationSeconds == 0) Double.POSITIVE_INFINITY else AutoMix.maxDurationSeconds.toDouble(),
    )

    fun settings(playbackRate: Double): MixPlanner.Settings = MixPlanner.Settings(
        maxStretch = doubleArrayOf(0.04, 0.12, 0.16)[AutoMix.tempoRange],
        maxSec = if (AutoMix.mixLength == 2) 90.0 else 48.0,
        lengthBias = AutoMix.mixLength - 1,
        style = arrayOf(MixPlan.Style.BLEND, MixPlan.Style.CUT, MixPlan.Style.FADE)[AutoMix.style],
        minBars = intArrayOf(4, 8, 12)[AutoMix.mixLength],
        maxBars = intArrayOf(8, 16, 32)[AutoMix.mixLength],
        keyWeight = if (AutoMix.harmonic) 2.0 else 0.0,
        smoothSec = doubleArrayOf(4.0, 8.0, 14.0)[AutoMix.mixLength],
        filterSec = doubleArrayOf(6.0, 10.0, 14.0)[AutoMix.mixLength],
        djMode = AutoMix.sessionDj,
        durationBounds = configuredDurationBounds().forPlaybackRate(playbackRate),
    )

    fun decide(
        a: TrackAnalysis,
        b: TrackAnalysis,
        earliestExit: Double,
        sameAlbum: Boolean,
        listener: Float,
        genreA: GenreFamily?,
        genreB: GenreFamily?,
    ): SegueDecision {
        val s = settings(playbackRate = listener.toDouble())
        val useOrpheon = AutoMix.orpheon
        val maxRatePpm = if (useOrpheon && AutoMix.tempoRange > 0) null
        else ((if (useOrpheon) ORPHEON_NARROW_TEMPO else s.maxStretch) * 1e6).toLong()
        val decision = SeguePolicy.decide(
            SegueRequest(
                a = a,
                b = b,
                earliestExitUs = (earliestExit * 1e6).toLong(),
                listenerRate = (listener * SegueFormat.RATE_NOMINAL).toLong(),
                maxRatePpm = maxRatePpm,
                maxBars = s.maxBars,
                eq = AutoMix.djEq,
                harmonic = AutoMix.harmonic,
                sameAlbum = sameAlbum,
                durationBounds = configuredDurationBounds(),
                genreA = genreA,
                genreB = genreB,
                minBars = s.minBars,
                fadeSec = doubleArrayOf(6.0, 10.0, 14.0)[AutoMix.mixLength],
                tuning = SegueTuning(
                    planner = if (useOrpheon) SegueTuning.PLANNER_ORPHEON else SegueTuning.PLANNER_COMPACT,
                    ideas = if (useOrpheon) AutoMix.ideas else 0,
                ),
            ),
        )
        val plan = decision.plan ?: return decision
        if (SegueDeck.playable(plan)) return decision
        return SegueDecision(
            SegueLevel.NORMAL,
            null,
            decision.attempts + SegueAttempt(decision.level, SegueCause.INVALID_PLAN, "the engine cannot play it"),
        )
    }
}
