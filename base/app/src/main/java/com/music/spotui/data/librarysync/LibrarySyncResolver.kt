/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import app.myspoti.catalog.Match
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString

/** Resolves pending source tracks to target recordings, caching album candidates per album group. */
internal class LibrarySyncResolver(
    private val session: LibrarySyncSession,
    private val resolveConcurrency: Int,
) {
    suspend fun resolve(window: List<SourceTrack>) {
        val dao = session.dao
        dao.job()?.let { dao.save(it.copy(message = "RESOLVE")) }
        val groups = window.groupBy { it.albumId ?: "${it.artist}|${it.albumTitle.orEmpty()}" }.entries.toList()
        val parallelism = resolveConcurrency.coerceAtLeast(1)
        if (parallelism == 1 || groups.size <= 1) {
            for ((key, tracks) in groups) resolveGroup(key, tracks)
        } else {
            val sem = Semaphore(parallelism)
            coroutineScope {
                groups.map { (key, tracks) ->
                    async { sem.withPermit { resolveGroup(key, tracks) } }
                }.awaitAll()
            }
        }
        dao.job()?.let { dao.save(it.copy(message = "APPLY")) }
    }

    private suspend fun resolveGroup(key: String, tracks: List<SourceTrack>) {
        val dao = session.dao
        val cached = dao.albumByKey(key)
        val candidates: List<SyncCandidate> = if (cached != null) {
            session.json.decodeFromString(cached.candidatesJson)
        } else {
            val first = tracks.first()
            val found = mutableListOf<SyncCandidate>()
            if (!first.albumTitle.isNullOrBlank()) {
                session.wait(LibrarySyncEngine.READ_DELAY_MS)
                val releases = session.target.searchAlbums("${first.albumTitle} ${first.artist}")
                    .filter {
                        Match.title(it.name) == Match.title(first.albumTitle) &&
                            Match.artistFit(first.artist, it.artists.map { a -> a.name }) >= 0.85
                    }
                    .sortedByDescending { Match.name(it.name) == Match.name(first.albumTitle) }
                    .take(3)
                for (release in releases) {
                    session.wait(LibrarySyncEngine.READ_DELAY_MS)
                    found += session.target.albumTracks(release.uri)
                    if (tracks.all { LibrarySyncMatch.choose(it, found) != null }) break
                }
            }
            dao.saveAlbums(listOf(AlbumCache(key, session.json.encodeToString(found))))
            found
        }
        val resolved = mutableListOf<TrackMapping>()
        for (track in tracks) {
            var hit = LibrarySyncMatch.choose(track, candidates)
            if (hit == null) {
                for (title in listOf(track.title, Match.stripped(track.title)).distinct()) {
                    session.wait(LibrarySyncEngine.READ_DELAY_MS)
                    hit = session.target.resolveFallbackSong(track, title)
                    if (hit != null) break
                }
            }
            val quality = when {
                hit == null -> "NONE"
                !track.albumTitle.isNullOrBlank() && Match.name(hit.albumTitle.orEmpty()) == Match.name(track.albumTitle) -> "EXACT_ALBUM"
                else -> "ALT_EDITION"
            }
            resolved += TrackMapping(
                sourceTrackId = track.sourceId,
                targetTrackId = hit?.id,
                matchQuality = quality,
                status = if (hit == null) "NOT_FOUND" else "RESOLVED",
            )
        }
        if (resolved.isNotEmpty()) dao.saveMappings(resolved)
    }
}
