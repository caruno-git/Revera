/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.Page
import app.myspoti.api.SavedTrack
import app.myspoti.api.Uri
import app.myspoti.api.canonicalUri
import app.myspoti.spotify.SpotifyApi
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.runtime.DesktopLibraryMappers.LIKED_SONGS_URI
import app.revera.desktop.runtime.DesktopLibraryMappers.toAudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates progressive background pagination of 2,000+ Spotify Liked Songs and merges concurrent
 * local like/unlike mutations safely into [likedTracksFlow] and [likedCache].
 */
internal class DesktopLikedTracksController(
    private val scope: CoroutineScope,
    private val likedTracksFlow: MutableStateFlow<List<DesktopAudioTrack>>,
    private val likedCache: TimedLruFlightCache<Boolean>,
    private val contextCache: TimedLruFlightCache<*>,
    private val readySpotify: () -> SpotifyApi?,
    private val logger: DesktopLogger,
) {
    private val lock = Any()
    private val generation = AtomicLong(0L)
    private val localAdded = LinkedHashMap<Uri, DesktopAudioTrack>()
    private val localRemoved = HashSet<Uri>()

    @Volatile
    private var backfillJob: Job? = null

    fun resetMutationsAndCancel() {
        cancelBackfill()
        synchronized(lock) {
            localAdded.clear()
            localRemoved.clear()
        }
    }

    fun cancelBackfill() {
        generation.incrementAndGet()
        backfillJob?.cancel()
        backfillJob = null
    }

    fun recordLocalMutation(track: DesktopAudioTrack, key: Uri, likedNow: Boolean) {
        synchronized(lock) {
            if (likedNow) {
                localRemoved.remove(key)
                localAdded[key] = track
            } else {
                localAdded.remove(key)
                localRemoved.add(key)
            }
        }
        val cur = likedTracksFlow.value
        likedTracksFlow.value = if (likedNow) {
            if (cur.any { canonicalUri(it.uri) == key }) cur else listOf(track) + cur
        } else {
            cur.filterNot { canonicalUri(it.uri) == key }
        }
    }

    fun publishMerged(remoteTracks: List<DesktopAudioTrack>) {
        val (added, removed) = synchronized(lock) {
            localAdded.values.toList() to localRemoved.toSet()
        }
        val seen = HashSet<Uri>(remoteTracks.size + added.size)
        val merged = ArrayList<DesktopAudioTrack>(remoteTracks.size + added.size)
        for (t in added) {
            val key = canonicalUri(t.uri)
            if (key !in removed && seen.add(key)) merged += t
        }
        for (t in remoteTracks) {
            val key = canonicalUri(t.uri)
            if (key !in removed && seen.add(key)) merged += t
        }
        likedTracksFlow.value = merged
        merged.forEach { likedCache.put(canonicalUri(it.uri), true) }
    }

    fun startSpotifyBackfill(spotify: SpotifyApi, firstPage: Page<SavedTrack>) {
        if (firstPage.nextOffset == null || firstPage.total <= firstPage.items.size) return
        val gen = generation.incrementAndGet()
        backfillJob?.cancel()
        backfillJob = scope.launch {
            try {
                val (allItems, _) = DesktopLibraryRemoteLoaders.fetchRemainingSpotifyLikedTracks(
                    spotify = spotify,
                    firstPage = firstPage,
                    onBatch = { accumulated, _ ->
                        if (generation.get() == gen && readySpotify() === spotify) {
                            publishMerged(mapSavedTracks(accumulated))
                        }
                    },
                )
                if (generation.get() == gen && readySpotify() === spotify) {
                    publishMerged(mapSavedTracks(allItems))
                    contextCache.invalidate(LIKED_SONGS_URI)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(TAG, "Liked tracks backfill stopped early: ${e.message}")
            }
        }
    }

    private fun mapSavedTracks(items: List<SavedTrack>): List<DesktopAudioTrack> =
        items.map { it.track.toAudioTrack(DesktopTrackSource.SPOTIFY_WEB).copy(addedAt = it.addedAt) }

    companion object {
        private const val TAG = "DesktopLibraryStore"
    }
}
