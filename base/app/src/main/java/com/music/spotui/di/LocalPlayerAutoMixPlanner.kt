package com.music.spotui.di

import android.os.Handler
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.myspoti.automix.MixPlan
import app.myspoti.automix.MixPlanner
import app.myspoti.automix.SungSpans
import app.myspoti.automix.TrackAnalysis
import app.myspoti.automix.segue.SeguePolicy
import com.music.spotui.automix.ArtistGenres
import com.music.spotui.automix.AutoMix
import com.music.spotui.automix.MixPreparation
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.local.LocalTrack
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

internal class LocalPlannedMix(
    val fromIndex: Int,
    val toId: String,
    val plan: MixPlan,
    val analysisA: TrackAnalysis? = null,
    val analysisB: TrackAnalysis? = null,
) {
    val provisional: Boolean
        get() = analysisA == null || analysisB == null
}

/**
 * Plans AutoMix transitions (including off-thread segue candidate evaluation, provisional fade
 * fallbacks, and skip transitions) and drives the player's visual [LocalPlayer.MixCue] and beat pulse.
 */
internal class LocalPlayerAutoMixPlanner(
    private val mainHandler: Handler,
    private val dsp: LocalPlayerDspChain,
    private val isActive: () -> Boolean,
    private val mainPlayer: () -> ExoPlayer?,
    private val trackAt: (Int) -> LocalTrack?,
    private val listUri: () -> String,
    private val albumOrderSource: () -> List<LocalTrack>,
    private val spotifyIdOf: (LocalTrack) -> String,
    private val onAnalysisArrived: () -> Unit,
) {
    private class SegueWork(
        val ra: TrackAnalysis,
        val rb: TrackAnalysis,
    ) {
        @Volatile
        var done = false
        var plan: MixPlan? = null
        var note = ""
    }

    private val segueWorker by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "segue-plan").apply { isDaemon = true } }
    }
    private var segueWork: SegueWork? = null

    @Volatile
    var planned: LocalPlannedMix? = null
    private var asking: String? = null
    private var planningPair: Pair<Int, String>? = null
    var preparationFailures: Int = 0
        private set
    var retryDeckAt: Long = 0L
        private set
    private var askedAt: Long = 0L

    /** Analyses for which policy selected plain playback so we do not re-evaluate every tick. */
    private var noMixFor: Pair<TrackAnalysis, TrackAnalysis>? = null

    private val cueState = mutableStateOf<LocalPlayer.MixCue?>(null)
    val mixCue: State<LocalPlayer.MixCue?>
        get() = cueState

    private var cueSongs: Pair<TrackAnalysis?, TrackAnalysis?> = null to null
    private var cuePair = ""
    private val pulseNorms = WeakHashMap<TrackAnalysis, FloatArray>()

    fun whyNot(reason: AutoMix.Reason?) {
        if (AutoMix.pairReason.value != reason) AutoMix.pairReason.value = reason
    }

    /** Podcast episodes and audiobooks are excluded from AutoMix unless "Mix podcasts" is on. */
    fun spoken(a: LocalTrack?, b: LocalTrack?): Boolean =
        !AutoMix.mixPodcasts && (a?.speech == true || b?.speech == true)

    fun resetForTransition() {
        planned = null
        preparationFailures = 0
        planningPair = null
        segueWork = null
    }

    fun resetOnSeek() {
        planned = null
        preparationFailures = 0
        noMixFor = null
        segueWork = null
        // The Orpheon planner restarts from the new position half a second later.
        retryDeckAt = if (AutoMix.orpheon) SystemClock.uptimeMillis() + 500L else 0L
    }

    fun resetOnSettingsChanged() {
        planned = null
        asking = null
        preparationFailures = 0
        retryDeckAt = 0L
        noMixFor = null
        segueWork = null
    }

    fun recordDeckFailure() {
        preparationFailures++
        retryDeckAt = SystemClock.uptimeMillis() + 500L
    }

    fun clearPlanned() {
        planned = null
    }

    fun markNoMixFor(a: TrackAnalysis, b: TrackAnalysis) {
        noMixFor = a to b
    }

    /** Returns the transition plan for the current pair: analysed segue/mix, or a provisional length fade. */
    fun planFor(
        p: ExoPlayer,
        next: Int,
        nextId: String,
        startLead: Double,
        activeMixState: LocalPlayer.MixState?,
    ): MixPlan? {
        val cur = p.currentMediaItemIndex
        val a = trackAt(cur) ?: return null
        val b = trackAt(next) ?: return null
        val pair = cur to nextId
        if (planningPair != pair) {
            planningPair = pair
            planned = null
            preparationFailures = 0
            retryDeckAt = 0L
            noMixFor = null
        }
        // Policies are checked before any cached plan so setting changes apply immediately.
        if (spoken(a, b)) {
            planned = null
            whyNot(AutoMix.Reason.Podcast)
            return null
        }
        if (followsOnAlbum(a, b)) {
            planned = null
            whyNot(AutoMix.Reason.Album)
            return null
        }
        val ahead = "$cur|$nextId|${a.uri}|${b.uri}|${if (next + 1 < p.mediaItemCount) p.getMediaItemAt(next + 1).mediaId else ""}"
        val now = SystemClock.uptimeMillis()
        if (asking != ahead || now - askedAt >= 5_000L) {
            asking = ahead
            askedAt = now
            AutoMix.request(listOfNotNull(a.uri, b.uri, trackAt(next + 1)?.uri)) {
                mainHandler.post {
                    if (isActive() && AutoMix.on) {
                        cuePair = ""
                        onAnalysisArrived()
                    }
                }
            }
        }
        val ra = AutoMix.analysis(a.uri)
        val rb = AutoMix.analysis(b.uri)
        val old = planned?.takeIf { it.fromIndex == cur && it.toId == nextId }
        val enoughLead = old != null && old.plan.exitA * 1000 > p.currentPosition + MixPreparation.MIN_LEAD_MS
        val upgraded = preparationFailures < 2 && old != null && MixPreparation.mayReplacePlan(
            activeMixState?.let { it >= LocalPlayer.MixState.PREROLL } == true,
            old.provisional,
            ra != null && rb != null,
        )
        if (old != null && enoughLead && !upgraded && (old.provisional || (old.analysisA === ra && old.analysisB === rb))) {
            return old.plan
        }
        val refused = (if (ra == null) AutoMix.missing(a.uri) else null)
            ?: (if (rb == null) AutoMix.missing(b.uri) else null)
        whyNot(refused)
        if (ra != null && rb != null && preparationFailures < 2 && noMixFor?.first === ra && noMixFor?.second === rb) {
            return null
        }
        if (ra != null && rb != null && preparationFailures < 2) {
            val earliest = (p.currentPosition + LocalPlayerAutoMixEngine.RUN_UP_MS + startLead + 500) / 1000.0
            if (!segueDecided(a, b, ra, rb, earliest)) return null
            val plan = choosePlan(ra, rb, earliest)?.takeUnless { c ->
                AutoMix.orpheon && c.segue?.let { s -> SeguePolicy.cueMissed(s, p.currentPosition * 1000L) } == true
            }
            if (plan == null) {
                noMixFor = ra to rb
                planned = null
                AutoMix.journal("no transition fits the current constraints")
                whyNot(null)
                return null
            }
            planned = LocalPlannedMix(cur, nextId, plan, ra, rb)
            whyNot(null)
            AutoMix.journal("plan ${a.title} -> ${b.title}: $plan")
            return plan
        }
        val dur = p.duration.takeIf { it > 0 } ?: return null
        if (dur - p.currentPosition > LocalPlayerAutoMixEngine.PREPARE_LEAD_MS + LocalPlayerAutoMixEngine.RUN_UP_MS + 1_000L && preparationFailures < 2) {
            return null
        }
        val settings = AutoMix.settings()
        val bounds = settings.durationBounds
        val bEntry = rb?.contentStart ?: 0.0
        val bAvailable = rb?.let { it.contentEnd - bEntry }
            ?: b.durationMs.takeIf { it > 0 }?.let { it / 1000.0 - bEntry }
            ?: Double.POSITIVE_INFINITY
        val maxLength = minOf(bounds.maxSeconds, settings.maxSec, bAvailable)
        if (bounds.minSeconds > maxLength) {
            planned = null
            return null
        }
        val wantedLength = (if (settings.style == MixPlan.Style.FADE) settings.smoothSec else 6.0)
            .coerceIn(bounds.minSeconds, maxLength)
        val exit = maxOf(dur / 1000.0 - wantedLength, (p.currentPosition + MixPreparation.MIN_LEAD_MS + 300) / 1000.0)
        val length = minOf(wantedLength, dur / 1000.0 - exit, bAvailable)
        if (length < 0.35 || !bounds.contains(length)) {
            planned = null
            return null
        }
        val plan = MixPlan(
            MixPlan.Style.FADE,
            exit,
            bEntry,
            length,
            1.0,
            0,
            0.5,
            0.1,
            1.0,
            0.0,
            if (preparationFailures > 0) "fade: recovering a late deck" else "fade: analysis pending",
        )
        planned = LocalPlannedMix(cur, nextId, plan)
        whyNot(refused ?: if (AutoMix.frugal()) AutoMix.Reason.Frugal else AutoMix.Reason.NotAnalyzed)
        AutoMix.journal("provisional plan ${a.title} -> ${b.title}: $plan")
        return plan
    }

    /** True once [choosePlan] has its segue result for this pair; starts background evaluation on first call. */
    @OptIn(UnstableApi::class)
    fun segueDecided(
        a: LocalTrack,
        b: LocalTrack,
        ra: TrackAnalysis,
        rb: TrackAnalysis,
        earliest: Double,
    ): Boolean {
        if (!AutoMix.segueActive) return true
        segueWork?.takeIf { it.ra === ra && it.rb === rb }?.let { return it.done }
        val album = a.album.trim()
        val sameAlbum = AutoMix.albumOrder && album.isNotEmpty() && !album.equals("<unknown>", true) && album.equals(b.album.trim(), true)
        val chainAheadMs = mainPlayer()?.let { p ->
            dsp.segueStageOf(p)?.takeIf { it.marked }?.let { (it.positionUs / 1000 - p.currentPosition).coerceAtLeast(0) }
        } ?: 0L
        val from = earliest + (chainAheadMs + MixPreparation.SEGUE_ARM_LEAD_MS) / 1000.0
        val listener = dsp.rate()
        val work = SegueWork(ra, rb)
        segueWork = work
        segueWorker.execute {
            try {
                val sungA = sung(a, ra)
                val sungB = sung(b, rb)
                val genreA = ArtistGenres.familyOf(a.uri)
                val genreB = ArtistGenres.familyOf(b.uri)
                val d = AutoMix.decide(sungA, sungB, from, sameAlbum, listener, genreA, genreB)
                val voices = "voices ${if (sungA.voiceKnown) "lyrics" else "estimate"}/${if (sungB.voiceKnown) "lyrics" else "estimate"}"
                work.note = "segue ${d.level} ${d.shape ?: ""} ${d.fingerprint?.take(12) ?: ""} $voices${if (d.attempts.isEmpty()) "" else ": ${d.why}"}"
                work.plan = SeguePolicy.timing(d)
            } catch (e: Exception) {
                work.note = "segue failed: $e"
                work.plan = null
            } finally {
                work.done = true
            }
        }
        return false
    }

    /** Returns the resolved plan for two analysed tracks once [segueDecided] is true. */
    fun choosePlan(ra: TrackAnalysis, rb: TrackAnalysis, earliest: Double): MixPlan? {
        if (!AutoMix.segueActive) return AutoMix.planAfter(ra, rb, earliest)
        val work = segueWork ?: return null
        segueWork = null
        AutoMix.journal(work.note)
        return work.plan
    }

    /** Enriches [analysis] with voice spans from cached timed lyrics when already available. */
    private fun sung(t: LocalTrack, analysis: TrackAnalysis): TrackAnalysis {
        val lyrics = LyricsApi.known(LyricsApi.Track(spotifyIdOf(t), t.title, t.artist, t.album, t.durationMs))
            ?: return analysis.withLearnedVoices()
        val lines = lyrics.lines.map { l ->
            SungSpans.Line(l.timeMs, l.words?.lastOrNull()?.endMs?.takeIf { it > 0 }, l.text.isNotBlank())
        }
        return SungSpans.of(lines, analysis.duration)?.let(analysis::withSung) ?: analysis.withLearnedVoices()
    }

    /** True when [b] immediately follows [a] on the same album (by track number or album context order). */
    private fun followsOnAlbum(a: LocalTrack, b: LocalTrack): Boolean {
        if (!AutoMix.albumOrder) return false
        val x = a.album.trim()
        val y = b.album.trim()
        if (x.isEmpty() || x.equals("<unknown>", true) || !x.equals(y, ignoreCase = true)) return false
        if (a.trackNo > 0 && b.trackNo > 0) {
            val da = a.trackNo / 1000
            val ta = a.trackNo % 1000
            val db = b.trackNo / 1000
            val tb = b.trackNo % 1000
            return (db == da && tb == ta + 1) || (db == da + 1 && tb == 1)
        }
        if (!listUri().startsWith("spotify:album:")) return false
        val order = albumOrderSource()
        val i = order.indexOfFirst { it === a }
        return i >= 0 && order.getOrNull(i + 1) === b
    }

    /** Plans a short Next-skip transition starting from A's current position [posMs]. */
    fun skipPlan(p: ExoPlayer, next: Int, posMs: Long, startLead: Double): MixPlan? {
        val a = trackAt(p.currentMediaItemIndex)?.let { AutoMix.analysis(it.uri) }
        val b = trackAt(next)?.let { AutoMix.analysis(it.uri) }
        val current = AutoMix.settings()
        val s = MixPlanner.Settings(
            maxStretch = maxOf(current.maxStretch, SKIP_MAX_STRETCH),
            maxSec = current.maxSec,
            fadeSec = current.fadeSec,
            lengthBias = current.lengthBias,
            style = current.style,
            minBars = current.minBars,
            maxBars = current.maxBars,
            keyWeight = current.keyWeight,
            smoothSec = current.smoothSec,
            djMode = current.djMode,
            filterSec = current.filterSec,
            durationBounds = current.durationBounds,
        )
        val lead = (LocalPlayerAutoMixEngine.SKIP_RUN_UP_MS + startLead) / 1000.0
        return if (AutoMix.nextStyle == 2) {
            MixPlanner.planSkipFull(a, b, posMs / 1000.0, lead, s)
                ?: MixPlanner.planSkipBounded(a, b, posMs / 1000.0, lead, s)
        } else {
            MixPlanner.planSkipBounded(a, b, posMs / 1000.0, lead, s)
        }
    }

    // ── AutoMix UI cue and beat pulse ──

    fun updateCue(p: ExoPlayer?, activeMix: LocalMixRun?) {
        val run = activeMix?.takeIf { it.state <= LocalPlayer.MixState.MIXING }
        val plan: MixPlan?
        val from: Int
        val to: Int
        if (p == null || !isActive() || (!AutoMix.on && run == null)) {
            cueState.value = null
            return
        }
        if (run != null) {
            plan = run.plan
            to = run.toIndex
            from = if (run.state == LocalPlayer.MixState.MIXING) (to - 1).coerceAtLeast(0) else p.currentMediaItemIndex
        } else {
            val pl = planned?.takeIf {
                it.fromIndex == p.currentMediaItemIndex &&
                    p.nextMediaItemIndex != C.INDEX_UNSET &&
                    it.toId == p.getMediaItemAt(p.nextMediaItemIndex).mediaId
            }
            plan = pl?.plan
            from = p.currentMediaItemIndex
            to = p.nextMediaItemIndex
        }
        if (plan == null) {
            cueState.value = null
            return
        }
        val a = trackAt(from)
        val b = trackAt(to)
        val pair = "${a?.uri}|${b?.uri}"
        if (pair != cuePair) {
            cuePair = pair
            cueSongs = a?.let { AutoMix.analysis(it.uri) } to b?.let { AutoMix.analysis(it.uri) }
        }
        val cue = LocalPlayer.MixCue(
            (plan.exitA * 1000).toLong(),
            (plan.endA * 1000).toLong(),
            (plan.entryB * 1000).toLong(),
            (plan.resumeB * 1000).toLong(),
            plan.style,
            run?.state == LocalPlayer.MixState.MIXING,
            run?.skip == true,
        )
        if (cueState.value != cue) cueState.value = cue
    }

    /** Beat-synced visual pulse 0..1 leading into and spanning an active [LocalPlayer.MixCue]. */
    fun mixPulse(p: ExoPlayer?, activeMix: LocalMixRun?): Float {
        val cue = cueState.value ?: return 0f
        val player = p ?: return 0f
        val (ra, rb) = cueSongs
        if (!cue.mixing) {
            val t = player.currentPosition
            val ahead = ((t - (cue.exitMs - PULSE_LEAD_MS)) / PULSE_LEAD_MS.toFloat()).coerceIn(0f, 1f)
            if (ahead <= 0f) return 0f
            return ahead * ahead * beatPulse(ra, t / 1000.0)
        }
        val run = activeMix ?: return 0f
        val lv = run.plan.levels(run.progress())
        val pa = run.a?.let { beatPulse(ra, it.currentPosition / 1000.0) } ?: 0f
        val pb = beatPulse(rb, player.currentPosition / 1000.0)
        return (lv.gainA.toFloat() * pa + lv.gainB.toFloat() * pb).coerceIn(0f, 1f)
    }

    /** Beat envelope at time [t] (s): 25 ms attack and exponential decay weighted by bar loudness and bass. */
    private fun beatPulse(an: TrackAnalysis?, t: Double): Float {
        if (an == null || an.beats.isEmpty()) {
            return 0.35f + 0.25f * sin(t * PI * 2 / 1.6).toFloat()
        }
        val beats = an.beats
        var lo = 0
        var hi = beats.size - 1
        var i = -1
        while (lo <= hi) {
            val m = (lo + hi) ushr 1
            if (beats[m] <= t) {
                i = m
                lo = m + 1
            } else {
                hi = m - 1
            }
        }
        if (i < 0) return 0f
        val period = if (i + 1 < beats.size) beats[i + 1] - beats[i] else 60.0 / an.bpm.coerceAtLeast(40.0)
        val dt = t - beats[i]
        if (dt > period * 1.5) return 0f
        val env = if (dt < 0.025) dt / 0.025 else exp(-(dt - 0.025) / (period / 3))
        val bar = an.barAt(beats[i])
        if (bar < 0) return (0.5 * env).toFloat()
        val n = pulseNorms.getOrPut(an) {
            fun range(v: FloatArray): Pair<Float, Float> = v.sorted().let { s ->
                if (s.isEmpty()) 0f to 1f else s[s.size / 10] to s[(s.size * 95 / 100).coerceAtMost(s.size - 1)]
            }
            val (l0, l1) = range(an.barDb)
            val (b0, b1) = range(an.barLowDb)
            floatArrayOf(l0, l1, b0, b1)
        }
        fun norm(v: Float, a: Float, b: Float) = if (b - a < 0.5f) 0.6f else ((v - a) / (b - a)).coerceIn(0f, 1f)
        val loud = 0.5f * norm(an.barDb[bar], n[0], n[1]) + 0.5f * norm(an.barLowDb[bar], n[2], n[3])
        val down = abs(an.barStarts[bar] - beats[i]) < period / 4
        return ((0.3f + 0.7f * loud) * (if (down) 1f else 0.7f) * env).toFloat()
    }

    private companion object {
        const val SKIP_MAX_STRETCH = 0.15
        const val PULSE_LEAD_MS = 8_000L
    }
}
