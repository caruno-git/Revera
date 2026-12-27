/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import androidx.room.withTransaction

/** Applies resolved likes and playlist writes against the target provider with prefix reconciliation. */
internal class LibrarySyncApplier(private val session: LibrarySyncSession) {

    suspend fun applyLikes(limit: Int) {
        val dao = session.dao
        val job = dao.job() ?: return
        val ops = if (job.fast) dao.pendingLikeOperationsFast() else dao.pendingLikeOperations()
        if (ops.isEmpty()) return
        val maps = session.mappingsFor(ops)
        val skipped = mutableListOf<SyncOperation>()
        val ready = mutableListOf<Pair<SyncOperation, String>>()
        for (op in ops) {
            val mapping = maps[op.sourceTrackId] ?: continue
            if (mapping.status == "NOT_FOUND") {
                skipped += op.copy(status = "SKIPPED")
                continue
            }
            val targetTrackId = mapping.targetTrackId
            if (targetTrackId == null) {
                if (!job.fast) break else continue
            }
            ready += op to targetTrackId
        }
        if (skipped.isNotEmpty()) dao.saveOperations(skipped)
        if (ready.isEmpty() || session.writes >= limit) return
        session.checkAccounts(session.requireJob())
        val alreadyLiked = if (session.target.likeBatchSize > 1) {
            ready.map { it.second }.distinct().chunked(40).flatMap { session.target.likedBatch(it) }.toSet()
        } else {
            emptySet()
        }
        if (alreadyLiked.isNotEmpty()) {
            val applied = ready.filter { it.second in alreadyLiked }.map { it.first.copy(status = "APPLIED") }
            if (applied.isNotEmpty()) dao.saveOperations(applied)
        }
        val toLike = ready.filter { it.second !in alreadyLiked }
        if (job.fast && session.target.likeBatchSize > 1) {
            for (chunk in toLike.chunked(session.target.likeBatchSize)) {
                if (session.writes >= limit) return
                session.checkAccounts(session.requireJob())
                val sending = session.reserveBatch(chunk.map { it.first })
                session.target.likeBatch(chunk.map { it.second }.distinct())
                dao.saveOperations(sending.map { it.copy(status = "APPLIED") })
            }
        } else {
            for ((op, targetTrackId) in toLike) {
                if (session.writes >= limit) return
                session.checkAccounts(session.requireJob())
                if (session.target.likeBatchSize > 1 || !session.target.liked(targetTrackId)) {
                    session.reserve(op)
                    session.target.like(targetTrackId)
                }
                dao.saveOperations(listOf(op.copy(status = "APPLIED")))
            }
        }
    }

    suspend fun applyPlaylists(limit: Int) {
        val dao = session.dao
        for (initial in dao.completePlaylists()) {
            var playlist = initial
            var ops = dao.playlistAppendOperations(playlist.sourceId)
            val renameOp = dao.operation("rename:${playlist.sourceId}")
            if (ops.all { it.status == "APPLIED" || it.status == "SKIPPED" } && playlist.targetId != null &&
                renameOp?.status == "APPLIED"
            ) {
                continue
            }
            if (session.writes >= limit) return
            val maps = session.mappingsFor(ops)
            val bound = ensureTargetPlaylist(playlist)
            playlist = bound.first
            val targetId = bound.second

            val notFoundOps = ops.filter { maps[it.sourceTrackId]?.status == "NOT_FOUND" && it.status != "SKIPPED" }
            if (notFoundOps.isNotEmpty()) dao.saveOperations(notFoundOps.map { it.copy(status = "SKIPPED") })

            val resolvedPairs = ops.mapNotNull { op ->
                maps[op.sourceTrackId]?.targetTrackId?.let { targetTrackId -> op to targetTrackId }
            }
            val expected = resolvedPairs.map { it.first }
            val desired = resolvedPairs.map { it.second }
            val firstUnapplied = expected.indexOfFirst { it.status != "APPLIED" }
            val minPendingResolvePos = ops.asSequence()
                .filter { maps[it.sourceTrackId]?.status == "PENDING_RESOLVE" }
                .minOfOrNull { it.position } ?: Long.MAX_VALUE
            val blockedByResolve = firstUnapplied >= 0 && minPendingResolvePos < expected[firstUnapplied].position
            val needsRename = expected.all { it.status == "APPLIED" } && renameOp?.status != "APPLIED"
            if (blockedByResolve && !needsRename) continue

            session.checkAccounts(session.requireJob())
            val remote = session.target.allTracks(targetId).toMutableList()
            // The target may be a prefix after an interrupted batch, including repeated recordings.
            if (!LibrarySyncEngine.isPrefix(remote, desired)) throw SyncTargetChanged()
            val alreadyApplied = expected.withIndex()
                .filter { (index, op) -> index < remote.size && op.status != "APPLIED" }
                .map { it.value.copy(status = "APPLIED") }
            if (alreadyApplied.isNotEmpty()) dao.saveOperations(alreadyApplied)
            expected.withIndex().forEach { (index, op) ->
                if (index >= remote.size && op.status == "APPLIED") throw SyncTargetChanged()
            }

            appendPlaylistTracks(targetId, expected, desired, remote, minPendingResolvePos, limit)

            ops = dao.playlistAppendOperations(playlist.sourceId)
            if (ops.all { it.status == "APPLIED" || it.status == "SKIPPED" } && session.writes < limit) {
                renameIfNeeded(playlist, targetId)
            }
        }
    }

    private suspend fun ensureTargetPlaylist(playlist: SourcePlaylist): Pair<SourcePlaylist, String> {
        val existingId = playlist.targetId
        if (existingId != null) return playlist to existingId
        val dao = session.dao
        val key = "create:${playlist.sourceId}"
        val creation = dao.operation(key) ?: SyncOperation(key, "CREATE", playlistId = playlist.sourceId)
        session.checkAccounts(session.requireJob())
        val matches = session.target.playlists().filter {
            it.name == playlist.creationTitle && session.target.editablePlaylist(it.uri)
        }
        if (matches.size > 1) throw SyncTargetChanged()
        val id = matches.singleOrNull()?.uri ?: run {
            // A timed-out create may still appear later. Never blindly create it again.
            if (creation.attempts > 0) throw SyncTargetChanged()
            session.reserve(creation)
            session.target.createPlaylist(playlist.creationTitle)
        }
        val bound = playlist.copy(targetId = id)
        session.db.withTransaction {
            dao.savePlaylists(listOf(bound))
            dao.saveOperations(listOf(creation.copy(status = "APPLIED")))
        }
        return bound to id
    }

    private suspend fun appendPlaylistTracks(
        targetId: String,
        expected: List<SyncOperation>,
        desired: List<String>,
        remote: MutableList<String>,
        minPendingResolvePos: Long,
        limit: Int,
    ) {
        val dao = session.dao
        var dirty = false
        try {
            var index = remote.size
            val maxBatch = session.target.appendBatchSize.coerceAtLeast(1)
            while (index < expected.size && session.writes < limit) {
                val batch = mutableListOf<SyncOperation>()
                val batchIds = mutableListOf<String>()
                while (index + batch.size < expected.size && batch.size < maxBatch) {
                    val pos = index + batch.size
                    val op = expected[pos]
                    // Never jump over an unresolved earlier playlist position, even in fast mode.
                    if (minPendingResolvePos < op.position) break
                    batch += op
                    batchIds += desired[pos]
                }
                if (batch.isEmpty()) break
                if (batch.size == 1 && maxBatch == 1) {
                    session.reserve(batch.single())
                    session.target.append(targetId, batchIds.single())
                } else {
                    session.reserveBatch(batch)
                    session.target.appendBatch(targetId, batchIds)
                }
                dao.saveOperations(batch.map { it.copy(status = "SENT", attempts = it.attempts + 1) })
                remote += batchIds
                dirty = true
                index += batch.size
            }
        } finally {
            // Confirm whole mini-batch once, not a full playlist walk after every append.
            if (dirty) {
                val confirmed = session.target.allTracks(targetId)
                if (!LibrarySyncEngine.isPrefix(confirmed, desired)) throw SyncTargetChanged()
                dao.saveOperations(expected.take(confirmed.size).map { it.copy(status = "APPLIED") })
                if (confirmed.size < remote.size) error("Playlist write not confirmed")
            }
        }
    }

    private suspend fun renameIfNeeded(playlist: SourcePlaylist, targetId: String) {
        val dao = session.dao
        val key = "rename:${playlist.sourceId}"
        val op = dao.operation(key) ?: SyncOperation(key, "RENAME", playlistId = playlist.sourceId)
        if (op.status != "APPLIED") {
            session.reserve(op)
            session.target.renamePlaylist(targetId, playlist.title)
            check(session.target.playlists().any { it.uri == targetId && it.name == playlist.title })
            dao.saveOperations(listOf(op.copy(status = "APPLIED")))
        }
    }
}
