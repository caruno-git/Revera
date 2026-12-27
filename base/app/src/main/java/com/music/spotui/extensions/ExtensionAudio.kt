package com.music.spotui.extensions

import android.net.Uri
import androidx.compose.runtime.mutableIntStateOf
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import com.music.spotui.data.catalog.CatalogRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.DashLive
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineSongKey
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.episodeKeyOf
import com.music.spotui.data.preferences.LosslessWifiPref
import com.music.spotui.data.preferences.PrefetchPref
import com.music.spotui.data.preferences.SpotifyAudioSourcePref
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.MixedPlaylistQueue
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.di.YtmWebPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The `audio-source` hook: a list's songs play in Revera's own player, like downloads, from
 * where an extension says their audio is (docs/extensions/API.md §3). Each song is a
 * `myspoti-ext://track/<id>?…` item; the player's data source ([resolve]) asks the extensions
 * when it opens it, on its loading thread. A song no extension has audio for falls back to its account player.
 */
object ExtensionAudio {
    const val SCHEME = "myspoti-ext"
    private const val START_WAIT_MS = 20_000L
    private const val LOOKUP_MS = 10_000L

    /** Bumped with each answer kept: the player's source line reads it to show an answer that came after the song changed. */
    val answers = mutableIntStateOf(0)

    private val warming = ConcurrentHashMap.newKeySet<String>()
    /** Taps being answered ([playList]): asking ahead waits, the extension's one thread is theirs. */
    private val picking = AtomicInteger()
    /** The asks out now, by song: a second ask of the same song waits for the first. */
    private val asking = ConcurrentHashMap<String, CompletableFuture<AudioStream?>>()

    /** Drops every remembered answer (an extension was removed: none of them may keep playing from it). */
    fun forgetAll() = ExtensionAudioCache.forgetAll()

    /** Drops the remembered answer for a single track (its per-track source override changed). */
    fun forgetTrack(trackId: String) = ExtensionAudioCache.forgetTrack(trackId)

    internal fun allowed(trackId: String): Boolean = ExtensionAudioCache.allowed(trackId)

    /**
     * Drops the answers kept for every song but [playing] (the audio sources changed: the songs
     * after it are asked again, in the new order; the one playing keeps its stream for seeks).
     */
    fun forgetAllBut(playing: String?) = ExtensionAudioCache.forgetAllBut(playing)

    fun uri(s: SongsModel): Uri = Uri.Builder().scheme(SCHEME).authority("track").appendPath(OfflineSongKey.of(s))
        .appendQueryParameter("title", s.title).appendQueryParameter("artist", s.singer)
        .appendQueryParameter("album", s.album).appendQueryParameter("duration", s.durationMs.toString())
        .appendQueryParameter("cover", s.coverUri).build()

    private suspend fun track(u: Uri): TrackInfo {
        val key = u.lastPathSegment.orEmpty()
        val original = OfflineSongKey.ytmUri(key)
        val directYtm = Extensions.audioOrderFor(key).firstOrNull() == BuiltinAudioSources.YTM
        val recording = original?.takeUnless { directYtm }?.let {
            // Matching is optional: providers can search the YTM title/artist themselves.
            // Bound the whole match + ISRC lookup, rather than stacking their timeouts.
            YtmExtensionLookup.find(it, spotifyReady = MyspotiRuntime.spotify.ready.value, timeoutMs = 1_500)
        }
        return Extensions.trackInfo(
            recording?.spotifyId ?: key,
            u.getQueryParameter("title").orEmpty(),
            u.getQueryParameter("artist").orEmpty(),
            u.getQueryParameter("album").orEmpty(),
            u.getQueryParameter("duration")?.toLongOrNull() ?: 0,
            u.getQueryParameter("cover"),
            uri = original ?: recording?.uri,
        ).let { if (recording != null) it.copy(isrc = recording.isrc) else it }
    }

    /** Enough time for every sequential built-in/extension audio-source group to answer or time out. */
    private fun pickBudgetMs(trackKey: String? = null): Long {
        val groups = BuiltinAudioSources.groups(Extensions.audioOrderFor(trackKey)).size.coerceAtLeast(1)
        return (Extensions.PICK_AUDIO_MS + 1_000L) * groups
    }

    /** YTM keeps its own identity in the native player, even when a provider matches a Spotify recording. */
    suspend fun playYtm(
        key: String,
        songs: List<SongsModel>?,
        context: String,
        contextUri: String,
        isLatest: () -> Boolean,
        shown: (SongsModel) -> Unit,
        startMs: Long,
    ): Boolean {
        val original = OfflineSongKey.ytmUri(key) ?: return false
        val song = songs?.firstOrNull { OfflineSongKey.of(it) == key }
            ?: Graph.api.songOf(YtmRuntime.account.metadata.track(original))
        withContext(Dispatchers.Main) { if (isLatest()) shown(song) }
        if (!isLatest()) return true
        // The shared queue owns transitions between extensions, downloads and the account web player.
        if (!MixedPlaylistQueue.owns(song)) {
            withContext(Dispatchers.Main) {
                if (isLatest()) {
                    MixedPlaylistQueue.start(
                        songs?.takeIf { rows -> rows.any { OfflineSongKey.of(it) == key } } ?: listOf(song),
                        song,
                        SongPlayer.isShuffleOn(),
                        context,
                        contextUri,
                        startMs,
                    )
                }
            }
            return true
        }
        val stream = ExtensionAudioCache.freshStream(key, requireEligible = true) ?: run {
            val info = track(uri(song))
            withTimeoutOrNull(pickBudgetMs(key)) { Extensions.audio(info, timeoutMs = Extensions.PICK_AUDIO_MS, trackKey = key) }
        }
        if (!isLatest()) return true
        if (stream == null) {
            if (!SpotifyAudioSourcePref.on) return false
            AppLog.d("audio: waiting for Spotify source before matching ${song.title}")
            val match = spotifySourceLookup(
                ready = MyspotiRuntime.spotify.ready,
                start = { MyspotiRuntime.loadOnDemand() },
                lookup = { CatalogRuntime.spotifyTrackFor(original) },
            ) ?: run {
                AppLog.d("audio: Spotify source did not resolve ${song.title} (ready=${MyspotiRuntime.spotify.ready.value})")
                return false
            }
            AppLog.d("audio: Spotify source matched ${song.title} to ${match.first}")
            return withContext(Dispatchers.Main) {
                if (isLatest() && SpotifyAudioSourcePref.on) {
                    MixedPlaylistQueue.playSpotifySource(song, match.first, startMs)
                }
                true
            }
        }
        return withContext(Dispatchers.Main) {
            if (isLatest()) {
                if (stream.webVideoId != null) {
                    YtmWebPlayback.start(original, listOf(song), contextUri, context, startMs, askExtensions = false)
                    return@withContext true
                }
                ExtensionAudioCache.keep(key, stream)
                YtmWebPlayback.stop()
                YtmWebPlayback.awaitStopped()
                if (isLatest()) {
                    LocalPlayer.play(
                        listOf(localTrack(song)), 0, context = context,
                        contextUri = contextUri, startMs = startMs, keepMixedQueue = true,
                    )
                }
            }
            true
        }
    }

    /**
     * Where the sound of [t] comes from, for the player: "<extension> · FLAC · 24-bit · 96 kHz" for
     * a stream, "Downloaded · <codec/quality> · <source> · <extension>" for a download, or "<codec/quality>"
     * for a local/imported file.
     */
    fun sourceLabel(t: LocalTrack, downloaded: String): String {
        val scheme = t.uri.scheme
        if (scheme == "file" || scheme == "content") {
            val quality = LocalAudioQuality.of(t)?.formatCompact().orEmpty().ifBlank { null }
            val offline = OfflineStore.byLocalId(t.id)
            if (offline != null) {
                val ext = offline.file.substringAfterLast('.', "").uppercase().ifBlank { null }
                return listOfNotNull(
                    downloaded,
                    quality ?: ext,
                    offline.source.ifBlank { null },
                    extensionName(offline.providerId),
                ).distinct().joinToString(" · ")
            }
            return quality.orEmpty()
        }
        if (scheme != SCHEME) return ""
        val s = ExtensionAudioCache.streamOf(t.uri.lastPathSegment.orEmpty()) ?: return ""
        return listOfNotNull(extensionName(s.providerId), s.qualityLabel()).joinToString(" · ")
    }

    /** The name (from its manifest) of the extension streaming [t], or null (a file, not answered yet). */
    fun streamedBy(t: LocalTrack): String? =
        t.uri.takeIf { it.scheme == SCHEME }
            ?.let { ExtensionAudioCache.streamOf(it.lastPathSegment.orEmpty())?.providerId }
            ?.let(::extensionName)

    private fun extensionName(id: String?): String? =
        id?.let { BuiltinAudioSources.name(it) ?: Extensions.registry.value.find(it)?.name }

    /** [stream], from the source picked for it in the player (SongPlayer.switchSource), is [trackId]'s audio from now on. */
    fun use(trackId: String, stream: AudioStream) = ExtensionAudioCache.keep(trackId, stream)

    internal fun hasFreshAnswer(trackId: String): Boolean = ExtensionAudioCache.hasFreshAllowed(trackId)

    internal data class Handoff(val tracks: List<LocalTrack>, val index: Int, val stream: AudioStream)

    /** Resolve in the ordinary provider order, without changing the active player or answer cache. */
    internal suspend fun prepareHandoff(trackId: String, songs: List<SongsModel>?, song: SongsModel?): Handoff? {
        picking.incrementAndGet()
        try {
            return withContext(Dispatchers.IO) {
                val list = AudioRoute.songsFor(trackId, songs) { song ?: lookup(trackId) } ?: return@withContext null
                val picked = list.first { it.spotifyTrackId == trackId }
                if (!Extensions.hasAudioSource(trackId) && !Extensions.awaitStarted(START_WAIT_MS)) return@withContext null
                val info = Extensions.trackInfo(trackId, picked.title, picked.singer, picked.album, picked.durationMs.toLong(), picked.coverUri)
                val stream = Extensions.audio(info, trackKey = trackId) ?: return@withContext null
                val (queue, index) = AudioRoute.queue(list, picked)
                Handoff(queue.map(::localTrack), index, stream)
            }
        } finally {
            picking.decrementAndGet()
        }
    }

    /**
     * A page just opened: the first of its [songs] are asked ahead, and a DASH answer's index and
     * first segment fetched, so a tap starts at once. 3 songs on Wi-Fi, 1 on mobile data; none
     * offline or with the data saver on.
     */
    suspend fun warm(songs: List<SongsModel>) {
        if (!Extensions.hasAudioSource() || DataSaver.active || !OfflineStore.isOnline(Graph.app)) return
        if (!PrefetchPref.allows(DataSaver.metered)) return
        if (SongPlayer.activeDevice.value != null) return
        val count = if (DataSaver.metered) 1 else 3
        songs.asSequence()
            .filter { it.spotifyTrackId.isNotBlank() && it.playable && !OfflineStore.isDownloaded(it.spotifyTrackId) }
            .filter { !ExtensionAudioCache.isFresh(it.spotifyTrackId) }
            .take(count).toList()
            .forEach { s ->
                // A tap came meanwhile: its song is asked, not these.
                if (picking.get() > 0) return
                if (!warming.add(s.spotifyTrackId)) return@forEach
                try {
                    val info = Extensions.trackInfo(s.spotifyTrackId, s.title, s.singer, s.album, s.durationMs.toLong(), s.coverUri)
                    val a = withContext(Dispatchers.IO) {
                        Extensions.audio(info, timeoutMs = Extensions.PICK_AUDIO_MS)
                    } ?: return@forEach
                    if (!LosslessWifiPref.allows(a)) return@forEach
                    ExtensionAudioCache.keep(s.spotifyTrackId, a)
                    a.manifest?.let { m ->
                        withContext(Dispatchers.IO) {
                            try {
                                DashLive.open(m, a.headers, OfflineDownloader.DownloadUa).warm()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                AppLog.d("audio: dash warm failed: ${e.message}")
                            }
                        }
                    }
                } finally {
                    warming.remove(s.spotifyTrackId)
                }
            }
    }

    /** The extension that gave the audio of the song with Spotify id [trackId] last, or null. */
    fun providerOf(trackId: String): String? = ExtensionAudioCache.streamOf(trackId)?.providerId

    /** The answer kept for the song [trackId], or null. */
    fun streamOf(trackId: String): AudioStream? = ExtensionAudioCache.streamOf(trackId)

    /** The quality the extension announced for the song [trackId], or null. */
    fun qualityOf(trackId: String): String? = ExtensionAudioCache.streamOf(trackId)?.qualityLabel()

    /** The length the extension announced for the song [trackId]'s audio, ms, or null. */
    fun announcedLengthOf(trackId: String): Long? = ExtensionAudioCache.streamOf(trackId)?.durationMs

    /** How the audio of the song [trackId] comes, for diagnostics ("dash", "url audio/flac"), or null. */
    fun deliveryOf(trackId: String): String? =
        ExtensionAudioCache.streamOf(trackId)?.let { if (it.manifest != null) "dash" else "url ${it.mimeType ?: "untyped"}" }

    /**
     * For the player's data source: the audio of a `myspoti-ext:` item, or null. Blocks.
     * [again]: the answer kept is dropped and the extensions are asked anew (its address was refused).
     * [ahead]: asked before the song plays (the extension is told so).
     */
    fun resolve(u: Uri, again: Boolean = false, ahead: Boolean = false): AudioStream? {
        ExtensionAudioCache.loadSavedOnce()
        val key = u.lastPathSegment.orEmpty()
        if (again) {
            ExtensionAudioCache.forgetTrack(key)
            Extensions.noteAttempt(key) {
                it.copy(fallback = "asked the extensions again: its address was refused (expired or gone)")
            }
        }
        ExtensionAudioCache.freshStream(key, requireAllowed = true)?.let { return nativeStream(it) }
        // A song skipped to while its ask ahead is still out waits for that answer rather than asking twice.
        if (!again) asking[key]?.let { pending ->
            runCatching { pending.get(Extensions.AUDIO_MS, TimeUnit.MILLISECONDS) }.getOrNull()
                ?.takeIf(LosslessWifiPref::allows)
                ?.let { return nativeStream(it) }
        }
        val pinned = TrackSourceOverrides.audioSourceOf(key)
        val mine = CompletableFuture<AudioStream?>()
        asking[key] = mine
        var completed = false
        try {
            val resolved = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                Extensions.audio(
                    track(u),
                    ahead = ahead,
                    allowWebSource = OfflineSongKey.ytmUri(key) == null || pinned == BuiltinAudioSources.YTM,
                    trackKey = key,
                )
            }?.takeIf(LosslessWifiPref::allows)?.also { ExtensionAudioCache.keep(key, it) }
            mine.complete(resolved)
            completed = true
            return resolved?.let(::nativeStream)
        } finally {
            if (!completed) mine.complete(null)
            asking.remove(key, mine)
        }
    }

    private fun nativeStream(stream: AudioStream): AudioStream {
        val video = stream.webVideoId
        if (stream.providerId == BuiltinAudioSources.YTM && video != null) {
            throw WebAudioRequired(video)
        }
        return stream
    }

    /**
     * Plays [songs] from [picked] in the local player when an extension has the picked song's audio;
     * the rest of [songs] is the queue. Downloaded songs play from their file without asking extensions.
     */
    suspend fun playList(
        songs: List<SongsModel>,
        picked: SongsModel,
        context: String,
        shuffle: Boolean,
        contextUri: String = "",
        isLatest: () -> Boolean = { true },
        startMs: Long = 0L,
    ): Boolean {
        val trackKey = OfflineSongKey.of(picked)
        if (picked.spotifyTrackId.isBlank() || !Extensions.hasAudioSource(trackKey)) return false
        // Another Spotify Connect device plays: the song goes there, played by Spotify.
        if (SongPlayer.activeDevice.value != null) return false
        ExtensionAudioCache.loadSavedOnce()
        if (!OfflineStore.isDownloaded(picked.spotifyTrackId)) {
            picking.incrementAndGet()
            val cached = ExtensionAudioCache.freshStream(picked.spotifyTrackId, trackKey = trackKey, requireEligible = true)
            val wasStarting = Extensions.starting()
            val info = Extensions.trackInfo(picked.spotifyTrackId, picked.title, picked.singer, picked.album, picked.durationMs.toLong(), picked.coverUri)
            val first = try {
                cached ?: withTimeoutOrNull(pickBudgetMs(trackKey) + if (wasStarting) START_WAIT_MS else 0L) {
                    Extensions.audio(info, timeoutMs = Extensions.PICK_AUDIO_MS, trackKey = trackKey)
                        ?: if (wasStarting && Extensions.awaitStarted(START_WAIT_MS)) {
                            Extensions.audio(info, timeoutMs = Extensions.PICK_AUDIO_MS, trackKey = trackKey)
                        } else null
                }
            } finally {
                picking.decrementAndGet()
            } ?: run {
                AppLog.d("audio: no timely extension answer for ${picked.title}")
                return false
            }
            if (cached == null) withContext(Dispatchers.Main) { if (isLatest()) ExtensionAudioCache.keep(picked.spotifyTrackId, first) }
        }
        if (!withContext(Dispatchers.Main) { isLatest() }) {
            AppLog.d("audio: ${picked.title} answered after a newer pick, not played")
            return true
        }
        val video = if (OfflineStore.isDownloaded(picked.spotifyTrackId)) null else ExtensionAudioCache.streamOf(picked.spotifyTrackId)?.webVideoId
        if (video != null) return withContext(Dispatchers.Main) {
            if (isLatest()) YtmWebPlayback.startSource(picked, songs, video, contextUri, context, startMs, shuffle)
            true
        }
        val (list, at) = withContext(Dispatchers.Default) { AudioRoute.queue(songs, picked) }
        val tracks = withContext(Dispatchers.Default) { list.map(::localTrack) }
        return withContext(Dispatchers.Main) {
            if (isLatest()) {
                YtmWebPlayback.stop()
                YtmWebPlayback.awaitStopped()
                if (isLatest()) {
                    val keepMixed = list.size == 1 && MixedPlaylistQueue.owns(picked)
                    LocalPlayer.play(
                        tracks, at, shuffle = shuffle, context = context,
                        contextUri = contextUri, startMs = startMs, continues = !keepMixed, keepMixedQueue = keepMixed,
                    )
                }
            } else AppLog.d("audio: ${picked.title} answered after a newer pick, not played")
            true
        }
    }

    /** The rest of the list [uri] came after it was picked: see [LocalPlayer.listGrew]. */
    suspend fun listGrew(uri: String, songs: List<SongsModel>) {
        if (!LocalPlayer.active.value || LocalPlayer.contextUri != uri) return
        val tracks = withContext(Dispatchers.Default) {
            songs.filter { it.spotifyTrackId.isNotBlank() && it.playable }.distinctBy { it.spotifyTrackId }.map(::localTrack)
        }
        withContext(Dispatchers.Main) { LocalPlayer.listGrew(uri, tracks) }
    }

    /** The local player's item for [s]: its file when downloaded, else asked to the extensions when it plays. */
    fun localTrack(s: SongsModel): LocalTrack {
        val key = OfflineSongKey.of(s)
        return OfflineStore.tracks[key]?.takeIf { OfflineStore.isDownloaded(key) }?.let(OfflineStore::toLocalTrack) ?: LocalTrack(
            id = OfflineStore.localIdOf(key),
            uri = uri(s),
            title = s.title,
            artist = s.singer,
            album = s.album,
            durationMs = s.durationMs.toLong(),
            artUri = Uri.parse(s.coverUri),
            speech = episodeKeyOf(s) != null || s.url.startsWith("spotify:episode:"),
        )
    }

    /**
     * Any play of the song [trackId]: [songs] when the caller has the list, else looked up from Spotify,
     * then [playList]. False: Spotify plays.
     */
    suspend fun route(
        trackId: String,
        songs: List<SongsModel>?,
        context: String,
        shuffle: Boolean,
        contextUri: String,
        isLatest: () -> Boolean = { true },
        shown: (SongsModel) -> Unit = {},
        startMs: Long = 0L,
    ): Boolean {
        val list = AudioRoute.songsFor(trackId, songs) { lookup(trackId) }
            ?: run { AppLog.d("audio: $trackId not found on Spotify, the extensions are not asked"); return false }
        val picked = list.first { it.spotifyTrackId == trackId }
        if (songs?.any { it.spotifyTrackId == trackId } != true) shown(picked)
        return playList(list, picked, context, shuffle, contextUri, isLatest, startMs)
    }

    /** "Play next" / "Add to queue" while the local player plays. */
    suspend fun enqueue(trackId: String, next: Boolean): Boolean {
        val downloaded = OfflineStore.tracks[trackId]?.takeIf { OfflineStore.isDownloaded(trackId) }?.let(OfflineStore::toLocalTrack)
        val track = downloaded ?: if (Extensions.hasAudioSource()) lookup(trackId)?.let(::localTrack) else null
        track ?: return false
        withContext(Dispatchers.Main) { LocalPlayer.enqueue(track, next) }
        return true
    }

    /** [enqueue] for a song the caller already has (no lookup). */
    fun queueTrack(s: SongsModel): LocalTrack? =
        OfflineStore.tracks[s.spotifyTrackId]?.takeIf { OfflineStore.isDownloaded(s.spotifyTrackId) }?.let(OfflineStore::toLocalTrack)
            ?: if (Extensions.hasAudioSource()) localTrack(s) else null

    /** The song's title, artists, album and length from Spotify, for a play that knows only its uri. */
    private suspend fun lookup(trackId: String): SongsModel? = try {
        withTimeoutOrNull(LOOKUP_MS) {
            val api = MyspotiRuntime.api
            api.ready.first { it }
            Graph.api.songOf(api.catalog.track("spotify:track:$trackId"))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
