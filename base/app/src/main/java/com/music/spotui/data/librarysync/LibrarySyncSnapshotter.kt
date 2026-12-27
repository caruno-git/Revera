/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import androidx.room.withTransaction
import app.myspoti.catalog.Match
import app.myspoti.ytmusic.YtmHttpFailure
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.encodeToString

/** Reads source likes and playlists page by page into [SyncDatabase] with head-change detection. */
internal class LibrarySyncSnapshotter(private val session: LibrarySyncSession) {

    suspend fun snapshot(job: SyncJob) {
        val dao = session.dao
        session.checkAccounts(job, requireSource = true)
        val playlist = if (!job.likes || job.likesDone) dao.firstIncompletePlaylist() else null
        if ((!job.likes || job.likesDone) && playlist == null) {
            dao.save(job.copy(snapshotDone = true, message = "RESOLVE"))
            return
        }
        val cursor = playlist?.cursor ?: job.likesCursor.takeIf { playlist == null }
        val snapshotKey = playlist?.sourceId ?: "likes"
        val previousHead = playlist?.head ?: job.likesHead.takeIf { playlist == null }
        if (cursor != null && session.checkedSnapshots.add(snapshotKey)) {
            val first = session.source.page(playlist?.sourceId, null)
            if (previousHead != null && fingerprint(first) != previousHead) {
                restartSnapshot(job, playlist)
                return
            }
            session.wait(LibrarySyncEngine.READ_DELAY_MS)
        }
        val page = try {
            session.source.page(playlist?.sourceId, cursor)
        } catch (e: YtmHttpFailure) {
            if (cursor != null && e.status == 400) {
                restartSnapshot(job, playlist)
                return
            }
            throw e
        }
        check(page.next == null || page.next != cursor) { "Repeated source page" }
        val head = if (cursor == null) fingerprint(page) else previousHead
        if (cursor != null && page.next == null && head != null) {
            session.wait(LibrarySyncEngine.READ_DELAY_MS)
            if (fingerprint(session.source.page(playlist?.sourceId, null)) != head) {
                restartSnapshot(job, playlist)
                return
            }
        }
        // Rechecking also prevents a read from another account being merged into this snapshot.
        session.checkAccounts(job, requireSource = true)
        persistPage(job, playlist, page, head)
        session.wait(LibrarySyncEngine.READ_DELAY_MS)
    }

    private suspend fun persistPage(
        job: SyncJob,
        playlist: SourcePlaylist?,
        page: SyncSlice,
        head: String?,
    ) {
        val dao = session.dao
        val songIds = page.songs.map { it.uri }.distinct()
        val old = songIds.chunked(500).flatMap { dao.tracksByIds(it) }.associateBy { it.sourceId }
        val existingMappings = songIds.chunked(500).flatMap { dao.existingMappingIds(it) }.toSet()
        val rows = page.songs.mapIndexed { index, t ->
            val previous = old[t.uri]
            SourceTrack(
                sourceId = t.uri,
                title = t.name,
                normalizedTitle = Match.title(t.name),
                artist = t.artists.firstOrNull()?.name.orEmpty(),
                albumId = t.album?.uri,
                albumTitle = t.album?.name,
                durationMs = t.durationMs,
                isExplicit = if (session.source.id == "ytmusic" && !t.explicit) null else t.explicit,
                likedOrder = if (playlist == null) {
                    previous?.likedOrder ?: (job.orderBase - (job.likesRead + index))
                } else {
                    previous?.likedOrder
                },
            )
        }
        val likeKeys = if (playlist == null) rows.map { "like:${it.sourceId}" }.distinct() else emptyList()
        val existingOps = if (likeKeys.isEmpty()) {
            emptySet()
        } else {
            likeKeys.chunked(500).flatMap { dao.existingOperationKeys(it) }.toSet()
        }
        session.db.withTransaction {
            dao.saveTracks(rows)
            dao.saveMappings(
                rows.mapNotNull { if (it.sourceId in existingMappings) null else TrackMapping(it.sourceId) },
            )
            if (playlist == null) {
                dao.saveOperations(
                    rows.mapNotNull { row ->
                        val order = row.likedOrder ?: return@mapNotNull null
                        SyncOperation("like:${row.sourceId}", "LIKE", row.sourceId, position = order)
                    }.filter { op -> op.key !in existingOps },
                )
                dao.save(
                    job.copy(
                        likesCursor = page.next,
                        likesRead = job.likesRead + page.songs.size,
                        likesDone = page.next == null,
                        likesHead = head,
                        message = "SNAPSHOT",
                    ),
                )
            } else {
                val oldItems = dao.playlistItems(playlist.sourceId)
                val rowKeys = oldItems.map { it.sourceRowKey }.toMutableSet()
                var position = (oldItems.maxOfOrNull { it.position } ?: -1) + 1
                val counts = session.json.decodeFromString<Map<String, Int>>(playlist.scanCountsJson).toMutableMap()
                val items = rows.mapIndexedNotNull { index, t ->
                    val occurrence = (counts[t.sourceId] ?: 0) + 1
                    counts[t.sourceId] = occurrence
                    val rowKey = page.songs[index].uid?.takeIf { it.isNotBlank() }?.let { "uid:$it" }
                        ?: "${t.sourceId}:$occurrence"
                    if (!rowKeys.add(rowKey)) null else SyncPlaylistItem(playlist.sourceId, position++, t.sourceId, rowKey)
                }
                dao.saveItems(items)
                dao.saveOperations(
                    items.map {
                        SyncOperation("item:${it.playlistId}:${it.position}", "APPEND", it.sourceTrackId, it.playlistId, it.position)
                    },
                )
                dao.savePlaylists(
                    listOf(
                        playlist.copy(
                            cursor = page.next,
                            read = playlist.read + rows.size,
                            head = head,
                            scanCountsJson = session.json.encodeToString(counts),
                            complete = page.next == null,
                        ),
                    ),
                )
                dao.save(job.copy(message = "SNAPSHOT"))
            }
        }
    }

    private fun fingerprint(page: SyncSlice): String = MessageDigest.getInstance("SHA-256")
        .digest(page.songs.joinToString("|") { "${it.uri}:${it.uid.orEmpty()}" }.toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private suspend fun restartSnapshot(job: SyncJob, playlist: SourcePlaylist?) = session.db.withTransaction {
        if (playlist == null) {
            session.dao.save(job.copy(likesCursor = null, likesRead = 0, likesHead = null, orderBase = session.now()))
        } else {
            session.dao.savePlaylists(listOf(playlist.copy(cursor = null, read = 0, head = null, scanCountsJson = "{}")))
        }
    }
}
