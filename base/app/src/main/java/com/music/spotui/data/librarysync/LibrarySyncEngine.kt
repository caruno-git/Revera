/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import androidx.room.withTransaction
import app.myspoti.api.account.SignedOut
import app.myspoti.ytmusic.YtmHttpFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Persist before sending. A lost response is reconciled against the remote account before retry. */
class LibrarySyncEngine(
    private val db: SyncDatabase,
    private val provider: (String) -> SyncProvider,
    private val now: () -> Long = System::currentTimeMillis,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val permitted: suspend (SyncJob) -> Boolean = { true },
    private val resolveConcurrency: Int = 1,
) {
    private val dao = db.sync()
    private val checkedSnapshots = mutableSetOf<String>()

    /** Bounded execution; caller supplies exclusivity shared with import, pause, and foreground work. */
    suspend fun run(maxWrites: Int = 35, maxSteps: Int = 100) {
        var job = dao.job() ?: return
        if (job.paused || job.cooldownUntil > now() || !permitted(job)) return
        if (job.finished) {
            if (job.nextScanAt > now()) return
            refresh(db, now())
            job = dao.job() ?: return
        }
        val session = LibrarySyncSession(
            db = db,
            source = provider(job.source),
            target = provider(job.target),
            now = now,
            wait = wait,
            permitted = permitted,
            checkedSnapshots = checkedSnapshots,
        )
        val snapshotter = LibrarySyncSnapshotter(session)
        val resolver = LibrarySyncResolver(session, resolveConcurrency)
        val applier = LibrarySyncApplier(session)
        try {
            session.checkAccounts(job, requireSource = !job.snapshotDone, force = true)
            repeat(maxSteps) {
                currentCoroutineContext().ensureActive()
                job = dao.job() ?: return
                if (job.paused || job.cooldownUntil > now() || !permitted(job)) return
                if (session.writes >= maxWrites) return
                if (!job.snapshotDone) {
                    snapshotter.snapshot(job)
                    job = dao.job() ?: return
                    if (!job.fast) return@repeat
                }
                val window = dao.pendingTracks(RESOLVE_WINDOW)
                if (window.isNotEmpty()) resolver.resolve(window)
                applier.applyLikes(maxWrites)
                applier.applyPlaylists(maxWrites)
                val remaining = dao.hasRemainingOps() || dao.hasUnfinishedPlaylists()
                val unresolved = dao.hasUnresolvedMappings()
                job = dao.job() ?: return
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
                is SyncAccountChanged -> dao.save(job.copy(paused = true, message = "ACCOUNT_CHANGED"))
                is SyncTargetChanged -> dao.save(job.copy(paused = true, message = "TARGET_CHANGED"))
                is SyncBudgetReached -> dao.save(job.copy(cooldownUntil = e.until, message = "DAILY_LIMIT"))
                is SignedOut -> dao.save(job.copy(paused = true, message = "SIGN_IN"))
                is YtmHttpFailure -> dao.save(
                    job.copy(
                        cooldownUntil = now() + maxOf(2 * 3_600_000L, e.retryAfterMs ?: 0),
                        message = "RETRY",
                    ),
                )
                else -> dao.save(job.copy(cooldownUntil = now() + 2 * 3_600_000L, message = "RETRY"))
            }
        }
    }

    companion object {
        const val DAY = 86_400_000L
        const val DAILY_WRITES = 200
        const val READ_DELAY_MS = 350L
        const val WRITE_DELAY_MIN_MS = 1_200L
        const val WRITE_DELAY_MAX_MS = 2_501L
        const val ACCOUNT_CHECK_TTL_MS = 60_000L
        const val RESOLVE_WINDOW = 80

        suspend fun refresh(db: SyncDatabase, now: Long) = db.withTransaction {
            val dao = db.sync()
            val job = dao.job() ?: return@withTransaction
            dao.save(
                job.copy(
                    snapshotDone = false,
                    likesDone = false,
                    likesCursor = null,
                    likesRead = 0,
                    likesHead = null,
                    orderBase = now,
                    finished = false,
                    message = "SNAPSHOT",
                ),
            )
            dao.savePlaylists(
                dao.playlists().map { it.copy(cursor = null, read = 0, complete = false, head = null, scanCountsJson = "{}") },
            )
        }

        fun isPrefix(actual: List<String>, desired: List<String>): Boolean {
            if (actual.size > desired.size) return false
            for (i in actual.indices) {
                if (actual[i] != desired[i]) return false
            }
            return true
        }
    }
}
