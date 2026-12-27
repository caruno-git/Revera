package com.music.spotui.data.offline

import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import app.myspoti.engine.R
import com.music.spotui.data.DataSaver
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.MediaLibrary
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.LyricsOfflinePref
import com.music.spotui.data.preferences.isDownloadsEnabled
import com.music.spotui.data.writeTextSafely
import com.music.spotui.di.Graph
import com.music.spotui.extensions.Extensions
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/**
 * Queue state machine, worker pool, pending persistence, and status updates for [OfflineDownloader].
 */
internal object OfflineDownloadQueue {
    private const val TAG = "Offline"
    private const val WORKERS = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Songs queued, downloading, or whose download did not succeed (for the Downloaded list). */
    val requests: SnapshotStateMap<String, OfflineDownloader.Request> = mutableStateMapOf()
    private val queue = Channel<OfflineDownloader.Request>(Channel.UNLIMITED)
    /** Requests not finished yet, in order (persisted: a restart resumes them). */
    private val pending = LinkedHashMap<String, OfflineDownloader.Request>()
    private val running = ConcurrentHashMap<String, Job>()
    @Volatile private var started = false

    private fun start() {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            repeat(WORKERS) { scope.launch { for (r in queue) work(r) } }
        }
    }

    /** Re-queues what was waiting when the app last stopped. */
    fun resumePending() {
        // Read off the main thread (the app is already drawing): the queue fills a moment later.
        scope.launch {
            val saved = runCatching {
                val a = JSONArray(OfflineStore.pendingFile.readText())
                (0 until a.length()).map { OfflineDownloader.Request.fromJson(a.getJSONObject(it)) }
            }.getOrDefault(emptyList())
            if (saved.isNotEmpty()) enqueueAll(saved)
            DownloadNotifier.changed()
        }
    }

    /**
     * Whether a download can start now, said in a toast when not: downloads switched off in
     * Settings (instead of a list of failed songs), or no extension giving download files (where to
     * get one, for a download the user asked for). A list is only marked downloaded when this holds.
     */
    fun ready(auto: Boolean = false): Boolean {
        if (!isDownloadsEnabled(Graph.app)) {
            scope.launch(Dispatchers.Main) {
                Toast.makeText(Graph.app, R.string.downloads_off_toast, Toast.LENGTH_LONG).show()
            }
            return false
        }
        if (!Extensions.hasDownloadSource()) {
            if (!auto) scope.launch(Dispatchers.Main) {
                Toast.makeText(Graph.app, R.string.downloads_need_source, Toast.LENGTH_LONG).show()
            }
            return false
        }
        return true
    }

    fun enqueue(
        songs: List<SongsModel>,
        quality: DownloadQuality? = null,
        auto: Boolean = false,
        sourceId: String? = null,
    ) {
        if (!ready(auto)) return
        if (auto) {
            // Automatic downloads wait for Wi-Fi (never the user's mobile data): the next sync takes them.
            if (DataSaver.metered || !OfflineStore.isOnline(Graph.app)) {
                OfflineCollections.waitForWifi()
                return
            }
        } else if (DataSaver.metered) {
            // Asked for by the user on mobile data: it goes ahead, but they are told.
            scope.launch(Dispatchers.Main) {
                Toast.makeText(Graph.app, R.string.download_on_mobile_data, Toast.LENGTH_LONG).show()
            }
        }
        val q = quality?.let { DownloadQuality.saved(it.name) }?.name.orEmpty()
        val src = sourceId?.trim().orEmpty()
        // Episodes go to PodcastDownloader: their id is no track id, so the download-source lookup
        // would 404 (or worse, match an unrelated recording by title).
        val items = songs
            .filter { OfflineSongKey.of(it).isNotBlank() && !isEpisodeKey(OfflineSongKey.of(it)) }
            .map { OfflineDownloader.Request.of(it).copy(quality = q, sourceId = src) }
        enqueueAll(items)
    }

    /** Removes any existing copy of [song] synchronously on IO and re-queues it from [sourceId] (if set). */
    fun redownload(
        song: SongsModel,
        quality: DownloadQuality? = null,
        sourceId: String? = null,
    ) {
        val key = OfflineSongKey.of(song)
        if (key.isBlank() || isEpisodeKey(key) || !ready(auto = false)) return
        cancel(key)
        val q = quality?.let { DownloadQuality.saved(it.name) }?.name.orEmpty()
        val src = sourceId?.trim().orEmpty()
        scope.launch {
            OfflineStore.remove(key)
            enqueueAll(listOf(OfflineDownloader.Request.of(song).copy(quality = q, sourceId = src)))
        }
    }

    private fun enqueueAll(list: List<OfflineDownloader.Request>) {
        val added = synchronized(pending) {
            list.filter { r ->
                // Last guard before the track download path, whatever the caller (resume, retry, list).
                !isEpisodeKey(r.trackId) &&
                    !OfflineStore.isDownloaded(r.trackId) && pending.putIfAbsent(r.trackId, r) == null
            }.also { if (it.isNotEmpty()) savePending() }
        }
        if (added.isEmpty()) return
        scope.launch(Dispatchers.Main) {
            added.forEach {
                requests[it.trackId] = it
                OfflineStore.status[it.trackId] = OfflineStatus.Queued
            }
            DownloadNotifier.changed()
        }
        start()
        added.forEach { queue.trySend(it) }
    }

    /**
     * The account's downloads are put away (sign-out, another account signing in): the queue is
     * dropped from memory only (its file goes with the account's folder) and the running downloads
     * stop, waited for a moment so none finishes into the next account's folder.
     */
    suspend fun forgetSession() {
        synchronized(pending) { pending.clear() }
        val jobs = running.values.toList()
        running.clear()
        jobs.forEach { it.cancel() }
        withTimeoutOrNull(5_000) { jobs.forEach { it.join() } }
        withContext(Dispatchers.Main) { requests.clear() }
        DownloadNotifier.changed()
    }

    /** Stops a queued or running download (and forgets a failed one). */
    fun cancel(trackId: String) {
        synchronized(pending) { if (pending.remove(trackId) != null) savePending() }
        running.remove(trackId)?.cancel()
        scope.launch(Dispatchers.Main) {
            OfflineStore.status.remove(trackId)
            OfflineStore.qualityFailures.remove(trackId)
            requests.remove(trackId)
            DownloadNotifier.changed()
        }
    }

    /**
     * Stops every running and queued download and empties the queue. Unlike [removeAll], it
     * deletes nothing: finished songs stay in [OfflineStore.tracks] and in the index, and a
     * cancelled download only drops its own partial file in the temp folder.
     */
    fun stopAll() {
        // The queue survives a restart through pending.json: clearing it here is what makes the
        // stop stick, instead of the downloads resuming at the next launch.
        val ids = synchronized(pending) {
            pending.keys.toList().also {
                pending.clear()
                savePending()
            }
        }
        // Running jobs may not all be in `pending` any more; cancel them by their own handle.
        val activeIds = running.keys.toList()
        running.values.forEach { it.cancel() }
        running.clear()
        val allIds = (ids + activeIds).distinct()
        // Snapshot state: the badges and the list are read from the UI, so write them there.
        scope.launch(Dispatchers.Main) {
            allIds.forEach {
                OfflineStore.status.remove(it)
                requests.remove(it)
            }
            DownloadNotifier.changed()
        }
    }

    /** Tries a failed or unavailable song again. */
    fun retry(trackId: String) {
        val r = requests[trackId] ?: return
        enqueueAll(listOf(if (OfflineStore.qualityFailures.containsKey(trackId)) r.copy(quality = "") else r))
    }

    /** Retries a failed or unavailable track using a specific [sourceId] via [redownload]. */
    fun retryWithSource(trackId: String, sourceId: String) {
        val r = requests[trackId] ?: return
        redownload(
            DownloadFailureDiagnostics.requestToSong(r),
            if (OfflineStore.qualityFailures.containsKey(trackId)) null else DownloadQuality.saved(r.quality),
            sourceId,
        )
    }

    /** Re-queues every failed or unavailable download currently listed in [requests]. */
    fun retryAllFailed(): Int = DownloadFailureDiagnostics.retryableTrackIds(requests.keys.toList()) { OfflineStore.status[it] }
        .mapNotNull { id -> requests[id]?.let { r -> if (OfflineStore.qualityFailures.containsKey(id)) r.copy(quality = "") else r } }
        .also { if (it.isNotEmpty()) enqueueAll(it) }
        .size

    /** Removes the song: the file if downloaded, else its download. */
    fun remove(trackId: String) {
        cancel(trackId)
        // File deletion on the IO scope, not the (UI) caller's thread.
        scope.launch { OfflineStore.remove(trackId) }
    }

    fun removeAll() {
        val ids = synchronized(pending) {
            pending.keys.toList().also {
                pending.clear()
                savePending()
            }
        }
        val activeIds = running.keys.toList()
        ids.forEach { running.remove(it)?.cancel() }
        running.values.forEach { it.cancel() }
        running.clear()
        val allIds = (ids + activeIds).distinct()
        scope.launch(Dispatchers.Main) {
            allIds.forEach {
                OfflineStore.status.remove(it)
                OfflineStore.qualityFailures.remove(it)
            }
            requests.clear()
            DownloadNotifier.changed()
        }
        // Deleting a large library can take a while: IO scope, not the caller.
        scope.launch {
            OfflineCollections.removeAll()
            OfflineStore.removeAll()
        }
    }

    private fun savePending() {
        runCatching {
            val a = JSONArray()
            pending.values.forEach { a.put(it.toJson()) }
            writeTextSafely(OfflineStore.pendingFile, a.toString())
        }
    }

    /** [by]: the download sources a failure waits for (Extensions.NotAnswering), shown on its row. */
    private suspend fun setStatus(id: String, s: OfflineStatus?, by: List<String> = emptyList()) = withContext(Dispatchers.Main) {
        if (s !is OfflineStatus.Failed) OfflineStore.qualityFailures.remove(id)
        if (by.isEmpty()) OfflineStore.notAnswering.remove(id) else OfflineStore.notAnswering[id] = by.joinToString(", ")
        if (s == null) OfflineStore.status.remove(id) else OfflineStore.status[id] = s
        if (s !is OfflineStatus.Downloading) DownloadNotifier.changed()
    }

    private suspend fun work(r: OfflineDownloader.Request) {
        // Cancelled while it waited in the queue.
        if (synchronized(pending) { !pending.containsKey(r.trackId) }) return
        // Data saver on mobile data: downloads wait for Wi-Fi.
        while (DataSaver.active) {
            delay(5_000)
            if (synchronized(pending) { !pending.containsKey(r.trackId) }) return
        }
        val job = scope.launch {
            var by = emptyList<String>()
            var requiredQuality: String? = null
            val outcome: OfflineStatus? = try {
                setStatus(r.trackId, OfflineStatus.Downloading(-1f))
                DownloadNotifier.changed()
                val t = OfflineDownloadCommit.execute(r, scope) { id, s -> setStatus(id, s) }
                // Already on the IO scope: the index rewrite stays off the main thread.
                OfflineStore.add(t)
                if (t.public || t.isSaf) MediaLibrary.refresh(Graph.app)
                withContext(Dispatchers.Main) { requests.remove(r.trackId) }
                DownloadNotifier.changed()
                // Its lyrics kept with it, for playing offline (looked up behind, one song at a time).
                if (LyricsOfflinePref.on) {
                    LyricsApi.keepForOffline(
                        LyricsApi.Track(
                            r.trackId.takeUnless { OfflineSongKey.ytmUri(it) != null }.orEmpty(),
                            r.title,
                            r.artist,
                            r.album,
                            r.durationMs,
                            r.coverUrl,
                            offlineKey = r.trackId,
                        ),
                    )
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: OfflineDownloadSource.QualityUnavailable) {
                requiredQuality = e.quality
                Log.i(TAG, "${r.title}: ${e.message}")
                OfflineStatus.Failed(
                    DownloadFailureDiagnostics.describeFailure(e.message, e.triedSources, requiredQuality = e.quality),
                    e.triedSources,
                )
            } catch (e: OfflineDownloadSource.Unavailable) {
                Log.i(TAG, "${r.title}: ${e.message}")
                OfflineStatus.Unavailable(
                    DownloadFailureDiagnostics.describeFailure(e.message, e.triedSources, isUnavailable = true),
                    e.triedSources,
                )
            } catch (e: Extensions.NotAnswering) {
                Log.i(TAG, "${r.title}: download source not answering: ${e.message}")
                by = e.sources
                val tried = DownloadFailureDiagnostics.triedSourcesOf(e.sourceIds, e.sources)
                OfflineStatus.Failed(
                    DownloadFailureDiagnostics.describeFailure(e.message, tried, notAnsweringSources = e.sources),
                    tried,
                )
            } catch (e: OfflineDownloadSource.FetchFailed) {
                Log.w(TAG, "${r.title} failed: ${e.message}", e)
                OfflineStatus.Failed(
                    DownloadFailureDiagnostics.describeFailure(e.cause?.message ?: e.message, e.triedSources),
                    e.triedSources,
                )
            } catch (e: Exception) {
                Log.w(TAG, "${r.title} failed", e)
                val tried = r.sourceId.takeIf { it.isNotBlank() }?.let {
                    listOf(TriedDownloadSource(it, Extensions.manifest(it)?.name ?: it))
                }.orEmpty()
                OfflineStatus.Failed(DownloadFailureDiagnostics.describeFailure(e.message, tried), tried)
            }
            synchronized(pending) {
                pending.remove(r.trackId)
                savePending()
            }
            if (outcome != null) setStatus(r.trackId, outcome, by)
            requiredQuality?.let { q -> withContext(Dispatchers.Main) { OfflineStore.qualityFailures[r.trackId] = q } }
        }
        running[r.trackId] = job
        job.join()
        running.remove(r.trackId, job)
    }
}
