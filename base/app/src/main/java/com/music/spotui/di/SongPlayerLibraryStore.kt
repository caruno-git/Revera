/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import app.myspoti.engine.R
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmActions
import app.myspoti.ytmusic.YtmHome
import com.music.spotui.data.DataSaver
import com.music.spotui.data.LibraryOutbox
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.LibraryEdits
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.radio.RadioPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Owns cached library/liked states, request deduplication, optimistic writes, YTM rating sync,
 * and offline library outbox delivery.
 */
internal class SongPlayerLibraryStore(private val core: SongPlayerState) {

    private companion object {
        /** Confirmed by Spotify less than that long ago: not asked for again. */
        const val SAVED_FRESH_MS = 60_000L
        /** A check of the song shown that got no answer is made once more after this long. */
        const val LIKE_RETRY_MS = 2_500L
        /** After a check that failed twice, page states do not start another before this long. */
        const val LIKE_RETRY_AFTER_MS = 30_000L
        const val MAX_PENDING_LIBRARY_URIS = 200
        /** The library changes kept for later wait that long for the account's id. */
        const val ACCOUNT_WAIT_MS = 10_000L
    }

    /** What [checkLibrary] found: [saved] of the uris asked about, [asked] the ones that went to Spotify, [failed] when that got no answer. */
    private class LibraryCheck(val saved: Set<String>, val asked: Set<String>, val failed: Boolean)

    /** What Spotify's library says about each uri seen so far; every screen reads this. */
    val library: SnapshotStateMap<String, Boolean> = mutableStateMapOf()

    /** Bumped at every like / unlike of a track Spotify took: the Liked Songs page refreshes its top. */
    val likedChanges = MutableStateFlow(0)

    /** Every like / unlike of a track the moment it is tapped (and its undo): track id, liked. */
    val likedTaps = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 16)

    /** Songs whose saved state is being asked for by [refreshCurrentLiked] (one check in flight per song). */
    private val likeChecking = ConcurrentHashMap.newKeySet<String>()
    /** When a check of each song got no answer (even after its retry): states do not start another for a while. */
    private val likeCheckFailedAt = ConcurrentHashMap<String, Long>()
    /** The last line [refreshCurrentLiked] logged, so the same answer for the same song is logged once. */
    @Volatile private var lastLikeLog = ""

    /** When Spotify (or the user's own tap) last settled each uri. */
    private val savedAt = ConcurrentHashMap<String, Long>()

    /** One request in flight per uri list, so two callers asking share it. */
    private val savedFlights = ConcurrentHashMap<String, Deferred<List<Boolean>?>>()
    private val savedFlightLock = Mutex()
    /** Why the last request for saved states got no answer (logged by [refreshCurrentLiked]). */
    @Volatile private var savedError = ""

    // The user's last like/unlike wins briefly over states that were already in flight.
    @Volatile private var intentUri = ""
    @Volatile private var intentValue = false
    @Volatile private var intentUntil = 0L

    // Rows ask for their saved state one by one; ask Spotify in one batch per frame.
    private val wantedSaved = Collections.synchronizedSet(LinkedHashSet<String>())
    private val flushSaved = Runnable {
        val uris = synchronized(wantedSaved) { wantedSaved.toList().also { wantedSaved.clear() } }
        if (uris.isNotEmpty()) core.scope.launch { uris.chunked(50).forEach { libraryContains(it) } }
    }

    private val pendingLibraryUris = LinkedHashSet<String>()
    private val libraryLock = Mutex()
    private val libraryWrites = AtomicInteger()

    fun startYtmRatingsCollector() {
        core.scope.launch {
            YtmRuntime.account.actions.ratings.collect { values ->
                values.forEach { (uri, rating) -> onYtmRating(uri, rating) }
            }
        }
    }

    fun onApiReady() {
        likeCheckFailedAt.clear()
        refreshCurrentLiked()
        val retry = synchronized(pendingLibraryUris) {
            if (pendingLibraryUris.isEmpty()) emptyList()
            else pendingLibraryUris.toList().also { pendingLibraryUris.clear() }
        }
        if (retry.isNotEmpty()) {
            core.scope.launch {
                retry.chunked(50).forEach { libraryContains(it) }
            }
        }
    }

    /**
     * Asks Spotify whether the song shown is liked (a state it confirmed less than [SAVED_FRESH_MS]
     * ago is not asked for again). [fromState]: called because the page state shows a song with no
     * answer yet, so a song whose check just failed waits [LIKE_RETRY_AFTER_MS] before the next one.
     * An answer that never comes leaves the heart as it is: no "not liked" is written for it.
     */
    fun refreshCurrentLiked(fromState: Boolean = false) {
        val ytm = currentLikeUri().removePrefix("catalog:")
        if (ytm.startsWith("ytmusic:track:")) {
            requestSaved(ytm)
            return
        }
        val uri = currentLikeUri().takeIf { core.isPlayableUri(it) } ?: return
        if (fromState && SystemClock.elapsedRealtime() - (likeCheckFailedAt[uri] ?: -LIKE_RETRY_AFTER_MS) < LIKE_RETRY_AFTER_MS) return
        if (!likeChecking.add(uri)) return
        core.scope.launch {
            try {
                // Keep non-critical heart status off the first-second AAudio / Widevine startup burst.
                if (fromState) {
                    delay(450)
                    if (currentLikeUri() != uri) return@launch
                }
                var check = checkLibrary(listOf(uri))
                if (check.failed) {
                    delay(LIKE_RETRY_MS)
                    if (currentLikeUri() == uri) check = checkLibrary(listOf(uri))
                }
                val answer = when {
                    check.failed -> "failed, from Spotify, song $uri, reason ${savedError.ifBlank { "no answer" }}"
                    uri in check.asked -> "${if (uri in check.saved) "liked" else "not liked"}, from Spotify, song $uri"
                    else -> "${if (uri in check.saved) "liked" else "not liked"}, from memory, song $uri"
                }
                val line = "liked check: answer $answer"
                if (line != lastLikeLog) {
                    lastLikeLog = line
                    AppLog.d(line)
                }
                if (check.failed) {
                    likeCheckFailedAt[uri] = SystemClock.elapsedRealtime()
                    return@launch
                }
                likeCheckFailedAt.remove(uri)
                if (uri in check.asked) onLibraryItem(uri, uri in check.saved)
            } finally {
                likeChecking.remove(uri)
            }
        }
    }

    /** The app is on screen again, or a player opens: the song shown is asked for if its state is old. */
    fun refreshLikedIfStale() = refreshCurrentLiked()

    fun onYtmRating(uri: String, rating: YtmActions.Rating) {
        val liked = rating == YtmActions.Rating.LIKE
        library[uri] = liked
        savedAt[uri] = SystemClock.elapsedRealtime()
        if (core.nowPlayingState.value.uri == uri) {
            core.boundState?.likeState?.value = liked
            SongPlayer.serviceBridge.pushNotification(null, liked)
        }
    }

    fun likedFor(uri: String, reported: Boolean): Boolean =
        if (uri == intentUri && SystemClock.elapsedRealtime() < intentUntil) intentValue else reported

    private fun onLibraryItem(uri: String, saved: Boolean) {
        if (uri == intentUri && SystemClock.elapsedRealtime() < intentUntil && saved != intentValue) return
        library[uri] = saved
        savedAt[uri] = SystemClock.elapsedRealtime()
        if (uri == currentLikeUri()) {
            core.boundState?.likeState?.value = saved
            SongPlayer.serviceBridge.pushNotification(null, saved)
        }
        if (!saved && uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) {
            val id = core.trackIdOf(uri)
            Api.LikedCache.tracks = Api.LikedCache.tracks?.filterNot { it.spotifyTrackId == id }
        }
    }

    /** Make sure [uri]'s saved state ends up in [library]. */
    fun requestSaved(uri: String) {
        if (uri.startsWith("ytmusic:track:")) {
            if (!likeChecking.add(uri)) return
            if (library.containsKey(uri) && SystemClock.elapsedRealtime() - (savedAt[uri] ?: 0L) < SAVED_FRESH_MS) {
                likeChecking.remove(uri)
                return
            }
            core.scope.launch {
                try {
                    val rating = YtmRuntime.account.actions.rating(uri)
                    onYtmRating(uri, rating)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.d("library: YTM rating check failed for $uri (${e.javaClass.simpleName})")
                } finally {
                    likeChecking.remove(uri)
                }
            }
            return
        }
        if (uri.isBlank() || (library.containsKey(uri) && SystemClock.elapsedRealtime() - (savedAt[uri] ?: 0L) < SAVED_FRESH_MS)) return
        if (wantedSaved.add(uri)) {
            core.main.removeCallbacks(flushSaved)
            core.main.postDelayed(flushSaved, 32)
        }
    }

    /** Which of [uris] are saved in the user's library (Liked Songs / saved albums...). */
    suspend fun libraryContains(uris: List<String>): Set<String> = checkLibrary(uris).saved

    private suspend fun checkLibrary(uris: List<String>): LibraryCheck {
        if (uris.isEmpty()) return LibraryCheck(emptySet(), emptySet(), false)
        val now = SystemClock.elapsedRealtime()
        val (known, unknown) = uris.partition { library.containsKey(it) && now - (savedAt[it] ?: 0L) < SAVED_FRESH_MS }
        val out = known.filterTo(mutableSetOf()) { library[it] == true }
        if (unknown.isEmpty()) return LibraryCheck(out, emptySet(), false)
        val flags = savedFlags(unknown)
        if (flags == null) {
            if (!core.api.ready.value) {
                synchronized(pendingLibraryUris) {
                    for (u in unknown) {
                        if (pendingLibraryUris.size >= MAX_PENDING_LIBRARY_URIS) break
                        pendingLibraryUris.add(u)
                    }
                }
            }
            return LibraryCheck(out, emptySet(), true)
        }
        val saved = unknown.filterIndexed { i, _ -> flags.getOrNull(i) == true }.toSet()
        core.main.post {
            for (u in unknown) {
                if (u == intentUri && SystemClock.elapsedRealtime() < intentUntil) continue
                library[u] = u in saved
                savedAt[u] = now
            }
        }
        return LibraryCheck(out + saved, unknown.toSet(), false)
    }

    /** [uris] in one request; two callers asking the same list share that one request. */
    private suspend fun savedFlags(uris: List<String>): List<Boolean>? {
        val key = uris.joinToString("\n")
        val flight = savedFlightLock.withLock {
            savedFlights[key] ?: core.scope.async {
                try {
                    core.api.library.contains(uris)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    savedError = e.message ?: e.javaClass.simpleName
                    null
                }
            }.also { d ->
                savedFlights[key] = d
                d.invokeOnCompletion { savedFlights.remove(key, d) }
            }
        }
        return try {
            flight.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Save / remove the current track in Liked Songs. */
    fun setLiked(on: Boolean) {
        // A file of the device is not in the Spotify library; a stream or a download is.
        if (LocalPlayer.active.value && !SongPlayer.routing && SongPlayer.localBackend.localSpotifyUri(LocalPlayer.current()) == null) {
            AppLog.d("library: like not sent, the local song has no Spotify id (${LocalPlayer.current()?.uri?.scheme})")
            return
        }
        Haptics.toggle(on)
        val uri = currentLikeUri().ifBlank {
            if (core.currentTrackId.isNotBlank()) SongPlayerConst.SPOTIFY_TRACK_PREFIX + core.currentTrackId else ""
        }
        if (uri.isBlank()) {
            core.boundState?.likeState?.value = on
            AppLog.d("library: like not sent, no song id")
            return
        }
        setSaved(uri, on)
    }

    /** Like / unlike a track by id. */
    fun setTrackSaved(trackId: String, on: Boolean) {
        if (trackId.isBlank()) return
        Haptics.toggle(on)
        setSaved(SongPlayerConst.SPOTIFY_TRACK_PREFIX + trackId, on)
    }

    /** Save / remove any item (album, playlist, track, artist, show, episode) in the user's library. */
    fun setSaved(uri: String, on: Boolean) {
        if (uri.startsWith("ytmusic:")) {
            core.scope.launch {
                try {
                    if (uri.startsWith("ytmusic:track:")) {
                        val rating = if (on) YtmActions.Rating.LIKE else YtmActions.Rating.INDIFFERENT
                        YtmRuntime.account.actions.rate(uri, rating)
                        onYtmRating(uri, rating)
                    } else {
                        YtmRuntime.account.home.act(uri, if (on) YtmHome.Action.SAVE else YtmHome.Action.UNSAVE)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(Graph.app, R.string.library_change_failed, Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        intentUri = uri
        intentValue = on
        intentUntil = SystemClock.elapsedRealtime() + 3000
        onLibraryItem(uri, on)
        val track = uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)
        if (track) likedTaps.tryEmit(core.trackIdOf(uri) to on)
        val write = libraryWrites.incrementAndGet()
        if (!OfflineStore.isOnline(Graph.app)) {
            LibraryOutbox.put(uri, on)
            AppLog.d("library: $uri ${if (on) "saved" else "removed"} kept for later (offline${if (DataSaver.active) ", data saver" else ""})")
            return
        }
        val listEdit = if (!track && !on) LibraryEdits.Remove(uri).also(LibraryEdits::begin) else null
        if (!track && on) LibraryEdits.dropRemovals(uri)
        core.scope.launch {
            libraryLock.withLock {
                runCatching { writeLibrary(uri, on) }.onSuccess {
                    AppLog.d("library: $uri ${if (on) "saved" else "removed"} on Spotify")
                    if (track) likedChanges.value++
                    listEdit?.let(LibraryEdits::confirm)
                    if (!track && on) LibraryEdits.reloadSoon()
                }.onFailure {
                    if (it is CancellationException) throw it
                    listEdit?.let(LibraryEdits::cancel)
                    Log.w(SongPlayerConst.TAG, "library change failed: ${it.message}")
                    AppLog.d("library: $uri change failed: ${it.javaClass.simpleName} ${it.message}")
                    if (it is IOException && !OfflineStore.isOnline(Graph.app)) {
                        LibraryOutbox.put(uri, on)
                        return@withLock
                    }
                    if (write == libraryWrites.get()) {
                        intentUntil = 0
                        onLibraryItem(uri, !on)
                        if (track) likedTaps.tryEmit(core.trackIdOf(uri) to !on)
                        Toast.makeText(Graph.app, R.string.library_change_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private suspend fun writeLibrary(uri: String, on: Boolean) {
        if (uri.startsWith("spotify:playlist:")) {
            if (on) core.api.playlists.follow(uri) else core.api.playlists.unfollow(uri)
        } else {
            if (on) core.api.library.add(listOf(uri)) else core.api.library.remove(listOf(uri))
        }
    }

    /** The library changes made offline ([LibraryOutbox]), sent once Spotify is reachable. */
    fun startLibraryOutbox(context: Context) {
        LibraryOutbox.init(
            context,
            core.scope,
            sender = { uri, on ->
                libraryLock.withLock { writeLibrary(uri, on) }
                if (uri.startsWith(SongPlayerConst.SPOTIFY_TRACK_PREFIX)) likedChanges.value++
            },
            ready = {
                awaitEngine()
                core.api.ready.first { it }
                ProfileCache.awaitId(context, ACCOUNT_WAIT_MS)
            },
            account = { ProfileCache.id },
            onAvailable = {
                core.scope.launch {
                    delay(3_000)
                    LibraryOutbox.request()
                }
            },
        )
        core.scope.launch {
            awaitEngine()
            core.api.ready.collect {
                if (it) {
                    ProfileCache.awaitId(context, ACCOUNT_WAIT_MS)
                    LibraryOutbox.request()
                }
            }
        }
    }

    private suspend fun awaitEngine() {
        while (!MyspotiRuntime.isStarted) delay(1_000)
    }

    /** The uri a like of the song shown saves ("" or a local: uri for a file of the device). */
    fun currentLikeUri(): String = when {
        core.nowPlayingState.value.uri.startsWith("ytmusic:track:") -> core.nowPlayingState.value.uri
        SongPlayer.routing -> core.nowPlayingState.value.uri
        LocalPlayer.active.value -> SongPlayer.localBackend.localSpotifyUri(LocalPlayer.current()).orEmpty()
        else -> core.pendingItemUri ?: core.nowPlayingState.value.uri
    }

    /**
     * The song shown can be liked: anything with a Spotify id (from Spotify, an extension's stream,
     * a download); not a file of the device.
     */
    val canLike: Boolean
        get() {
            if (RadioPlayer.current() != null) return true
            val uri = core.nowPlayingState.value.uri
            if (!LocalPlayer.active.value || !uri.startsWith("local:")) return true
            return uri.removePrefix("local:").toLongOrNull()?.let { OfflineStore.byLocalId(it) } != null
        }

    fun clearSession() {
        intentUri = ""
        intentUntil = 0L
        library.clear()
        synchronized(wantedSaved) { wantedSaved.clear() }
    }
}
