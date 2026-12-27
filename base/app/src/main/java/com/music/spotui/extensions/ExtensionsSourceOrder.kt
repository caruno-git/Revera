package com.music.spotui.extensions

import app.myspoti.extensions.Action
import app.myspoti.extensions.Area
import app.myspoti.extensions.Conflicts
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.Hook
import app.myspoti.extensions.Mode
import app.myspoti.extensions.Outcome
import app.myspoti.extensions.PlayAttempt
import app.myspoti.extensions.mode
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.preferences.SpotifyAudioSourcePref
import com.music.spotui.data.preferences.YtmAudioSourcePref
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import kotlinx.coroutines.launch

/**
 * Provider ordering, active exclusive selection, session source override, availability queries,
 * and reactive `Provided` recomputation for [Extensions].
 */
internal object ExtensionsSourceOrder {
    private val SOURCE_HOOKS = setOf(Hook.AUDIO_SOURCE, Hook.DOWNLOAD_SOURCE)

    fun refreshProvided() {
        if (!Extensions.isReady) return
        Extensions.providedBatcher.request()
    }

    fun recomputeProvided() {
        if (!Extensions.isReady) return
        val now = Extensions.Provided(
            audio = providing(Hook.AUDIO_SOURCE).map { it.first },
            download = providing(Hook.DOWNLOAD_SOURCE).map { it.first },
            lyrics = providing(Hook.LYRICS).map { it.first },
            ready = Extensions.started.isCompleted,
            romanize = providing(Hook.LYRICS_ROMANIZE).map { it.first },
            artwork = providing(Hook.ARTWORK).map { it.first },
        )
        if (now == Extensions._provided.value) return
        if (now.audio != Extensions._provided.value.audio || now.download != Extensions._provided.value.download) {
            Extensions.misses.clear()
        }
        Extensions._provided.value = now
        Extensions.providedState.value = now
    }

    fun watchProvided() {
        Extensions.scope.launch {
            var before = Extensions.Provided()
            Extensions._provided.collect { now ->
                if (now != before) {
                    val was = before
                    before = now
                    providersChanged(was, now)
                }
            }
        }
    }

    private fun providersChanged(before: Extensions.Provided, now: Extensions.Provided) {
        AppLog.d(
            "ext: sources now: audio ${now.audio.ifEmpty { "none" }}, downloads ${now.download.ifEmpty { "none" }}, " +
                "lyrics ${now.lyrics.ifEmpty { "none" }}, romanize ${now.romanize.ifEmpty { "none" }}",
        )
        if (now.audio != before.audio && before.ready) {
            val added = now.audio.filter { it !in before.audio }
            Extensions.main.post {
                runCatching { SongPlayer.audioSourcesChanged(added, now.audio.isNotEmpty()) }
                    .onFailure { AppLog.d("audio: sources changed, player not updated: $it") }
            }
        }
        // A romanizer added or gone changes the lyrics as much as a source: they are read again with it.
        if (now.lyrics != before.lyrics || now.romanize != before.romanize) {
            LyricsApi.sourcesChanged(keepFound = !before.ready)
        }
        // Lists kept downloaded skipped their songs for want of a source: synced now.
        if (before.ready && before.download.isEmpty() && now.download.isNotEmpty()) {
            OfflineCollections.refreshAll(Extensions.ctx, force = true)
        }
    }

    /**
     * The running extensions providing [hook], in their area's priority order (a source: in the
     * user's order for it). An exclusive action has one: the user's active choice, else the first.
     */
    fun providing(hook: Hook): List<Pair<String, ExtensionRuntime>> = Extensions._registry.value.let { r ->
        val action = hook.action
        val area = (action?.area ?: Area.OTHER).key
        // A source whose last `status` said it does not answer is skipped: the next one, or Spotify, plays.
        val skip = { id: String -> hook in SOURCE_HOOKS && ExtensionsProbe.health.inactive(id) }
        // A source: the extensions above Spotify only (all of them while Spotify is last).
        val ordered = if (action?.mode == Mode.ORDERED) line(r, action).takeWhile { it != ACCOUNT_SOURCE }.mapNotNull(r::find)
        else r.byPriority(area, r.extensions) { it.id }
        val all = ordered.mapNotNull { e ->
            Extensions.runtimes[e.id]?.takeIf { e.enabled && it.provides(hook) && !skip(e.id) }?.let { e.id to it }
        }
        if (action == null || action.mode != Mode.EXCLUSIVE) all
        else Conflicts.activeFor(all.map { it.first }, r.active[action.key]).let { one -> all.filter { it.first == one } }
    }

    /** [providing] without sources on cooldown; skipped ones are logged and appended to [skipped]. */
    fun available(hook: Hook, skipped: MutableList<PlayAttempt.Ask>? = null): List<Pair<String, ExtensionRuntime>> =
        providing(hook).filter { (id, _) ->
            if (hook == Hook.AUDIO_SOURCE && id == BuiltinExtensions.YTMUSIC_ID) return@filter false
            val why = ExtensionsHookRouter.cooldownReason(id) ?: return@filter true
            AppLog.d("${hook.key}: $id skipped (set aside: $why)")
            skipped?.add(PlayAttempt.Ask(id, Outcome.Skipped().key, 0, "set aside: $why"))
            false
        }

    fun byArea(): Map<Area, List<InstalledExtension>> =
        Areas.group(Extensions._registry.value, ExtensionsStore::manifest)

    fun movePriority(area: Area, id: String, delta: Int) {
        ExtensionsStore.update { r ->
            r.move(area.key, Areas.group(r, ExtensionsStore::manifest).getValue(area).map { it.id }, id, delta)
        }
    }

    fun sources(action: Action): List<InstalledExtension> =
        Extensions._registry.value.let { r -> line(r, action).mapNotNull(r::find) }

    fun sourceLine(action: Action): List<String> = line(Extensions._registry.value, action)

    fun savedSourceLine(action: Action): List<String> = savedLine(Extensions._registry.value, action)

    fun savedLine(r: Registry, action: Action): List<String> {
        val ids = r.extensions.filter { action in ExtensionsStore.manifest(it.id)?.actionSet().orEmpty() }.map { it.id }
        // Spotify playback has its own switch; the library account does not control this row.
        val withAccount = action == Action.AUDIO_SOURCE && SpotifyAudioSourcePref.on
        val base = builtinAudioIds(action, ids)
        return r.bySourceOrder(action.key, Area.AUDIO.key, if (withAccount) base + ACCOUNT_SOURCE else base) { it }
    }

    private fun builtinAudioIds(action: Action, ids: List<String>): List<String> =
        if (action == Action.AUDIO_SOURCE && YtmAudioSourcePref.on) ids + BuiltinAudioSources.YTM else ids

    fun sourceEnabled(r: Registry, id: String): Boolean = when (id) {
        ACCOUNT_SOURCE -> SpotifyAudioSourcePref.on
        BuiltinAudioSources.YTM -> YtmAudioSourcePref.on && YtmRuntime.signedIn
        else -> r.find(id)?.enabled == true
    }

    fun line(r: Registry, action: Action): List<String> {
        val saved = savedLine(r, action)
        if (action != Action.AUDIO_SOURCE) return saved
        return SessionSource.effective(saved, SessionSource.valid(Extensions._sessionSource.value, saved) { sourceEnabled(r, it) })
    }

    fun moveSource(action: Action, id: String, delta: Int) {
        ExtensionsStore.update { r -> r.move(action.key, savedLine(r, action), id, delta) }
        if (action == Action.LYRICS_PROVIDE) {
            Extensions.scope.launch { LyricsApi.sourcesChanged(keepFound = false) }
        }
    }

    fun lyricsOrder(): List<String> = Extensions._registry.value.let { r ->
        savedLine(r, Action.LYRICS_PROVIDE).map { id ->
            if (BuiltinExtensions.isLyrics(id)) id.removePrefix("app.revera.builtin.lyrics.") else "ext:$id"
        }
    }

    fun audioChoices(): List<String> = Extensions._registry.value.let { r ->
        SessionSource.choices(savedLine(r, Action.AUDIO_SOURCE), Extensions._sessionSource.value) { sourceEnabled(r, it) }
    }

    fun audioOrderFor(trackKey: String? = null): List<String> = Extensions._registry.value.let { r ->
        TrackSourceOrder.effectiveAudioOrder(
            saved = savedLine(r, Action.AUDIO_SOURCE),
            sessionLead = Extensions._sessionSource.value,
            trackOverride = trackKey?.let(TrackSourceOverrides::audioSourceOf),
        ) { sourceEnabled(r, it) }
    }

    fun downloadChoices(): List<InstalledExtension> = Extensions._registry.value.let { r ->
        line(r, Action.DOWNLOAD_SOURCE).mapNotNull(r::find).filter { it.enabled && Action.DOWNLOAD_SOURCE.key in it.granted }
    }

    fun setSessionSource(id: String?) {
        val r = Extensions._registry.value
        val lead = id?.let { SessionSource.pick(it, savedLine(r, Action.AUDIO_SOURCE)) { x -> sourceEnabled(r, x) } }
        if (lead == Extensions._sessionSource.value) return
        Extensions._sessionSource.value = lead
        AppLog.d("audio: ${lead?.let { "$it first for this session" } ?: "back to the order of Settings"}")
        refreshProvided()
    }

    fun keepSessionSource(r: Registry) {
        val lead = Extensions._sessionSource.value ?: return
        if (SessionSource.valid(lead, savedLine(r, Action.AUDIO_SOURCE)) { sourceEnabled(r, it) } != null) return
        Extensions._sessionSource.value = null
        AppLog.d("audio: $lead no longer a source, back to the order of Settings")
    }

    fun setActive(action: Action, id: String) {
        ExtensionsStore.update { it.copy(active = it.active + (action.key to id)) }
        ExtensionsStore.log(id, "now active for ${action.key}")
    }

    fun activeFor(action: Action): String? = Extensions._registry.value.let { r ->
        val candidates = action.area?.let { byArea()[it] }.orEmpty()
            .filter { it.enabled && action in ExtensionsStore.manifest(it.id)?.actionSet().orEmpty() }
            .map { it.id }
        Conflicts.activeFor(candidates, r.active[action.key])
    }

    // ── Availability predicates ──

    fun hasLyrics(): Boolean {
        Extensions.providedState.value
        return Extensions.isReady && providing(Hook.LYRICS).any { !BuiltinExtensions.isLyrics(it.first) }
    }

    fun hasRomanizer(): Boolean {
        Extensions.providedState.value
        return Extensions.isReady && providing(Hook.LYRICS_ROMANIZE).isNotEmpty()
    }

    fun hasAudioSource(trackKey: String? = null): Boolean {
        Extensions.providedState.value
        // A Jam member's songs play on the host's device, sent there by Spotify: none through an extension here.
        if (MyspotiRuntime.isStarted && MyspotiRuntime.spotify.jam.member) return false
        val ytmSignedIn = YtmAudioSourcePref.on && YtmRuntime.signedIn
        if (trackKey != null) {
            val before = BuiltinAudioSources.beforeAccount(audioOrderFor(trackKey))
            if (before.isEmpty()) return false
            val ytmReady = BuiltinAudioSources.YTM in before && ytmSignedIn
            val extReady = Extensions.isReady && (
                before.any { id -> id != BuiltinAudioSources.YTM && isActiveAudioExtension(id) } ||
                    (!Extensions.audioStarted.isCompleted && before.any { id ->
                        id != BuiltinAudioSources.YTM &&
                            Extensions._registry.value.find(id)?.let { it.enabled && Action.AUDIO_SOURCE.key in it.granted } == true
                    })
                )
            return ytmReady || extReady
        }
        val anyOverrideEligible = TrackSourceOverrides.hasAnyAudioOverride() && (
            ytmSignedIn || (Extensions.isReady && Extensions._registry.value.extensions.any {
                it.enabled && Action.AUDIO_SOURCE.key in it.granted &&
                    (isRunningActiveAudio(it.id) || !Extensions.audioStarted.isCompleted)
            })
            )
        return builtinAudioEligible() || anyOverrideEligible ||
            (Extensions.isReady && (providing(Hook.AUDIO_SOURCE).isNotEmpty() || startingAudioSource()))
    }

    fun hasExtensionAudioSource(): Boolean =
        Extensions.isReady && (providing(Hook.AUDIO_SOURCE).isNotEmpty() || startingAudioSource())

    private fun builtinAudioEligible(): Boolean =
        YtmAudioSourcePref.on && YtmRuntime.signedIn &&
            BuiltinAudioSources.YTM in BuiltinAudioSources.beforeAccount(sourceLine(Action.AUDIO_SOURCE))

    private fun isActiveAudioExtension(id: String): Boolean =
        Extensions._registry.value.find(id)?.enabled == true && isRunningActiveAudio(id)

    private fun isRunningActiveAudio(id: String): Boolean =
        Extensions.runtimes[id]?.provides(Hook.AUDIO_SOURCE) == true && !ExtensionsProbe.health.inactive(id)

    fun canUseAudioAnswer(id: String?, trackKey: String? = null): Boolean {
        if (id == null) return false
        val before = BuiltinAudioSources.beforeAccount(audioOrderFor(trackKey))
        if (id !in before) return false
        return (id == BuiltinAudioSources.YTM && YtmAudioSourcePref.on && YtmRuntime.signedIn) ||
            isActiveAudioExtension(id)
    }

    fun hasAvailableAudioSource(trackKey: String? = null): Boolean =
        BuiltinAudioSources.beforeAccount(audioOrderFor(trackKey)).any { id ->
            canUseAudioAnswer(id, trackKey) && (id == BuiltinAudioSources.YTM || ExtensionsHookRouter.cooldownReason(id) == null)
        }

    fun audioSourceOn(): Boolean = builtinAudioEligible() ||
        (Extensions.isReady && Extensions._registry.value.extensions.any { it.enabled && Action.AUDIO_SOURCE.key in it.granted })

    private fun startingAudioSource(): Boolean =
        !Extensions.audioStarted.isCompleted &&
            Extensions._registry.value.extensions.any { it.enabled && Action.AUDIO_SOURCE.key in it.granted }

    fun audioSkipped(): String? = Extensions._registry.value.extensions
        .filter { it.enabled && Action.AUDIO_SOURCE.key in it.granted }
        .takeIf { it.isNotEmpty() }
        ?.joinToString { e ->
            when {
                Extensions.runtimes[e.id] == null -> "${e.id} not running"
                ExtensionsProbe.health.inactive(e.id) ->
                    "${e.id} skipped (inactive: ${ExtensionsProbe.health.last(e.id)?.detail ?: "no detail"})"
                else -> "${e.id} not the active one"
            }
        }

    fun hasDownloadSource(): Boolean {
        Extensions.providedState.value
        return Extensions.isReady && (providing(Hook.DOWNLOAD_SOURCE).isNotEmpty() || startingDownloadSource())
    }

    private fun startingDownloadSource(): Boolean =
        !Extensions.started.isCompleted &&
            Extensions._registry.value.extensions.any { it.enabled && Action.DOWNLOAD_SOURCE.key in it.granted }

    fun downloadNotAsked(): List<Pair<String, String>> = Extensions._registry.value.let { r ->
        line(r, Action.DOWNLOAD_SOURCE).mapNotNull(r::find).filter { it.enabled }.mapNotNull { e ->
            val rt = Extensions.runtimes[e.id]
            when {
                rt == null -> "${e.id} still starting".takeIf { Action.DOWNLOAD_SOURCE.key in e.granted }
                rt.provides(Hook.DOWNLOAD_SOURCE) && ExtensionsProbe.health.inactive(e.id) ->
                    "${e.id} inactive: ${ExtensionsProbe.health.last(e.id)?.detail ?: "no detail"}"
                else -> null
            }?.let { e.id to it }
        }
    }
}
