/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.music.spotui.di.Graph
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/** One owner for foreground/background execution, import, and state changes. */
object LibrarySyncRuntime {
    val database by lazy { SyncDatabase.open(Graph.app) }
    private val lock = Mutex()
    private var running: Job? = null
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active
    fun provider(id: String): SyncProvider = when (id) {
        "spotify" -> SpotifySyncProvider()
        "ytmusic" -> YoutubeSyncProvider()
        else -> error("Unknown sync provider")
    }

    suspend fun create(source: String, likes: Boolean, fast: Boolean, wifiCharging: Boolean, selected: List<app.myspoti.api.Playlist>) = lock.withLock {
        check(database.sync().job() == null) { "A backup already exists" }
        require(likes || selected.isNotEmpty())
        val target = if (source == "spotify") "ytmusic" else "spotify"
        val sourceId = provider(source).accountId()
        val targetId = provider(target).accountId()
        database.withTransaction {
            database.sync().save(SyncJob(source = source, target = target, sourceAccount = sourceId,
                targetAccount = targetId, likes = likes, fast = fast, wifiCharging = wifiCharging))
            database.sync().savePlaylists(selected.map {
                SourcePlaylist(it.uri, it.name, creationTitle = "${it.name} [Revera ${java.util.UUID.randomUUID()}]")
            })
        }
        schedule(Graph.app, wifiCharging)
    }

    fun schedule(context: Context, wifiCharging: Boolean) {
        val constraints = Constraints.Builder().setRequiredNetworkType(if (wifiCharging) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(wifiCharging).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("library-backup", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<LibrarySyncWorker>(2, TimeUnit.HOURS).setConstraints(constraints).build())
    }

    suspend fun allowed(job: SyncJob): Boolean {
        if (com.music.spotui.data.DataSaver.active) return false
        val cm = Graph.app.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        if (!job.wifiCharging) return true
        val battery = Graph.app.getSystemService(android.os.BatteryManager::class.java)
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && battery.isCharging
    }

    suspend fun run(manual: Boolean) {
        if (!lock.tryLock()) return
        running = currentCoroutineContext()[Job]
        _active.value = true
        try {
            withTimeoutOrNull(if (manual) 30 * 60_000L else 8 * 60_000L) {
                LibrarySyncEngine(database, ::provider, permitted = ::allowed, resolveConcurrency = 3).run(
                    maxWrites = if (manual) LibrarySyncEngine.DAILY_WRITES else 60,
                    maxSteps = if (manual) 1_000 else 100)
            }
        } finally { _active.value = false; running = null; lock.unlock() }
    }

    suspend fun pause() = withContext(NonCancellable) {
        running?.cancelAndJoin()
        lock.withLock { database.sync().job()?.let { database.sync().save(it.copy(paused = true, message = "PAUSED")) } }
    }

    suspend fun resume() = lock.withLock {
        database.sync().job()?.let { database.sync().save(it.copy(paused = false)) }
    }

    suspend fun refresh() = lock.withLock {
        LibrarySyncEngine.refresh(database, System.currentTimeMillis())
        database.sync().job()?.let { database.sync().save(it.copy(paused = false)) }
    }

    suspend fun configure(fast: Boolean, wifiCharging: Boolean) {
        pause()
        lock.withLock {
            database.sync().job()?.let { database.sync().save(it.copy(fast = fast, wifiCharging = wifiCharging)) }
            schedule(Graph.app, wifiCharging)
        }
    }

    suspend fun export(): String = SyncArchive.export(database)
    suspend fun import(text: String) {
        running?.cancelAndJoin()
        lock.withLock {
            SyncArchive.import(database, text)
            database.sync().job()?.let { schedule(Graph.app, it.wifiCharging) }
        }
    }
}

class LibrarySyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        LibrarySyncRuntime.run(manual = false)
        return Result.success()
    }
}
