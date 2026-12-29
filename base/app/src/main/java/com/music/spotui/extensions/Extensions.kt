package com.music.spotui.extensions

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import app.myspoti.extensions.Action
import app.myspoti.extensions.ActivityLog
import app.myspoti.extensions.Area
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.AuthResult
import app.myspoti.extensions.Catalog
import app.myspoti.extensions.Clash
import app.myspoti.extensions.Conflicts
import app.myspoti.extensions.DownloadFile
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.ExtensionRuntime
import app.myspoti.extensions.ExtensionStatus
import app.myspoti.extensions.Hook
import app.myspoti.extensions.HookBudgets
import app.myspoti.extensions.LyricsResult
import app.myspoti.extensions.Manifest
import app.myspoti.extensions.MirrorGuard
import app.myspoti.extensions.Origin
import app.myspoti.extensions.PageContent
import app.myspoti.extensions.PlayAttempt
import app.myspoti.extensions.PlayAttempts
import app.myspoti.extensions.RawGrant
import app.myspoti.extensions.SafeNet
import app.myspoti.extensions.SettingSection
import app.myspoti.extensions.Surface
import app.myspoti.extensions.SurfaceGuard
import app.myspoti.extensions.TrackInfo
import app.myspoti.extensions.Welcome
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.Lyrics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Public facade for installed extensions on Android: packages, granted rights, per-extension
 * sandboxes ([ExtensionRuntime]), and the fixed app hook points (lyrics, audio, downloads,
 * blocks, pages, `track` and `playback` events).
 *
 * Files live under `files/extensions/registry.json` and `files/extensions/<id>/`
 * (`package.zip`, `previous.zip`, `staging.zip`, `storage.json`, `settings.json`, `log.txt`).
 * Internal responsibilities are decomposed across [ExtensionsLifecycle], [ExtensionsStore],
 * [ExtensionsSourceOrder], [ExtensionsHookRouter], [ExtensionsEventWatchers], and
 * [ExtensionsAndroidHost].
 */
object Extensions {
    /**
     * No download source had the song and one could not answer now, or was not asked: the song is
     * worth trying again. [sources]: the names of those sources, for the song's row.
     */
    class NotAnswering(
        message: String,
        val sources: List<String> = emptyList(),
        val sourceIds: List<String> = emptyList(),
    ) : IOException(message)

    /** A lyrics hook call. */
    const val LYRICS_MS = HookBudgets.LYRICS
    /** A lyrics-romanize hook call. */
    const val ROMANIZE_MS = HookBudgets.ROMANIZE
    /** An audio-source hook call. */
    const val AUDIO_MS = HookBudgets.AUDIO
    /** An audio-source call for a song the user just picked before falling back to Spotify. */
    const val PICK_AUDIO_MS = 5_000L
    /** A download-source hook call. */
    const val DOWNLOAD_MS = HookBudgets.DOWNLOAD
    /** An `auth` event. */
    internal const val AUTH_MS = HookBudgets.AUTH

    /**
     * The running extensions giving songs' audio, download files, lyrics, romanizations and artwork,
     * in the order they are asked; [ready]: those enabled at launch have all been started.
     */
    data class Provided(
        val audio: List<String> = emptyList(),
        val download: List<String> = emptyList(),
        val lyrics: List<String> = emptyList(),
        val ready: Boolean = false,
        val romanize: List<String> = emptyList(),
        val artwork: List<String> = emptyList(),
    )

    /** One extension's answer for a download: its files, best first as it gave them. */
    class DownloadOffer(val extensionId: String, val name: String, val files: List<DownloadFile>)

    internal lateinit var ctx: Application
    internal lateinit var dir: File
    internal val hasContext: Boolean get() = ::ctx.isInitialized
    internal val main by lazy { Handler(Looper.getMainLooper()) }
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal val _registry = MutableStateFlow(Registry())
    val registry: StateFlow<Registry> = _registry.asStateFlow()

    /** The last failure of each extension, for its page. */
    internal val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()

    /** Bumped when an extension's log gets a line, so an open log view reads it again. */
    val logTick = MutableStateFlow(0L)

    internal val _provided = MutableStateFlow(Provided())
    internal val providedState = mutableStateOf(Provided())
    internal val providedBatcher = ProvidedRefreshBatcher { ExtensionsSourceOrder.recomputeProvided() }

    internal val runtimes = ConcurrentHashMap<String, ExtensionRuntime>()
    internal val packages = ConcurrentHashMap<String, ExtensionPackage>()
    internal val misses = AudioMisses()

    internal val started = CompletableDeferred<Unit>()
    internal val audioStarted = CompletableDeferred<Unit>()
    internal val builtinsStarted = CompletableDeferred<Unit>()

    internal val _sessionSource = MutableStateFlow<String?>(null)
    /** Audio source placed first for this session (in memory only, cleared on restart). */
    val sessionSource: StateFlow<String?> = _sessionSource.asStateFlow()

    /** The host's rules for silent Spotify mirroring; fed local player state. */
    val mirror = MirrorGuard()
    /** Name of the extension keeping Spotify muted now. */
    val mirrorBy = MutableStateFlow<String?>(null)

    /** The last things extensions did, per area (the Installed tab's activity). */
    val activity = ActivityLog()

    /** Protected surfaces on screen (support, update, install, confirmations, report, about). */
    val guard: SurfaceGuard get() = SurfaceGuard.app

    /** An extension the arbiter suspended (it fought another over playback). */
    val suspendedNotice = MutableStateFlow<Pair<String, String>?>(null)

    /** An extension just installed for the first time, and its welcome (`welcome` in manifest). */
    val welcome = MutableStateFlow<Pair<String, Welcome>?>(null)

    /** Bumped when an extension asks for its blocks to be asked again (`myspoti.ui.refresh`). */
    val blocksTick = MutableStateFlow(0L)

    val artworkProviders: StateFlow<Provided> get() = _provided

    /** The last [PlayAttempt]s through the extensions (20), for "Why this source?" and diagnostics. */
    val attempts = PlayAttempts(capacity = 20)

    internal val _signIns = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Extensions whose source requested sign-in, with optional detail text. */
    val signIns: StateFlow<Map<String, String>> = _signIns.asStateFlow()

    internal val _statuses = MutableStateFlow<Map<String, ExtensionStatus>>(emptyMap())
    /** Inactive extensions and what their `status` hook reported. */
    val statuses: StateFlow<Map<String, ExtensionStatus>> = _statuses.asStateFlow()

    val isReady: Boolean get() = ::dir.isInitialized

    fun init(application: Application) = ExtensionsLifecycle.init(application)

    // ── Writes allowed for good ──

    fun addRawGrant(id: String, g: RawGrant) = ExtensionsStore.addRawGrant(id, g)

    fun revokeRawGrant(id: String, g: RawGrant) = ExtensionsStore.revokeRawGrant(id, g)

    // ── Installed extensions ──

    fun manifest(id: String): Manifest? = ExtensionsStore.manifest(id)

    fun pkg(id: String): ExtensionPackage? = ExtensionsStore.pkg(id)

    fun language(): String = ExtensionsStore.language()

    fun isRunning(id: String): Boolean = runtimes.containsKey(id)

    fun plan(p: ExtensionPackage): InstallPlan = ExtensionsLifecycle.plan(p)

    fun clashes(m: Manifest): List<Clash> = ExtensionsLifecycle.clashes(m)

    suspend fun install(
        zip: ByteArray,
        supplied: ExtensionPackage,
        granted: Set<String>,
        source: String,
        clashes: List<Clash> = emptyList(),
        keepNew: (Clash) -> Boolean = { true },
        noticeAccepted: Boolean = true,
        origin: Origin? = null,
        accepted: Boolean = true,
    ) = ExtensionsLifecycle.install(zip, supplied, granted, source, clashes, keepNew, noticeAccepted, origin, accepted)

    suspend fun uninstall(id: String) = ExtensionsLifecycle.uninstall(id)

    fun setEnabled(
        id: String,
        on: Boolean,
        clashes: List<Clash> = emptyList(),
        keepNew: (Clash) -> Boolean = { true },
    ): Job = ExtensionsLifecycle.setEnabled(id, on, clashes, keepNew)

    suspend fun acceptAll(id: String) = ExtensionsLifecycle.acceptAll(id)

    // ── Settings & logs ──

    fun settingValues(id: String): Map<String, String> = ExtensionsStore.settingValues(id)

    fun setSetting(id: String, key: String, json: String?) = ExtensionsStore.setSetting(id, key, json)

    fun networkChanged() = ExtensionsStore.networkChanged()

    fun sectionPlacement(section: SettingSection): SectionPlacement? = ExtensionsStore.sectionPlacement(section)

    fun qualityLine(id: String?, section: SettingSection): String? = ExtensionsStore.qualityLine(id, section)

    fun pressSetting(id: String, key: String) = ExtensionsStore.pressSetting(id, key)

    fun logLines(id: String): List<String> = ExtensionsStore.logLines(id)

    fun clearLog(id: String) = ExtensionsStore.clearLog(id)

    // ── Priority & source ordering ──

    fun byArea(): Map<Area, List<InstalledExtension>> = ExtensionsSourceOrder.byArea()

    fun movePriority(area: Area, id: String, delta: Int) = ExtensionsSourceOrder.movePriority(area, id, delta)

    fun sources(action: Action): List<InstalledExtension> = ExtensionsSourceOrder.sources(action)

    fun sourceLine(action: Action): List<String> = ExtensionsSourceOrder.sourceLine(action)

    fun savedSourceLine(action: Action): List<String> = ExtensionsSourceOrder.savedSourceLine(action)

    fun moveSource(action: Action, id: String, delta: Int) = ExtensionsSourceOrder.moveSource(action, id, delta)

    fun lyricsOrder(): List<String> = ExtensionsSourceOrder.lyricsOrder()

    fun audioChoices(): List<String> = ExtensionsSourceOrder.audioChoices()

    fun audioOrderFor(trackKey: String? = null): List<String> = ExtensionsSourceOrder.audioOrderFor(trackKey)

    fun downloadChoices(): List<InstalledExtension> = ExtensionsSourceOrder.downloadChoices()

    fun setSessionSource(id: String?) = ExtensionsSourceOrder.setSessionSource(id)

    fun setActive(action: Action, id: String) = ExtensionsSourceOrder.setActive(action, id)

    fun activeFor(action: Action): String? = ExtensionsSourceOrder.activeFor(action)

    // ── Silent Spotify mirror & playback arbiter ──

    fun mirrorTick(localPlaying: Boolean, trackUri: String?) = ExtensionsEventWatchers.mirrorTick(localPlaying, trackUri)

    fun mirrorReset(reason: String) = ExtensionsEventWatchers.mirrorReset(reason)

    internal fun mirrorStartedBy(id: String) = ExtensionsEventWatchers.mirrorStartedBy(id)

    internal fun mirrorEndedBy(id: String) = ExtensionsEventWatchers.mirrorEndedBy(id)

    fun resumePlayback(id: String) = ExtensionsEventWatchers.resumePlayback(id)

    // ── Blocks, pages & taps ──

    suspend fun blocks(hook: Hook, surface: Surface, input: String): Conflicts.Shown<String> =
        ExtensionsHookRouter.blocks(hook, surface, input)

    fun tap(id: String, surface: Surface, action: String, context: String) =
        ExtensionsHookRouter.tap(id, surface, action, context)

    suspend fun page(id: String): PageContent? = ExtensionsHookRouter.page(id)

    fun attachPage(id: String, sink: ((String) -> Unit)?) = ExtensionsHookRouter.attachPage(id, sink)

    fun pageMessage(id: String, data: String) = ExtensionsHookRouter.pageMessage(id, data)

    fun hasPage(id: String): Boolean = ExtensionsHookRouter.hasPage(id)

    // ── Provider availability & status ──

    fun hasLyrics(): Boolean = ExtensionsSourceOrder.hasLyrics()

    fun hasRomanizer(): Boolean = ExtensionsSourceOrder.hasRomanizer()

    fun hasAudioSource(trackKey: String? = null): Boolean = ExtensionsSourceOrder.hasAudioSource(trackKey)

    fun hasExtensionAudioSource(): Boolean = ExtensionsSourceOrder.hasExtensionAudioSource()

    internal fun canUseAudioAnswer(id: String?, trackKey: String? = null): Boolean =
        ExtensionsSourceOrder.canUseAudioAnswer(id, trackKey)

    fun hasAvailableAudioSource(trackKey: String? = null): Boolean =
        ExtensionsSourceOrder.hasAvailableAudioSource(trackKey)

    fun starting(): Boolean = !audioStarted.isCompleted

    suspend fun awaitStarted(ms: Long): Boolean = audioStarted.isCompleted || withTimeoutOrNull(ms) { audioStarted.await() } != null

    fun audioSourceOn(): Boolean = ExtensionsSourceOrder.audioSourceOn()

    fun audioSkipped(): String? = ExtensionsSourceOrder.audioSkipped()

    fun statusOf(id: String): ExtensionStatus? = ExtensionsProbe.statusOf(id)

    fun hasDownloadSource(): Boolean = ExtensionsSourceOrder.hasDownloadSource()

    // ── Downloads, artwork, lyrics, romanization & audio hooks ──

    suspend fun <T : Any> download(
        track: TrackInfo,
        quality: String,
        fit: (List<DownloadFile>) -> Int,
        bestFit: Int,
        graceMs: (bestSoFar: Int) -> Long,
        preferredSourceId: String? = null,
        use: suspend (List<DownloadOffer>) -> T?,
    ): T? = ExtensionsHookRouter.download(track, quality, fit, bestFit, graceMs, preferredSourceId, use)

    fun downloaded(extensionId: String, title: String) = ExtensionsHookRouter.downloaded(extensionId, title)

    suspend fun artwork(input: String): String? = ExtensionsHookRouter.artwork(input)

    suspend fun lyrics(track: TrackInfo): Lyrics? = ExtensionsHookRouter.lyrics(track)

    suspend fun romanize(track: TrackInfo, language: String?, lines: Map<Int, String>): Map<Int, String> =
        ExtensionsHookRouter.romanize(track, language, lines)

    suspend fun audio(
        track: TrackInfo,
        timeoutMs: Long = AUDIO_MS,
        ahead: Boolean = false,
        allowWebSource: Boolean = true,
        trackKey: String? = null,
    ): AudioStream? = ExtensionsAudioRouter.audio(track, timeoutMs, ahead, allowWebSource, trackKey)

    suspend fun audioFrom(id: String, track: TrackInfo): AudioStream? = ExtensionsAudioRouter.audioFrom(id, track)

    fun noteAttempt(trackId: String?, change: (PlayAttempt) -> PlayAttempt) {
        if (!trackId.isNullOrBlank()) runCatching { attempts.updateLatest(trackId, change) }
    }

    fun missedLately(trackId: String): Boolean = misses.skips(trackId, ahead = false)

    fun forgetAudioMiss(trackId: String) = misses.forget(trackId)

    fun streamingPolicyChanged() {
        misses.clear()
        ExtensionsSourceOrder.refreshProvided()
    }

    /** For the player's loading thread (never the main one). */
    fun audioBlocking(track: TrackInfo, ahead: Boolean = false): AudioStream? =
        kotlinx.coroutines.runBlocking(Dispatchers.IO) { audio(track, ahead = ahead) }

    fun dismissSignIn(id: String) = ExtensionsHookRouter.dismissSignIn(id)

    fun skipAsked(direction: String) = ExtensionsEventWatchers.skipAsked(direction)

    fun currentTrack(): TrackInfo? = ExtensionsEventWatchers.currentTrack()

    fun trackInfo(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        cover: String?,
        uri: String? = null,
    ): TrackInfo = ExtensionsEventWatchers.trackInfo(trackId, title, artist, album, durationMs, cover, uri)

    // ── Repositories ──

    fun addRepository(url: String) = ExtensionsStore.addRepository(url)

    fun removeRepository(url: String) = ExtensionsStore.removeRepository(url)

    suspend fun catalog(url: String, fresh: Boolean = false): Catalog = ExtensionsStore.catalog(url, fresh)

    suspend fun fetch(indexUrl: String, entry: Catalog.Entry): ExtensionUpdates.Fetched =
        ExtensionsStore.fetch(indexUrl, entry)

    suspend fun download(indexUrl: String, entry: Catalog.Entry): Pair<ByteArray, ExtensionPackage> =
        ExtensionsStore.download(indexUrl, entry)

    suspend fun downloadPackage(url: String): Pair<ByteArray, ExtensionPackage> =
        ExtensionsStore.downloadPackage(url)

    // ── Sandbox lifecycle & storage internals ──

    internal fun start(asked: InstalledExtension, probe: Boolean = true) = ExtensionsLifecycle.start(asked, probe)

    internal fun stop(id: String) = ExtensionsLifecycle.stop(id)

    internal fun authDone(id: String, result: AuthResult) = ExtensionsLifecycle.authDone(id, result)

    fun disable(id: String, reason: String) = ExtensionsLifecycle.disable(id, reason)

    internal fun update(change: (Registry) -> Registry) = ExtensionsStore.update(change)

    fun log(id: String, message: String) = ExtensionsStore.log(id, message)

    fun profileChanged() = ExtensionsLifecycle.profileChanged()

    internal fun writeBytesAtomically(file: File, bytes: ByteArray) = ExtensionsStore.writeBytesAtomically(file, bytes)

    // ── Lyrics resolver & built-in bridges ──

    suspend fun lyricsFor(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        cover: String?,
    ): Lyrics? = ExtensionsHookRouter.lyricsFor(trackId, title, artist, album, durationMs, cover)

    suspend fun romanizeFor(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        cover: String?,
        language: String?,
        lines: Map<Int, String>,
    ): Map<Int, String> = ExtensionsHookRouter.romanizeFor(trackId, title, artist, album, durationMs, cover, language, lines)

    fun builtinLyrics(source: String, track: LyricsApi.Track, mode: String): Lyrics? = if (!isReady) {
        null
    } else {
        val input = JSONObject(trackInfo(track.trackId, track.title, track.artist, track.album, track.durationMs, track.coverUrl).toJson())
            .put("mode", mode)
            .toString()
        val budget = if (SafeNet.localAccessAllowed()) 60_000L else 30_000L
        runBuiltinLyrics(BuiltinExtensions.id(source), source, input, budget)
    }

    internal fun runBuiltinLyrics(id: String, source: String, input: String, budget: Long): Lyrics? {
        kotlinx.coroutines.runBlocking { builtinsStarted.await() }
        val rt = runtimes[id]?.takeIf {
            _registry.value.find(id)?.let { e -> e.enabled && Action.LYRICS_PROVIDE.key in e.granted } == true &&
                it.provides(Hook.LYRICS)
        } ?: return null
        val at = System.currentTimeMillis()
        val (result, outcome) = ExtensionsHookRouter.callNow(id, rt, Hook.LYRICS, input, budget) {
            LyricsResult.parse(it, rt.manifest.name)
        }
        ExtensionsHookRouter.noted(id, Hook.LYRICS, outcome, System.currentTimeMillis() - at)
        LyricsApi.builtinOutcome(source, outcome)
        return result?.let { LyricsMerge.toLyrics(it, trustedColors = source == "spotify") }
    }

    fun lyricsSources(): List<Pair<String, String>> = ExtensionsHookRouter.lyricsSources()

    internal suspend fun <T : Any> callBuiltinHook(
        id: String,
        action: Action,
        hook: Hook,
        input: String,
        timeoutMs: Long,
        parse: (String) -> T?,
    ): T? = ExtensionsHookRouter.callBuiltinHook(id, action, hook, input, timeoutMs, parse)

    suspend fun lyricsFromExtension(
        id: String,
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        cover: String?,
    ): Lyrics? = ExtensionsHookRouter.lyricsFromExtension(id, trackId, title, artist, album, durationMs, cover)

    // ── Debug and beta command line (com.music.spotui.cli) ──

    internal suspend fun callHook(id: String, hook: Hook, input: String, timeoutMs: Long = DOWNLOAD_MS): String? =
        ExtensionsHookRouter.callCliHook(id, hook, input, timeoutMs)

    internal fun storageValues(id: String): Map<String, String> = ExtensionsStore.storageValues(id)
}
