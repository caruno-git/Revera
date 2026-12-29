/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlin.random.Random

internal class SyncAccountChanged : Exception()
internal class SyncTargetChanged : Exception()
internal class SyncBudgetReached(val until: Long) : Exception()

/** Shared per-run state, account-identity caching, and write-budget reservation for [LibrarySyncEngine]. */
internal class LibrarySyncSession(
    val db: SyncDatabase,
    val source: SyncProvider,
    val target: SyncProvider,
    val now: () -> Long,
    val wait: suspend (Long) -> Unit,
    val permitted: suspend (SyncJob) -> Boolean,
    val checkedSnapshots: MutableSet<String>,
) {
    val dao: SyncDao = db.sync()
    val json: Json = Json
    var writes: Int = 0
        private set

    private var lastSourceCheckAt: Long = Long.MIN_VALUE
    private var lastTargetCheckAt: Long = Long.MIN_VALUE

    suspend fun requireJob(): SyncJob = dao.job() ?: throw CancellationException("Sync job removed")

    suspend fun checkAccounts(job: SyncJob, requireSource: Boolean = false, force: Boolean = false) {
        val t = now()
        if (requireSource && (force || lastSourceCheckAt == Long.MIN_VALUE || t - lastSourceCheckAt >= LibrarySyncEngine.ACCOUNT_CHECK_TTL_MS)) {
            if (source.accountId() != job.sourceAccount) throw SyncAccountChanged()
            lastSourceCheckAt = t
        }
        if (force || lastTargetCheckAt == Long.MIN_VALUE || t - lastTargetCheckAt >= LibrarySyncEngine.ACCOUNT_CHECK_TTL_MS) {
            if (target.accountId() != job.targetAccount) throw SyncAccountChanged()
            lastTargetCheckAt = t
        }
    }

    suspend fun reserveBatch(ops: List<SyncOperation>): List<SyncOperation> {
        currentCoroutineContext().ensureActive()
        val job = requireJob()
        if (job.paused || !permitted(job)) throw CancellationException()
        checkAccounts(job)
        val key = "${job.target}|${job.targetAccount}"
        val budget = dao.budget(key)?.takeIf { now() < it.windowStart + LibrarySyncEngine.DAY }
            ?: SyncBudget(key, now(), 0)
        if (budget.used >= LibrarySyncEngine.DAILY_WRITES) {
            throw SyncBudgetReached(budget.windowStart + LibrarySyncEngine.DAY)
        }
        wait((budget.nextWriteAt - now()).coerceAtLeast(0))
        val latestJob = requireJob()
        checkAccounts(latestJob)
        if (!permitted(latestJob)) throw CancellationException()
        val sending = ops.map { it.copy(status = "IN_FLIGHT", attempts = it.attempts + 1) }
        db.withTransaction {
            dao.saveBudget(
                budget.copy(
                    used = budget.used + 1,
                    nextWriteAt = now() + Random.nextLong(
                        LibrarySyncEngine.WRITE_DELAY_MIN_MS,
                        LibrarySyncEngine.WRITE_DELAY_MAX_MS,
                    ),
                ),
            )
            dao.saveOperations(sending)
        }
        writes++
        return sending
    }

    suspend fun reserve(op: SyncOperation): SyncOperation = reserveBatch(listOf(op)).single()

    suspend fun mappingsFor(ops: List<SyncOperation>): Map<String, TrackMapping> {
        val ids = ops.map { it.sourceTrackId }.filter { it.isNotEmpty() }.distinct()
        if (ids.isEmpty()) return emptyMap()
        return ids.chunked(500).flatMap { dao.mappingsByIds(it) }.associateBy { it.sourceTrackId }
    }
}
