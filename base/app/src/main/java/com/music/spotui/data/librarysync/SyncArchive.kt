/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import androidx.room.withTransaction
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Explicit allowlist, not a dump of application preferences or transport state. */
@Serializable
data class SyncArchive(
    val version: Int = 1, val job: SyncJob,
    val tracks: List<SourceTrack>, val playlists: List<SourcePlaylist>, val items: List<SyncPlaylistItem>,
    val mappings: List<TrackMapping>, val albums: List<AlbumCache>, val operations: List<SyncOperation>,
) {
    fun validate() {
        require(version == 1 && job.id == 1)
        require(setOf(job.source, job.target) == setOf("spotify", "ytmusic"))
        require(job.sourceAccount.isNotBlank() && job.targetAccount.isNotBlank())
        require(tracks.size <= 200_000 && items.size <= 1_000_000 && playlists.size <= 10_000)
        fun <T> unique(rows: List<T>, key: (T) -> String) { require(rows.map(key).toSet().size == rows.size) }
        unique(tracks) { it.sourceId }; unique(playlists) { it.sourceId }; unique(mappings) { it.sourceTrackId }
        unique(operations) { it.key }; unique(items) { "${it.playlistId}|${it.position}" }; unique(albums) { it.sourceAlbumKey }
        val ids = tracks.map { it.sourceId }.toSet()
        val lists = playlists.map { it.sourceId }.toSet()
        require(tracks.all { it.sourceId.startsWith("${job.source}:track:") && it.durationMs >= 0 })
        require(playlists.all { it.sourceId.startsWith("${job.source}:playlist:") && (it.targetId == null || it.targetId.startsWith("${job.target}:playlist:")) })
        require(items.all { it.sourceTrackId in ids && it.playlistId in lists && it.position >= 0 })
        require(mappings.all { it.sourceTrackId in ids && it.status in setOf("PENDING_RESOLVE", "RESOLVED", "NOT_FOUND") &&
            it.matchQuality in setOf("NONE", "EXACT_ALBUM", "ALT_EDITION") &&
            (if (it.status == "RESOLVED") it.targetTrackId?.startsWith("${job.target}:track:") == true else it.targetTrackId == null) })
        require(mappings.size == tracks.size)
        require(operations.all { it.kind in setOf("LIKE", "APPEND", "CREATE", "RENAME") &&
            it.status in setOf("PENDING", "IN_FLIGHT", "SENT", "APPLIED", "SKIPPED") && it.attempts >= 0 &&
            (if (it.kind == "LIKE") it.sourceTrackId in ids else it.playlistId in lists) &&
            (it.kind != "APPEND" || it.sourceTrackId in ids) })
        // Validate cached IDs as well: imports may not manufacture writes to arbitrary provider URIs.
        albums.forEach { row ->
            val candidates = Json.decodeFromString<List<SyncCandidate>>(row.candidatesJson)
            require(candidates.all { it.id.startsWith("${job.target}:track:") })
        }
    }

    companion object {
        val codec = Json { encodeDefaults = true }
        suspend fun export(db: SyncDatabase): String = db.withTransaction {
            val d = db.sync()
            val job = requireNotNull(d.job())
            codec.encodeToString(SyncArchive(job = job.copy(paused = true, likesCursor = null, message = "IMPORTED"),
                tracks = d.tracks(), playlists = d.playlists().map { it.copy(cursor = null) }, items = d.items(),
                mappings = d.mappings(), albums = d.albums(), operations = d.operations()))
        }

        suspend fun import(db: SyncDatabase, text: String) {
            require(text.length <= 64 * 1024 * 1024)
            val archive = codec.decodeFromString<SyncArchive>(text)
            archive.validate()
            db.withTransaction {
                val d = db.sync()
                d.clearJobs(); d.clearItems(); d.clearOperations(); d.clearMappings(); d.clearAlbums(); d.clearPlaylists(); d.clearTracks()
                // Incomplete walks restart with deduplication; expiring continuation tokens are not exported.
                d.save(archive.job.copy(paused = true, message = "IMPORTED", likesCursor = null,
                    likesRead = if (archive.job.likesDone) archive.job.likesRead else 0))
                d.saveTracks(archive.tracks)
                d.savePlaylists(archive.playlists.map { if (it.complete) it else it.copy(cursor = null, read = 0, head = null, scanCountsJson = "{}") })
                d.saveItems(archive.items); d.saveMappings(archive.mappings)
                d.saveAlbums(archive.albums)
                d.saveOperations(archive.operations)
                // Local budget deliberately survives replacement of the portable database.
                val key = "${archive.job.target}|${archive.job.targetAccount}"
                val old = d.budget(key)
                // A new device cannot know mutations made since export. Reserve a day after import.
                d.saveBudget(SyncBudget(key, System.currentTimeMillis(), maxOf(old?.used ?: 0, LibrarySyncEngine.DAILY_WRITES)))
            }
        }
    }
}
