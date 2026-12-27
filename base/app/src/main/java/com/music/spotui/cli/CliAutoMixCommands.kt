package com.music.spotui.cli

import android.content.Context
import app.myspoti.automix.segue.MixIdea
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Shared option lists for AutoMix CLI parsing, mutation, and status snapshots. */
internal object CliAutoMixOptions {
    val ON_OFF = listOf("on", "off")
    val ON_NEXT = listOf("cut", "quick", "full")
    val STYLE = listOf("blend", "cut", "fade")
    val LENGTH = listOf("short", "balanced", "long")
    val TEMPO = listOf("strict", "normal", "wide")
    val PULSE = listOf("off", "subtle", "strong")
    val IDEA_WIRES: Set<String> = MixIdea.entries.mapTo(LinkedHashSet()) { it.wire }
}

/** Executes AutoMix CLI commands for [CliReceiver]. */
internal object CliAutoMixCommands {
    suspend fun set(c: CliCommand.AutoMixSet): JsonElement = withContext(Dispatchers.Main) {
        c.on?.let {
            AutoMix.set(it)
            LocalPlayer.autoMixChanged(it)
        }
        JsonPrimitive(LocalPlayer.autoMixState())
    }

    suspend fun segue(c: CliCommand.AutoMixSegue): JsonElement = withContext(Dispatchers.Main) {
        c.on?.let { AutoMix.changeSegue(it) }
        JsonPrimitive(AutoMix.segue)
    }

    suspend fun status(): JsonElement = withContext(Dispatchers.Main) {
        buildJsonObject {
            put("state", LocalPlayer.autoMixState())
            put("journal", JsonArray(AutoMix.journalLines().takeLast(30).map(::JsonPrimitive)))
        }
    }

    suspend fun settings(c: CliCommand.AutoMixSettings): JsonElement = withContext(Dispatchers.Main) {
        applySetting(c.name, c.value)
        snapshot().json()
    }

    suspend fun next(): JsonElement = withContext(Dispatchers.Main) {
        if (SongPlayer.routing) throw CliError("automix.next: account playback is routing")
        if (!LocalPlayer.active.value) throw CliError("automix.next: the local player is not active")
        if (!AutoMix.on) throw CliError("automix.next: AutoMix is off")
        if (!AutoMix.mixOnNext) throw CliError("automix.next: on-next is set to cut")
        // The same route as the player control: SongPlayer delegates local playback to LocalPlayer.next(),
        // which calls mixOnSkip() and prepares the next deck when a transition can be made.
        SongPlayer.next(by = "CLI AutoMix")
        JsonPrimitive(LocalPlayer.autoMixState())
    }

    suspend fun files(ctx: Context, c: CliCommand.AutoMixFiles): JsonElement {
        val all = LocalMusic.tracks(ctx, refresh = true)
        // Each name: a piece of "folder + title" (e.g. "Spotiflaccc/24").
        val picked = c.names.map { name ->
            all.firstOrNull { (it.folder + it.title).contains(name, ignoreCase = true) }
                ?: throw CliError("automix.files: no phone song matches $name")
        }
        return withContext(Dispatchers.Main) {
            LocalPlayer.play(picked, 0, context = "AutoMix test")
            JsonArray(picked.map { JsonPrimitive(it.title) })
        }
    }

    suspend fun seek(c: CliCommand.AutoMixSeek): JsonElement = withContext(Dispatchers.Main) {
        LocalPlayer.seekTo(c.ms)
        JsonNull
    }

    private fun applySetting(name: String?, value: String?) {
        val a = AutoMix
        when (name) {
            null -> Unit
            "enabled" -> {
                val on = value == "on"
                a.set(on)
                LocalPlayer.autoMixChanged(on)
            }
            "segue" -> a.changeSegue(value == "on")
            "orpheon" -> a.changeOrpheon(value == "on")
            "ideas" -> MixIdea.entries.forEach { a.changeIdea(it, value == "on") }
            "session-dj" -> a.changeSessionDj(value == "on")
            "album-order" -> a.changeAlbumOrder(value == "on")
            "podcasts" -> a.changeMixPodcasts(value == "on")
            "harmonic" -> a.changeHarmonic(value == "on")
            "eq" -> a.changeDjEq(value == "on")
            "show" -> a.changeShowInPlayer(value == "on")
            "mobile-data" -> a.changeAnalyzeOnMobileData(value == "on")
            "on-next" -> a.changeNextStyle(CliAutoMixOptions.ON_NEXT.indexOf(value))
            "style" -> a.changeStyle(CliAutoMixOptions.STYLE.indexOf(value))
            "length" -> a.changeMixLength(CliAutoMixOptions.LENGTH.indexOf(value))
            "tempo" -> a.changeTempoRange(CliAutoMixOptions.TEMPO.indexOf(value))
            "pulse" -> a.changePulseLevel(CliAutoMixOptions.PULSE.indexOf(value))
            "duration-min" -> {
                val minSeconds = value?.toIntOrNull()
                    ?: throw CliError("automix.settings: min duration must be 0..90 seconds and not exceed a configured max")
                if (!a.changeDurationBounds(minSeconds, a.maxDurationSeconds)) {
                    throw CliError("automix.settings: min duration must be 0..90 seconds and not exceed a configured max")
                }
            }
            "duration-max" -> {
                val maxSeconds = value?.toIntOrNull()
                    ?: throw CliError("automix.settings: max duration must be 0..90 seconds and at least the configured min; 0 means unlimited")
                if (!a.changeDurationBounds(a.minDurationSeconds, maxSeconds)) {
                    throw CliError("automix.settings: max duration must be 0..90 seconds and at least the configured min; 0 means unlimited")
                }
            }
            "performance-priority" -> a.changePerformancePriority(value == "on")
            else -> MixIdea.parse(name)?.let { a.changeIdea(it, value == "on") }
        }
    }

    private fun snapshot(): AutoMixSettingsSnapshot {
        val a = AutoMix
        return AutoMixSettingsSnapshot(
            enabled = a.on,
            segue = a.segue,
            sessionDj = a.sessionDj,
            albumOrder = a.albumOrder,
            podcasts = a.mixPodcasts,
            harmonic = a.harmonic,
            eq = a.djEq,
            show = a.showInPlayer,
            mobileData = a.analyzeOnMobileData,
            onNext = CliAutoMixOptions.ON_NEXT.getOrElse(a.nextStyle) { "cut" },
            style = CliAutoMixOptions.STYLE.getOrElse(a.style) { "blend" },
            length = CliAutoMixOptions.LENGTH.getOrElse(a.mixLength) { "balanced" },
            tempo = CliAutoMixOptions.TEMPO.getOrElse(a.tempoRange) { "normal" },
            pulse = CliAutoMixOptions.PULSE.getOrElse(a.pulseLevel) { "off" },
            durationMin = a.minDurationSeconds,
            durationMax = a.maxDurationSeconds,
            performancePriority = a.performancePriority,
            orpheon = a.orpheon,
            ideas = MixIdea.entries.associate { it.wire to a.hasIdea(it) },
        )
    }
}
