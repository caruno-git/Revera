/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import androidx.room.withTransaction
import app.myspoti.catalog.Match
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Persist before sending. A lost response is reconciled against the remote account before retry. */
class LibrarySyncEngine(
    private val db: SyncDatabase,
    private val provider: (String) -> SyncProvider,
    private val now: () -> Long = System::currentTimeMillis,
    private val wait: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val permitted: suspend (SyncJob) -> Boolean = { true },
) {
    private val dao = db.sync()
    private val json = Json
    private var writes = 0
    private val checkedSnapshots = mutableSetOf<String>()
    private lateinit var source: SyncProvider
    private lateinit var target: SyncProvider

    /** Bounded execution; caller supplies exclusivity shared with import, pause, and foreground work. */
    suspend fun run(maxWrites: Int = 35, maxSteps: Int = 100) {
        var job = dao.job() ?: return
        if (job.paused || job.cooldownUntil > now() || !permitted(job)) return
        if (job.finished) {
            if (job.nextScanAt > now()) return
            refresh(db, now())
            job = dao.job()!!
        }
        source = provider(job.source)
        target = provider(job.target)
        writes = 0
        try {
            checkAccounts(job, requireSource = !job.snapshotDone)
            repeat(maxSteps) {
                currentCoroutineContext().ensureActive()
                job = dao.job() ?: return
                if (job.paused || job.cooldownUntil > now() || !permitted(job)) return
                if (writes >= maxWrites) return
                if (!job.snapshotDone) {
                    snapshot(job)
                    job = dao.job()!!
                    if (!job.fast) return@repeat
                }
                val pending = dao.mappings().filter { it.status == "PENDING_RESOLVE" }.map { it.sourceTrackId }.toSet()
                val window = dao.tracks().filter { it.sourceId in pending }
                    .sortedWith(compareBy<SourceTrack> { it.likedOrder ?: Long.MAX_VALUE }.thenBy { it.sourceId }).take(40)
                if (window.isNotEmpty()) resolve(window)
                applyLikes(maxWrites)
                applyPlaylists(maxWrites)
                val remaining = dao.operations().any { it.status != "APPLIED" && it.status != "SKIPPED" } ||
                    dao.playlists().any { p -> p.targetId == null || dao.operations().none { it.key == "rename:${p.sourceId}" && it.status == "APPLIED" } }
                val unresolved = dao.mappings().any { it.status == "PENDING_RESOLVE" }
                job = dao.job()!!
                if (job.snapshotDone && !remaining && !unresolved) {
                    dao.save(job.copy(finished = true, nextScanAt = now() + DAY, message = "DONE"))
                    return
                }
                if (window.isEmpty() && job.snapshotDone) return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Portable status never contains raw transport errors, response JSON, tokens or headers.
            job = dao.job() ?: return
            when (e) {
                is AccountChanged -> dao.save(job.copy(paused = true, message = "ACCOUNT_CHANGED"))
                is TargetChanged -> dao.save(job.copy(paused = true, message = "TARGET_CHANGED"))
                is BudgetReached -> dao.save(job.copy(cooldownUntil = e.until, message = "DAILY_LIMIT"))
                is app.myspoti.api.account.SignedOut -> dao.save(job.copy(paused = true, message = "SIGN_IN"))
                is app.myspoti.ytmusic.YtmHttpFailure -> dao.save(job.copy(
                    cooldownUntil = now() + maxOf(2 * 3_600_000L, e.retryAfterMs ?: 0), message = "RETRY"))
                else -> dao.save(job.copy(cooldownUntil = now() + 2 * 3_600_000L, message = "RETRY"))
            }
        }
    }

    private suspend fun checkAccounts(job: SyncJob, requireSource: Boolean = false) {
        if ((requireSource && source.accountId() != job.sourceAccount) || target.accountId() != job.targetAccount) throw AccountChanged()
    }

    private suspend fun snapshot(job: SyncJob) {
        checkAccounts(job, requireSource = true)
        val playlist = if (!job.likes || job.likesDone) dao.playlists().firstOrNull { !it.complete } else null
        if ((!job.likes || job.likesDone) && playlist == null) {
            dao.save(job.copy(snapshotDone = true, message = "RESOLVE")); return
        }
        val cursor = playlist?.cursor ?: job.likesCursor.takeIf { playlist == null }
        val snapshotKey = playlist?.sourceId ?: "likes"
        val previousHead = playlist?.head ?: job.likesHead.takeIf { playlist == null }
        if (cursor != null && checkedSnapshots.add(snapshotKey)) {
            val first = source.page(playlist?.sourceId, null)
            if (previousHead != null && fingerprint(first) != previousHead) {
                restartSnapshot(job, playlist); return
            }
            wait(1_200)
        }
        val page = try { source.page(playlist?.sourceId, cursor) }
        catch (e: app.myspoti.ytmusic.YtmHttpFailure) {
            if (cursor != null && e.status == 400) { restartSnapshot(job, playlist); return }
            throw e
        }
        check(page.next == null || page.next != cursor) { "Repeated source page" }
        val head = if (cursor == null) fingerprint(page) else previousHead
        if (cursor != null && page.next == null && head != null) {
            wait(1_200)
            if (fingerprint(source.page(playlist?.sourceId, null)) != head) { restartSnapshot(job, playlist); return }
        }
        // Rechecking also prevents a read from another account being merged into this snapshot.
        checkAccounts(job, requireSource = true)
        val old = dao.tracks().associateBy { it.sourceId }
        val maps = dao.mappings().associateBy { it.sourceTrackId }
        val existingOps = dao.operations().map { it.key }.toSet()
        val rows = page.songs.mapIndexed { index, t ->
            val previous = old[t.uri]
            SourceTrack(t.uri, t.name, Match.title(t.name), t.artists.firstOrNull()?.name.orEmpty(),
                t.album?.uri, t.album?.name, t.durationMs, if (source.id == "ytmusic" && !t.explicit) null else t.explicit,
                likedOrder = if (playlist == null) previous?.likedOrder ?: job.orderBase - (job.likesRead + index) else previous?.likedOrder)
        }
        db.withTransaction {
            dao.saveTracks(rows)
            dao.saveMappings(rows.mapNotNull { if (it.sourceId in maps) null else TrackMapping(it.sourceId) })
            if (playlist == null) {
                dao.saveOperations(rows.map { SyncOperation("like:${it.sourceId}", "LIKE", it.sourceId, position = it.likedOrder!!) }
                    .filter { op -> op.key !in existingOps })
                dao.save(job.copy(likesCursor = page.next, likesRead = job.likesRead + page.songs.size,
                    likesDone = page.next == null, likesHead = head, message = "SNAPSHOT"))
            } else {
                val oldItems = dao.items().filter { it.playlistId == playlist.sourceId }
                val rowKeys = oldItems.map { it.sourceRowKey }.toMutableSet()
                var position = (oldItems.maxOfOrNull { it.position } ?: -1) + 1
                val counts = json.decodeFromString<Map<String, Int>>(playlist.scanCountsJson).toMutableMap()
                val items = rows.mapIndexedNotNull { index, t ->
                    val occurrence = (counts[t.sourceId] ?: 0) + 1
                    counts[t.sourceId] = occurrence
                    val rowKey = page.songs[index].uid?.takeIf { it.isNotBlank() }?.let { "uid:$it" } ?: "${t.sourceId}:$occurrence"
                    if (!rowKeys.add(rowKey)) null else SyncPlaylistItem(playlist.sourceId, position++, t.sourceId, rowKey)
                }
                dao.saveItems(items)
                dao.saveOperations(items.map { SyncOperation("item:${it.playlistId}:${it.position}", "APPEND", it.sourceTrackId, it.playlistId, it.position) })
                dao.savePlaylists(listOf(playlist.copy(cursor = page.next, read = playlist.read + rows.size, head = head,
                    scanCountsJson = json.encodeToString(counts), complete = page.next == null)))
                dao.save(job.copy(message = "SNAPSHOT"))
            }
        }
        wait(1_200)
    }

    private fun fingerprint(page: SyncSlice): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(page.songs.joinToString("|") { "${it.uri}:${it.uid.orEmpty()}" }.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private suspend fun restartSnapshot(job: SyncJob, playlist: SourcePlaylist?) = db.withTransaction {
        if (playlist == null) dao.save(job.copy(likesCursor = null, likesRead = 0, likesHead = null, orderBase = now()))
        else {
            dao.savePlaylists(listOf(playlist.copy(cursor = null, read = 0, head = null, scanCountsJson = "{}")))
        }
    }

    private suspend fun resolve(window: List<SourceTrack>) {
        dao.job()?.let { dao.save(it.copy(message = "RESOLVE")) }
        for ((key, tracks) in window.groupBy { it.albumId ?: "${it.artist}|${it.albumTitle.orEmpty()}" }) {
            val cached = dao.albums().firstOrNull { it.sourceAlbumKey == key }
            val candidates: List<SyncCandidate> = if (cached != null) json.decodeFromString(cached.candidatesJson) else {
                val first = tracks.first()
                val found = mutableListOf<SyncCandidate>()
                if (!first.albumTitle.isNullOrBlank()) {
                    wait(1_200)
                    val releases = target.searchAlbums("${first.albumTitle} ${first.artist}")
                        .filter { Match.title(it.name) == Match.title(first.albumTitle) && Match.artistFit(first.artist, it.artists.map { a -> a.name }) >= 0.85 }
                        .sortedByDescending { Match.name(it.name) == Match.name(first.albumTitle) }.take(3)
                    for (release in releases) { wait(1_200); found += target.albumTracks(release.uri) }
                }
                dao.saveAlbums(listOf(AlbumCache(key, json.encodeToString(found))))
                found
            }
            for (track in tracks) {
                var hit = LibrarySyncMatch.choose(track, candidates)
                if (hit == null) {
                    for (title in listOf(track.title, Match.stripped(track.title)).distinct()) {
                        wait(1_200)
                        hit = LibrarySyncMatch.choose(track, target.searchSongs("$title ${track.artist}"))
                        if (hit != null) break
                    }
                }
                val quality = when {
                    hit == null -> "NONE"
                    !track.albumTitle.isNullOrBlank() && Match.name(hit.albumTitle.orEmpty()) == Match.name(track.albumTitle) -> "EXACT_ALBUM"
                    else -> "ALT_EDITION"
                }
                dao.saveMappings(listOf(TrackMapping(track.sourceId, hit?.id, quality, if (hit == null) "NOT_FOUND" else "RESOLVED")))
            }
        }
        dao.job()?.let { dao.save(it.copy(message = "APPLY")) }
    }

    private suspend fun reserve(op: SyncOperation): SyncOperation {
        currentCoroutineContext().ensureActive()
        val job = dao.job() ?: throw CancellationException()
        if (job.paused || !permitted(job)) throw CancellationException()
        checkAccounts(job)
        val key = "${job.target}|${job.targetAccount}"
        val budget = dao.budget(key)?.takeIf { now() < it.windowStart + DAY } ?: SyncBudget(key, now(), 0)
        if (budget.used >= DAILY_WRITES) throw BudgetReached(budget.windowStart + DAY)
        wait((budget.nextWriteAt - now()).coerceAtLeast(0))
        checkAccounts(dao.job()!!)
        if (!permitted(dao.job()!!)) throw CancellationException()
        val sending = op.copy(status = "IN_FLIGHT", attempts = op.attempts + 1)
        db.withTransaction {
            dao.saveBudget(budget.copy(used = budget.used + 1, nextWriteAt = now() + kotlin.random.Random.nextLong(2_500, 6_001)))
            dao.saveOperations(listOf(sending))
        }
        writes++
        return sending
    }

    private suspend fun applyLikes(limit: Int) {
        val maps = dao.mappings().associateBy { it.sourceTrackId }
        val job = dao.job()!!
        val ops = dao.operations().filter { it.kind == "LIKE" && it.status != "APPLIED" && it.status != "SKIPPED" }
        for (op in if (job.fast) ops.sortedBy { it.key } else ops.sortedBy { it.position }) {
            if (writes >= limit) return
            val mapping = maps[op.sourceTrackId] ?: continue
            if (mapping.status == "NOT_FOUND") { dao.saveOperations(listOf(op.copy(status = "SKIPPED"))); continue }
            if (mapping.targetTrackId == null) { if (!job.fast) return else continue }
            checkAccounts(dao.job()!!)
            if (!target.liked(mapping.targetTrackId)) {
                reserve(op)
                target.like(mapping.targetTrackId)
            }
            dao.saveOperations(listOf(op.copy(status = "APPLIED")))
        }
    }

    private suspend fun applyPlaylists(limit: Int) {
        val maps = dao.mappings().associateBy { it.sourceTrackId }
        for (initial in dao.playlists().filter { it.complete }) {
            var playlist = initial
            var ops = dao.operations().filter { it.kind == "APPEND" && it.playlistId == playlist.sourceId }.sortedBy { it.position }
            if (ops.all { it.status in setOf("APPLIED", "SKIPPED") } && playlist.targetId != null &&
                dao.operations().any { it.key == "rename:${playlist.sourceId}" && it.status == "APPLIED" }) continue
            if (writes >= limit) return
            if (playlist.targetId == null) {
                val key = "create:${playlist.sourceId}"
                val creation = dao.operations().firstOrNull { it.key == key } ?: SyncOperation(key, "CREATE", playlistId = playlist.sourceId)
                checkAccounts(dao.job()!!)
                val matches = target.playlists().filter { it.name == playlist.creationTitle && target.editablePlaylist(it.uri) }
                if (matches.size > 1) throw TargetChanged()
                val id = matches.singleOrNull()?.uri ?: run {
                    // A timed-out create may still appear later. Never blindly create it again.
                    if (creation.attempts > 0) throw TargetChanged()
                    reserve(creation)
                    target.createPlaylist(playlist.creationTitle)
                }
                playlist = playlist.copy(targetId = id)
                db.withTransaction { dao.savePlaylists(listOf(playlist)); dao.saveOperations(listOf(creation.copy(status = "APPLIED"))) }
            }
            val targetId = playlist.targetId!!
            checkAccounts(dao.job()!!)
            val remote = target.allTracks(targetId).toMutableList()
            val expected = ops.filter { maps[it.sourceTrackId]?.targetTrackId != null }
            val desired = expected.map { maps.getValue(it.sourceTrackId).targetTrackId!! }
            // The target may be a prefix after an interrupted batch, including repeated recordings.
            if (!isPrefix(remote, desired)) throw TargetChanged()
            for ((index, op) in expected.withIndex()) {
                if (index < remote.size) dao.saveOperations(listOf(op.copy(status = "APPLIED")))
                else if (op.status == "APPLIED") throw TargetChanged()
            }
            for (op in ops.filter { maps[it.sourceTrackId]?.status == "NOT_FOUND" }) dao.saveOperations(listOf(op.copy(status = "SKIPPED")))
            var dirty = false
            try {
                for ((index, op) in expected.withIndex()) {
                    if (index < remote.size) continue
                    // Never jump over an unresolved earlier playlist position, even in fast mode.
                    if (ops.any { it.position < op.position && maps[it.sourceTrackId]?.status == "PENDING_RESOLVE" }) break
                    if (writes >= limit) break
                    reserve(op)
                    target.append(targetId, desired[index])
                    dao.saveOperations(listOf(op.copy(status = "SENT", attempts = op.attempts + 1)))
                    remote += desired[index]
                    dirty = true
                }
            } finally {
                // Confirm whole mini-batch once, not a full playlist walk after every append.
                if (dirty) {
                    val confirmed = target.allTracks(targetId)
                    if (!isPrefix(confirmed, desired)) throw TargetChanged()
                    dao.saveOperations(expected.take(confirmed.size).map { it.copy(status = "APPLIED") })
                    if (confirmed.size < remote.size) error("Playlist write not confirmed")
                }
            }
            ops = dao.operations().filter { it.kind == "APPEND" && it.playlistId == playlist.sourceId }
            if (ops.all { it.status in setOf("APPLIED", "SKIPPED") } && writes < limit) {
                val key = "rename:${playlist.sourceId}"
                val op = dao.operations().firstOrNull { it.key == key } ?: SyncOperation(key, "RENAME", playlistId = playlist.sourceId)
                if (op.status != "APPLIED") {
                    reserve(op); target.renamePlaylist(targetId, playlist.title)
                    check(target.playlists().any { it.uri == targetId && it.name == playlist.title })
                    dao.saveOperations(listOf(op.copy(status = "APPLIED")))
                }
            }
        }
    }

    private class AccountChanged : Exception()
    private class TargetChanged : Exception()
    private class BudgetReached(val until: Long) : Exception()
    companion object {
        const val DAY = 86_400_000L
        const val DAILY_WRITES = 200
        suspend fun refresh(db: SyncDatabase, now: Long) = db.withTransaction {
            val dao = db.sync()
            val job = dao.job() ?: return@withTransaction
            dao.save(job.copy(snapshotDone = false, likesDone = false, likesCursor = null, likesRead = 0,
                likesHead = null, orderBase = now, finished = false, message = "SNAPSHOT"))
            dao.savePlaylists(dao.playlists().map { it.copy(cursor = null, read = 0, complete = false, head = null, scanCountsJson = "{}") })
        }
        fun isPrefix(actual: List<String>, desired: List<String>) = actual.size <= desired.size && actual == desired.take(actual.size)
    }
}
