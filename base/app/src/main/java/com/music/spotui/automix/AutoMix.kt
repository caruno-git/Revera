/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.automix

import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myspoti.automix.Analyzer
import app.myspoti.automix.MixPlan
import app.myspoti.automix.MixPlanner
import app.myspoti.automix.TrackAnalysis
import app.myspoti.automix.segue.GenreFamily
import app.myspoti.automix.segue.MixIdea
import app.myspoti.automix.segue.SegueDecision
import app.myspoti.engine.BuildConfig
import app.myspoti.host.android.AppLog
import com.music.spotui.cast.CastPlayback
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.data.preferences.applyCrossfade
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer

/**
 * AutoMix: DJ-style transitions between the local player's songs (extension streams, downloads,
 * the phone's files). Spotify songs play in the Web Player, whose audio the app never has.
 *
 * Each song is analysed once in the background (see [Analyzer]) and the result kept in the cache;
 * [planFor] gives the transition between two analysed songs. LocalPlayer plays it (see its AutoMix part).
 */
object AutoMix {
    private const val PREFS = "myspoti_prefs"
    private const val KEY = "automix_on"
    private const val KEY_DURATION_MIN = "automix_duration_min_seconds"
    private const val KEY_DURATION_MAX = "automix_duration_max_seconds"
    private const val KEY_PERFORMANCE_PRIORITY = "automix_performance_priority"

    private fun prefs(): SharedPreferences = Graph.app.getSharedPreferences(PREFS, 0)

    private inline fun editPref(block: SharedPreferences.Editor.() -> Unit) {
        prefs().edit().apply(block).apply()
    }

    private fun loadDurationPair(): Pair<Int, Int> {
        val p = prefs()
        val rawMin = runCatching { p.getInt(KEY_DURATION_MIN, 0) }.getOrDefault(-1)
        val rawMax = runCatching { p.getInt(KEY_DURATION_MAX, 0) }.getOrDefault(-1)
        val pair = normalizeDurationPair(rawMin, rawMax)
        if (pair.first != rawMin || pair.second != rawMax) {
            p.edit().putInt(KEY_DURATION_MIN, pair.first).putInt(KEY_DURATION_MAX, pair.second).apply()
        }
        return pair
    }

    private val initialDurationPair = loadDurationPair()

    // ── Settings (Compose state backed by SharedPreferences) ──

    /** The setting, Compose state (off by default). */
    var on by mutableStateOf(prefs().getBoolean(KEY, false))
        private set

    fun set(value: Boolean) {
        on = value
        if (!value) cancelRequests()
        editPref { putBoolean(KEY, value) }
        // The Spotify songs' fade follows: a short one with AutoMix on (see TransitionPref).
        applyCrossfade(CrossfadePref.seconds)
        journal("AutoMix ${if (value) "on" else "off"}")
    }

    /**
     * What Next does (see LocalPlayer.mixOnSkip): 0 cuts, 1 a quick mix from the next downbeat (B from
     * its start), 2 the real mix (A out on a downbeat or phrase within 4 s, B in at its best entry,
     * 4 bars with the bass swap). The real mix by default; "Mix on Next" turned off before stays a cut.
     */
    var nextStyle by mutableStateOf(prefs().let { p ->
        if (p.contains("automix_next_style")) p.getInt("automix_next_style", 2).coerceIn(0, 2)
        else if (!p.getBoolean("automix_on_next", true)) 0 else 2
    })
        private set

    fun changeNextStyle(value: Int) { nextStyle = value; editPref { putInt("automix_next_style", value) } }

    /** Next mixes at all. */
    val mixOnNext: Boolean get() = nextStyle != 0

    /** No mix between two songs that follow each other on their album. On by default. */
    var albumOrder by mutableStateOf(prefs().getBoolean("automix_album_order", true))
        private set

    fun changeAlbumOrder(value: Boolean) {
        albumOrder = value
        editPref { putBoolean("automix_album_order", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** The mix shown in the player: its stretch on the seek bar, the cover and its glow pulsing with it. On by default. */
    var showInPlayer by mutableStateOf(prefs().getBoolean("automix_show", true))
        private set

    fun changeShowInPlayer(value: Boolean) { showInPlayer = value; editPref { putBoolean("automix_show", value) } }

    /** Mix length: 0 short, 1 as the music says, 2 long. */
    var mixLength by mutableStateOf(prefs().getInt("automix_length", 1).coerceIn(0, 2))
        private set

    fun changeMixLength(value: Int) {
        mixLength = value
        editPref { putInt("automix_length", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** Optional hard bounds on overlap seconds; minimum 0 is automatic and maximum 0 is unlimited. */
    var minDurationSeconds by mutableStateOf(initialDurationPair.first)
        private set
    var maxDurationSeconds by mutableStateOf(initialDurationPair.second)
        private set

    /** Updates the pair atomically so a temporary min > max can never reach the planner. */
    fun changeDurationBounds(minSeconds: Int, maxSeconds: Int): Boolean {
        if (normalizeDurationPair(minSeconds, maxSeconds) != (minSeconds to maxSeconds)) return false
        minDurationSeconds = minSeconds
        maxDurationSeconds = maxSeconds
        editPref { putInt(KEY_DURATION_MIN, minSeconds); putInt(KEY_DURATION_MAX, maxSeconds) }
        LocalPlayer.autoMixSettingsChanged()
        return true
    }

    /** Same planner and signal path, with one analysis worker thread and no third-song prefetch. */
    var performancePriority by mutableStateOf(prefs().getBoolean(KEY_PERFORMANCE_PRIORITY, false))
        private set

    fun changePerformancePriority(value: Boolean) {
        performancePriority = value
        editPref { putBoolean(KEY_PERFORMANCE_PRIORITY, value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** A DJ session may leave at an earlier musical section; independent of overlap length. */
    var sessionDj by mutableStateOf(prefs().getBoolean("automix_session_dj", true))
        private set

    fun changeSessionDj(value: Boolean) {
        sessionDj = value
        editPref { putBoolean("automix_session_dj", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** How far the next song's tempo may be bent to match: 0 strict (4 %), 1 normal (8 %), 2 wide (12 %). */
    var tempoRange by mutableStateOf(prefs().getInt("automix_tempo", 1).coerceIn(0, 2))
        private set

    fun changeTempoRange(value: Int) {
        tempoRange = value
        editPref { putInt("automix_tempo", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** The DJ EQ: the bass swap and the filters (each player's DynamicsProcessing); off, only the volumes move. */
    var djEq by mutableStateOf(prefs().getBoolean("automix_eq", true))
        private set

    fun changeDjEq(value: Boolean) {
        djEq = value
        editPref { putBoolean("automix_eq", value) }
        LocalPlayer.autoMixEqChanged()
    }

    /** How much the player moves with the mix: 0 not at all (the stretch on the bar stays), 1 subtle, 2 strong. */
    var pulseLevel by mutableStateOf(prefs().getInt("automix_pulse", 2).coerceIn(0, 2))
        private set

    fun changePulseLevel(value: Int) { pulseLevel = value; editPref { putInt("automix_pulse", value) } }

    /**
     * The transition style: 0 beat blend (beat-matched where both grids allow, else a cut on the beat
     * or a fade), 1 always a cut on A's downbeat (a fade when A has no grid), 2 always a plain fade.
     */
    var style by mutableStateOf(prefs().getInt("automix_style", 0).coerceIn(0, 2))
        private set

    fun changeStyle(value: Int) {
        style = value
        editPref { putInt("automix_style", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** Harmonic mixing: the songs' keys weigh strongly in the choice of the mix; off, they are ignored. On by default. */
    var harmonic by mutableStateOf(prefs().getBoolean("automix_harmonic", true))
        private set

    fun changeHarmonic(value: Boolean) {
        harmonic = value
        editPref { putBoolean("automix_harmonic", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** Podcast episodes and audiobooks mixed like songs; off (the default), they start and end whole. */
    var mixPodcasts by mutableStateOf(prefs().getBoolean("automix_podcasts", false))
        private set

    fun changeMixPodcasts(value: Boolean) {
        mixPodcasts = value
        editPref { putBoolean("automix_podcasts", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** Extension streams analysed on mobile data too. On by default: off, songs heard on mobile data are not mixed. */
    var analyzeOnMobileData by mutableStateOf(prefs().getBoolean("automix_mobile_data", true))
        private set

    fun changeAnalyzeOnMobileData(value: Boolean) {
        analyzeOnMobileData = value
        editPref { putBoolean("automix_mobile_data", value) }
        if (value) engine.clearMobileDataRefusals()
        LocalPlayer.autoMixSettingsChanged()
    }

    /** The data-plan transitions, in place of the planner; only for the beat blend style. On unless the listener turned them off. */
    var segue by mutableStateOf(prefs().getBoolean("automix_segue", true))
        private set

    fun changeSegue(value: Boolean) {
        segue = value
        editPref { putBoolean("automix_segue", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    val segueActive: Boolean get() = segue && style == 0

    /** The Orpheon planner (on by default), else the compact one it replaces, kept as a way back. */
    var orpheon by mutableStateOf(prefs().getBoolean("automix_orpheon", true))
        private set

    fun changeOrpheon(value: Boolean) {
        orpheon = value
        editPref { putBoolean("automix_orpheon", value) }
        LocalPlayer.autoMixSettingsChanged()
    }

    /** The [MixIdea]s the Orpheon planner plays with, as their bits: each is one switch of the Mix Lab. */
    var ideas by mutableStateOf(prefs().getInt(
        "automix_ideas",
        if (BuildConfig.APPLICATION_ID == "app.revera.automixlab") MixIdea.DEFAULT else 0,
    ))
        private set

    fun hasIdea(idea: MixIdea) = ideas and idea.bit != 0

    fun changeIdea(idea: MixIdea, on: Boolean) {
        ideas = if (on) ideas or idea.bit else ideas and idea.bit.inv()
        editPref { putInt("automix_ideas", ideas) }
        LocalPlayer.autoMixSettingsChanged()
    }

    // ── Planner bridge ──

    fun settings(playbackRate: Double = LocalPlayer.rate().toDouble()): MixPlanner.Settings =
        AutoMixPlannerBridge.settings(playbackRate)

    /** The policy's decision for two analysed songs. The listener's settings may only tighten its limits. */
    fun decide(
        a: TrackAnalysis,
        b: TrackAnalysis,
        earliestExit: Double,
        sameAlbum: Boolean,
        listener: Float,
        genreA: GenreFamily? = null,
        genreB: GenreFamily? = null,
    ): SegueDecision = AutoMixPlannerBridge.decide(a, b, earliestExit, sameAlbum, listener, genreA, genreB)

    fun planFor(a: TrackAnalysis, b: TrackAnalysis): MixPlan? = MixPlanner.planBounded(a, b, settings())

    fun planAfter(a: TrackAnalysis, b: TrackAnalysis, earliestExit: Double): MixPlan? =
        MixPlanner.planAfter(a, b, earliestExit, settings())

    // ── Why a song is not mixed (for the screens) ──

    /** Why the next transition is not an AutoMix one. */
    enum class Reason {
        Off, SpotifyStream, Cast, Podcast, Album, MobileData, Frugal, NotAnalyzed,
    }

    /** The reason LocalPlayer found for the next pair (null: it is mixed, or still being analysed). */
    internal val pairReason = mutableStateOf<Reason?>(null)

    /** Why the song playing does not mix into the next one, null when it does (or will, once analysed). */
    fun whyNot(): Reason? = when {
        !on -> Reason.Off
        CastPlayback.device.value != null || CastPlayback.active -> Reason.Cast
        !LocalPlayer.active.value -> Reason.SpotifyStream
        else -> pairReason.value
    }

    // ── Journal (last lines, for the command line and the stats sheet) ──

    private val lines = ArrayDeque<String>()

    /** Immutable event snapshot for Compose readers; updated only when a journal event arrives. */
    var journalSnapshot by mutableStateOf<List<String>>(emptyList())
        private set

    fun journal(line: String) {
        AppLog.d("automix: $line")
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > 60) lines.removeFirst()
            journalSnapshot = lines.toList()
        }
    }

    fun journalLines(): List<String> = synchronized(lines) { lines.toList() }

    // ── Background analysis & cache (delegated to AutoMixAnalysisEngine) ──

    private val engine = AutoMixAnalysisEngine(
        journal = ::journal,
        performancePriority = { performancePriority },
        analyzeOnMobileData = { analyzeOnMobileData },
    )

    /** Why [uri] has no analysis and will get none for now (null: ready, or under way). */
    fun missing(uri: Uri): Reason? = engine.missing(uri)

    /** The analysis of [uri] if it is ready (memory or cache), else null. */
    fun analysis(uri: Uri): TrackAnalysis? = engine.analysis(uri)

    /** Asks for the analysis of [uris] (the song playing and the next ones); [ready] runs on the worker when done. */
    fun request(uris: List<Uri>, ready: () -> Unit) = engine.request(uris, ready)

    /** Saving energy: app energy/data saver, phone's battery saver, or under 20 % and unplugged. */
    internal fun frugal(): Boolean = engine.frugal()

    /** No file I/O or large manifest hashing on the player/UI thread. */
    fun key(uri: Uri): String = engine.key(uri)

    fun cancelRequests() = engine.cancelRequests()
    fun sourcesChanged() = engine.sourcesChanged()

    /** Off the main thread: every song analysed is dropped (they are analysed again when played). */
    fun clearCache() = engine.clearCache()

    /** The space the analyses take on disk, in bytes (off the main thread). */
    fun cacheBytes(): Long = engine.cacheBytes()
}

/** Invalid persisted pairs recover together to Auto; max=0 means no configured maximum. */
internal fun normalizeDurationPair(minSeconds: Int, maxSeconds: Int): Pair<Int, Int> =
    if (minSeconds !in 0..90 || maxSeconds !in 0..90 || (maxSeconds != 0 && minSeconds > maxSeconds)) 0 to 0
    else minSeconds to maxSeconds
