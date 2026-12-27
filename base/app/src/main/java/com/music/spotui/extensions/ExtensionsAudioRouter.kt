package com.music.spotui.extensions

import app.myspoti.extensions.Area
import app.myspoti.extensions.AudioQuery
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.PlayAttempt
import app.myspoti.extensions.SettingSection
import app.myspoti.extensions.TrackInfo
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.preferences.LosslessWifiPref
import com.music.spotui.data.preferences.SpotifyAudioSourcePref
import com.music.spotui.di.YtmRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Audio-source hook routing (`audio`, `audioFrom`, built-in YTM and ordered extension groups)
 * with play-attempt accounting and miss caching for [Extensions].
 */
internal object ExtensionsAudioRouter {
    private const val START_AUDIO_MS = 5_000L

    suspend fun audio(
        track: TrackInfo,
        timeoutMs: Long = Extensions.AUDIO_MS,
        ahead: Boolean = false,
        allowWebSource: Boolean = true,
        trackKey: String? = null,
    ): AudioStream? {
        val key = trackKey?.takeIf { it.isNotBlank() }
            ?: OfflineSongKey.ytmKey(track.uri).ifBlank { track.id }
        val order = ExtensionsSourceOrder.audioOrderFor(key)
        val before = BuiltinAudioSources.beforeAccount(order)
        if (before.isEmpty()) return null
        val bypassMiss = TrackSourceOverrides.audioSourceOf(key) != null
        if (!allowWebSource && BuiltinAudioSources.YTM !in before) {
            return extensionAudio(track, timeoutMs, ahead, orderedIds = before, bypassMissCache = bypassMiss)
        }
        for (group in BuiltinAudioSources.groups(order)) {
            val answer = if (group == listOf(BuiltinAudioSources.YTM)) {
                if (!allowWebSource) continue
                builtinAudio(track, ahead)
            } else {
                extensionAudio(track, timeoutMs, ahead, orderedIds = group, bypassMissCache = bypassMiss)
            }
            if (answer != null) return answer
        }
        return null
    }

    private suspend fun builtinAudio(track: TrackInfo, ahead: Boolean = false): AudioStream? {
        val attempt = Extensions.attempts.start(track.id, track.title, ahead)
        val at = System.currentTimeMillis()
        val answer = try {
            withTimeoutOrNull(Extensions.AUDIO_MS) { YtmAudioSource.audio(track) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.d("ytmusic source: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
        val status = if (answer != null) "found" else if (!YtmRuntime.signedIn) "sign-in" else "not-found"
        Extensions.attempts.update(attempt) {
            it.copy(
                asked = listOf(PlayAttempt.Ask(BuiltinAudioSources.YTM, status, System.currentTimeMillis() - at)),
                chosen = answer?.providerId,
                announced = answer?.qualityLabel(),
            )
        }
        return answer
    }

    private suspend fun extensionAudio(
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean,
        orderedIds: List<String>? = null,
        bypassMissCache: Boolean = false,
    ): AudioStream? {
        if (!Extensions.isReady) return null
        val attempt = Extensions.attempts.start(track.id, track.title, ahead)
        if (!bypassMissCache && orderedIds == null && Extensions.misses.skips(track.id, ahead)) {
            AppLog.d("audio: ${track.title}${if (ahead) " (ahead)" else ""} not asked again: no extension had it under a minute ago")
            Extensions.attempts.update(attempt) {
                it.copy(fallback = "Spotify: no extension had it under a minute ago, not asked again")
            }
            return null
        }
        if (!Extensions.audioStarted.isCompleted) {
            val t0 = System.currentTimeMillis()
            val loaded = withTimeoutOrNull(START_AUDIO_MS) { Extensions.audioStarted.await() } != null
            AppLog.d(
                "audio: audio sources not loaded yet, waited ${System.currentTimeMillis() - t0} ms" +
                    if (loaded) "" else " (still loading)",
            )
        }
        val withIsrc = ExtensionsStore.withIsrc(track)
        val noIsrcCold = SpotifyAudioSourcePref.on && withIsrc.isrc.isNullOrBlank() && !MyspotiRuntime.api.ready.value
        if (noIsrcCold && withIsrc.title.isBlank()) {
            Extensions.attempts.update(attempt) { it.copy(fallback = "Spotify: no ISRC yet (Spotify not ready)") }
            return null
        }
        val input = AudioQuery.toJson(withIsrc, ahead)
        ExtensionsProbe.probeStale(Hook.AUDIO_SOURCE)
        val skipped = mutableListOf<PlayAttempt.Ask>()
        Extensions._registry.value.extensions
            .filter { it.enabled && ExtensionsProbe.health.inactive(it.id) && Extensions.runtimes[it.id]?.provides(Hook.AUDIO_SOURCE) == true }
            .forEach {
                val why = "inactive: ${ExtensionsProbe.health.last(it.id)?.detail ?: "no detail"}"
                AppLog.d("audio: ${it.id} skipped ($why)")
                skipped += PlayAttempt.Ask(it.id, Outcome.Skipped().key, 0, why)
            }
        val asked = if (orderedIds != null) {
            orderedIds.mapNotNull { id ->
                val e = Extensions._registry.value.find(id)?.takeIf { it.enabled } ?: return@mapNotNull null
                val rt = Extensions.runtimes[e.id]?.takeIf {
                    it.provides(Hook.AUDIO_SOURCE) && !ExtensionsProbe.health.inactive(e.id)
                } ?: return@mapNotNull null
                val why = ExtensionsHookRouter.cooldownReason(e.id)
                if (why != null) {
                    AppLog.d("audio: ${e.id} skipped (set aside: $why)")
                    skipped += PlayAttempt.Ask(e.id, Outcome.Skipped().key, 0, "set aside: $why")
                    null
                } else e.id to rt
            }
        } else ExtensionsSourceOrder.available(Hook.AUDIO_SOURCE, skipped)
        if (asked.isEmpty()) {
            Extensions.attempts.update(attempt) { it.copy(asked = skipped.toList(), fallback = "Spotify: no source to ask") }
            return null
        }
        val label = "${track.title}${if (ahead) " (ahead)" else ""}"
        AppLog.d("audio: asked ${asked.joinToString { it.first }} for $label")
        val t0 = System.currentTimeMillis()
        val answers = ConcurrentHashMap<String, PlayAttempt.Ask>()

        val found = HookDispatch.audioSource(asked) { (id, rt) ->
            val a = ExtensionsHookRouter.ask(id, rt, Hook.AUDIO_SOURCE, input, timeoutMs, AudioStream::parse)
            if (a.value?.let { !LosslessWifiPref.allows(it) } == true) {
                answers[id] = PlayAttempt.Ask(id, Outcome.Skipped().key, a.ms, "lossless or unknown format outside Wi-Fi")
                return@audioSource null
            }
            answers[id] = PlayAttempt.Ask(id, a.outcome.key, a.ms, detail = a.outcome.detail)
            a.value
        }
        val ms = System.currentTimeMillis() - t0
        val all = skipped + asked.map { (id, _) ->
            answers[id] ?: PlayAttempt.Ask(id, Outcome.Skipped().key, ms, "not needed: another source answered first")
        }
        if (found == null) {
            AppLog.d("audio: no extension had $label ($ms ms)")
            if (orderedIds == null && !noIsrcCold) Extensions.misses.record(track.id, ahead)
            Extensions.attempts.update(attempt) { it.copy(asked = all, fallback = "Spotify: no extension had it") }
            return null
        }
        Extensions.misses.forget(track.id)
        val (c, a) = found
        ExtensionsStore.log(c.first, "audio for ${track.title} ($ms ms)")
        ExtensionsEventWatchers.did(Area.AUDIO, c.first, "Audio of ${track.title} from ${c.second.manifest.name}")
        val own = ExtensionsStore.qualityLine(c.first, SettingSection.PLAYBACK)
        Extensions.attempts.update(attempt) {
            it.copy(asked = all, chosen = c.first, announced = a.qualityLabel(), sourceQuality = own)
        }
        return a.copy(providerId = c.first)
    }

    suspend fun audioFrom(id: String, track: TrackInfo): AudioStream? {
        if (id == BuiltinAudioSources.YTM) return builtinAudio(track)
        if (!Extensions.isReady) return null
        val rt = Extensions.runtimes[id]?.takeIf {
            Extensions._registry.value.find(id)?.enabled == true &&
                it.provides(Hook.AUDIO_SOURCE) && !ExtensionsProbe.health.inactive(id)
        } ?: return null
        val attempt = Extensions.attempts.start(track.id, track.title)
        val picked = "picked in the player for this session"
        ExtensionsHookRouter.cooldownReason(id)?.let { why ->
            Extensions.attempts.update(attempt) {
                it.copy(
                    asked = listOf(PlayAttempt.Ask(id, Outcome.Skipped().key, 0, "set aside: $why")),
                    fallback = "the song goes on where it played",
                )
            }
            return null
        }
        val a = ExtensionsHookRouter.ask(
            id, rt, Hook.AUDIO_SOURCE,
            AudioQuery.toJson(ExtensionsStore.withIsrc(track), false),
            Extensions.AUDIO_MS, AudioStream::parse,
        )
        val asked = listOf(PlayAttempt.Ask(id, a.outcome.key, a.ms, detail = listOfNotNull(picked, a.outcome.detail).joinToString("; ")))
        val found = a.value?.takeIf(LosslessWifiPref::allows) ?: run {
            AppLog.d("audio: $id had no ${track.title} (${a.ms} ms), it goes on where it played")
            Extensions.attempts.update(attempt) { it.copy(asked = asked, fallback = "the song goes on where it played") }
            return null
        }
        Extensions.misses.forget(track.id)
        ExtensionsStore.log(id, "audio for ${track.title} (${a.ms} ms, picked in the player)")
        ExtensionsEventWatchers.did(Area.AUDIO, id, "Audio of ${track.title} from ${rt.manifest.name}")
        val own = ExtensionsStore.qualityLine(id, SettingSection.PLAYBACK)
        Extensions.attempts.update(attempt) {
            it.copy(asked = asked, chosen = id, announced = found.qualityLabel(), sourceQuality = own)
        }
        return found.copy(providerId = id)
    }
}
