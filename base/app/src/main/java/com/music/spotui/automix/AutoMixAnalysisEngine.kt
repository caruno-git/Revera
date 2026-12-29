/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.automix

import android.net.Uri
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import app.myspoti.automix.Analyzer
import app.myspoti.automix.BeatThis
import app.myspoti.automix.TrackAnalysis
import app.myspoti.extensions.AudioStream
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.di.Graph
import com.music.spotui.extensions.ExtensionAudio
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Background analysis scheduler, memory/disk cache coordinator, and Beat This ONNX loader for
 * [AutoMix]. All heavy decode/analysis work stays serialized on a low-priority worker thread.
 */
internal class AutoMixAnalysisEngine(
    private val journal: (String) -> Unit,
    private val performancePriority: () -> Boolean,
    private val analyzeOnMobileData: () -> Boolean,
) {
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "automix").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = true
        }
    }
    private val memory = object : LinkedHashMap<String, TrackAnalysis>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackAnalysis>?): Boolean = size > 24
    }
    private val asked = HashSet<String>()
    private val retry = AnalysisRetry()
    private val fileVersions = ConcurrentHashMap<String, String>()
    private val streamKeys = ArrayDeque<Triple<String, AudioStream, String>>()
    private val baseKeys = ConcurrentHashMap<String, String>()
    @Volatile private var cacheEpoch = 0L
    private val diskLock = Any()

    /** Songs without an analysis for now, and why (shown through [missing]). */
    private val refused = HashMap<String, AutoMix.Reason>()
    @Volatile private var wanted: Set<String> = emptySet()

    private val pageWaitLock = ReentrantLock()
    private val pageWaitCond = pageWaitLock.newCondition()
    @Volatile private var pageWaited = false

    /** Cores for one analysis, plugged in: all but two; three on battery, two when saving it. */
    private val maxThreads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)

    private var beatThis: BeatThis? = null
    private var modelFailed = false

    fun analysis(uri: Uri): TrackAnalysis? {
        val k = key(uri)
        synchronized(memory) { memory[k]?.let { return it } }
        return null
    }

    fun missing(uri: Uri): AutoMix.Reason? = synchronized(memory) { refused[requestId(uri)] }

    fun clearMobileDataRefusals() {
        synchronized(memory) { refused.values.removeAll { it == AutoMix.Reason.MobileData } }
    }

    fun request(uris: List<Uri>, ready: () -> Unit) {
        // The song playing and the next one; the one after only while charging.
        // Cached answers for B/C are loaded before A's expensive analysis.
        val lookahead = AnalysisCache.lookahead(charging = charging(), frugal = frugal())
        val songs = uris.distinctBy(::requestId).take(if (performancePriority()) minOf(lookahead, 2) else lookahead)
        wanted = songs.map(::requestId).toSet()
        val epoch = cacheEpoch
        val jobs = songs.filter { uri ->
            val id = requestId(uri)
            synchronized(memory) { retry.allowed(key(uri), SystemClock.elapsedRealtime()) && asked.add(id) }
        }
        if (jobs.isEmpty()) return
        worker.execute {
            val pending = ArrayList<Uri>()
            try {
                for (uri in jobs) {
                    if (epoch != cacheEpoch || requestId(uri) !in wanted) continue
                    refreshFileVersion(uri)
                    val stream = streamOf(uri)
                    if (uri.scheme == ExtensionAudio.SCHEME && stream == null) {
                        pending += uri
                        continue
                    }
                    val k = prepareStreamKey(uri, stream) ?: key(uri)
                    if (synchronized(memory) { memory.containsKey(k) }) continue
                    val cached = load(k, AnalysisIdentity.recording(requestId(uri), stream))
                    if (cached != null) publish(uri, k, cached, epoch, ready) else pending += uri
                }
                if (pending.isNotEmpty()) waitForThePage(epoch)
                for (uri in pending) {
                    val id = requestId(uri)
                    if (epoch != cacheEpoch || id !in wanted) continue
                    val result = analyse(uri, epoch)
                    if (result != null) publish(uri, result.first, result.second, epoch, ready)
                }
            } finally {
                synchronized(memory) { jobs.forEach { asked -= requestId(it) } }
            }
        }
    }

    private fun publish(uri: Uri, k: String, analysis: TrackAnalysis, epoch: Long, ready: () -> Unit) {
        val id = requestId(uri)
        synchronized(memory) {
            if (epoch != cacheEpoch || id !in wanted || k != key(uri)) return
            memory[k] = analysis
            refused -= id
            retry.succeeded(k)
        }
        ready()
    }

    /**
     * Cold-start courtesy wait: lets the web player page settle before decoding multiple songs.
     * Uses a lock condition so cancellation wakes immediately without blocking sleeps.
     */
    private fun waitForThePage(epoch: Long) {
        if (pageWaited) return
        val end = SystemClock.elapsedRealtime() + PAGE_WAIT_MS
        while (SystemClock.elapsedRealtime() < end) {
            if (epoch != cacheEpoch || wanted.isEmpty()) return
            if (runCatching { MyspotiRuntime.api.ready.value }.getOrDefault(false)) break
            val remaining = end - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            pageWaitLock.lock()
            try {
                pageWaitCond.await(minOf(PAGE_POLL_MS, remaining), TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } finally {
                pageWaitLock.unlock()
            }
        }
        pageWaited = true
    }

    private fun analyse(uri: Uri, epoch: Long): Pair<String, TrackAnalysis>? {
        val id = requestId(uri)
        val cancelled = { epoch != cacheEpoch || id !in wanted }
        var cacheKey = key(uri)
        try {
            var hintDurationUs = -1L
            var recording: RecordingIdentity? = null
            var resolved: AudioStream? = null
            if (uri.scheme == ExtensionAudio.SCHEME) {
                val saver = DataSaver.active
                if (DataSaver.metered && (saver || !analyzeOnMobileData())) {
                    synchronized(memory) { refused[id] = AutoMix.Reason.MobileData }
                    return null
                }
                resolved = ExtensionAudio.resolve(uri, ahead = true) ?: throw IOException("no stream")
                if (resolved !== streamOf(uri)) return null
                resolved.durationMs?.takeIf { it in 1L..Long.MAX_VALUE / 1_000L }?.let { hintDurationUs = it * 1_000L }
                cacheKey = prepareStreamKey(uri, resolved) ?: return null
                recording = AnalysisIdentity.recording(id, resolved)
                load(cacheKey, recording)?.let { return cacheKey to it }
            }
            if (cancelled()) return null
            val t0 = System.currentTimeMillis()
            val pcm = TrackDecoder.decode(uri, { cancelled() || resolved !== streamOf(uri) }, hintDurationUs)
            val t1 = System.currentTimeMillis()
            // On battery 3 threads: more cores pull in small cores while the next decode runs.
            val threads = if (performancePriority()) 1 else if (frugal()) 2 else if (charging()) maxThreads else minOf(maxThreads, 3)
            val a = Analyzer.analyze(pcm.mid, pcm.side, model(), { cancelled() || resolved !== streamOf(uri) }, threads, pcm.length)
            if (cancelled() || cacheKey != key(uri) || resolved !== streamOf(uri)) return null
            synchronized(diskLock) {
                if (cancelled()) return null
                AnalysisDiskCache(dir()).save(cacheKey, a, recording?.takeIf { pcm.shareableTimeline })
            }
            val gridTag = if (a.steady) " steady" else if (a.tail != null) " (tail grid)" else " (no grid)"
            journal(
                String.format(
                    Locale.ROOT,
                    "analysed %s: %.1f BPM%s, %d bars, key %d, decode %d ms (bytes %d ms, %.1f MB, convert %d ms, %d restarts), analysis %d ms on %d threads",
                    label(uri), a.bpm, gridTag, a.bars, a.key, t1 - t0, pcm.readMs, pcm.bytes / 1e6,
                    pcm.convertMs, pcm.restarts, System.currentTimeMillis() - t1, threads,
                ) + (if (a.note.isNotEmpty()) " | grids refused: ${a.note}" else ""),
            )
            return cacheKey to a
        } catch (e: Exception) {
            if (cancelled() || cacheKey != key(uri) || e is InterruptedException) return null
            val permanent = e.message == "song too long to analyse" || e.message == "decoded audio too short"
            synchronized(memory) {
                if (permanent) retry.giveUp(cacheKey) else retry.failed(cacheKey, SystemClock.elapsedRealtime())
                refused[id] = AutoMix.Reason.NotAnalyzed
            }
            journal("analysis ${if (permanent) "given up" else "deferred"} for ${label(uri)}: ${e.javaClass.simpleName} ${e.message?.take(120)}")
            return null
        } catch (_: OutOfMemoryError) {
            synchronized(memory) {
                retry.giveUp(cacheKey)
                refused[id] = AutoMix.Reason.NotAnalyzed
            }
            journal("analysis given up for ${label(uri)}: out of memory (heap ${Runtime.getRuntime().maxMemory() / 1_000_000} MB)")
            return null
        }
    }

    private fun charging(): Boolean =
        runCatching { Graph.app.getSystemService(BatteryManager::class.java).isCharging }.getOrDefault(false)

    /** Saving energy: app energy/data saver, OS power save mode, or under 20 % unplugged. */
    fun frugal(): Boolean = EnergySettings.state.value.manualSaver || DataSaver.active || runCatching {
        val power = Graph.app.getSystemService(PowerManager::class.java)
        val battery = Graph.app.getSystemService(BatteryManager::class.java)
        power.isPowerSaveMode || (!battery.isCharging && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0 until 20)
    }.getOrDefault(false)

    /** Beat This, loaded once on the worker (null if unavailable: onsets decide alone). */
    private fun model(): BeatThis? {
        if (beatThis != null || modelFailed) return beatThis
        return try {
            BeatThis(Graph.app.assets.open("automix/beat-this-small0-int8.onnx").use { it.readBytes() }, maxThreads).also { beatThis = it }
        } catch (e: Exception) {
            recordModelFailure(e)
            null
        } catch (e: LinkageError) {
            recordModelFailure(e)
            null
        }
    }

    private fun recordModelFailure(e: Throwable) {
        modelFailed = true
        journal("Beat This unavailable: ${e.javaClass.simpleName} ${e.message?.take(120)}")
    }

    /**
     * Kept in filesDir rather than cacheDir so Android does not wipe cached analyses under storage
     * pressure; bounded by [AnalysisCache.MAX_BYTES] (LRU). Migrates legacy cacheDir folder once.
     */
    private fun dir(): File {
        val d = File(Graph.app.filesDir, "automix4")
        if (!d.exists()) {
            val old = File(Graph.app.cacheDir, "automix4")
            if (!(old.isDirectory && old.renameTo(d))) d.mkdirs()
        }
        return d
    }

    private fun load(key: String, recording: RecordingIdentity?): TrackAnalysis? = synchronized(diskLock) {
        AnalysisDiskCache(dir()).load(key, recording)
    }

    private fun requestId(uri: Uri): String =
        if (uri.scheme == ExtensionAudio.SCHEME) "ext:" + uri.lastPathSegment.orEmpty() else uri.toString()

    private fun streamOf(uri: Uri): AudioStream? = if (uri.scheme == ExtensionAudio.SCHEME) {
        ExtensionAudio.streamOf(uri.lastPathSegment.orEmpty())
    } else {
        null
    }

    /** No file I/O or large manifest hashing on the player/UI thread. */
    fun key(uri: Uri): String {
        val id = requestId(uri)
        val stream = streamOf(uri)
        if (stream != null) {
            return synchronized(streamKeys) {
                streamKeys.firstOrNull { it.first == id && it.second === stream }?.third
                    ?: "$id:pending:${System.identityHashCode(stream)}"
            }
        }
        return fileVersions[id] ?: baseKeys.getOrPut(id) { AnalysisIdentity.digest(id) }
    }

    private fun prepareStreamKey(uri: Uri, stream: AudioStream?): String? {
        if (stream == null) return null
        val id = requestId(uri)
        synchronized(streamKeys) {
            streamKeys.firstOrNull { it.first == id && it.second === stream }?.let { return it.third }
        }
        val k = AnalysisIdentity.exact(id, stream)
        synchronized(streamKeys) {
            streamKeys.addLast(Triple(id, stream, k))
            while (streamKeys.size > 24) streamKeys.removeFirst()
        }
        return k
    }

    /** Only the worker stats files; replacing an existing file invalidates its analysis. */
    private fun refreshFileVersion(uri: Uri) {
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return)
            fileVersions[requestId(uri)] = AnalysisIdentity.digest(AnalysisIdentity.file(uri.toString(), file.length(), file.lastModified()))
        } else if (uri.scheme == "content") {
            runCatching {
                Graph.app.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED),
                    null, null, null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        fileVersions[requestId(uri)] = AnalysisIdentity.digest(
                            AnalysisIdentity.file(uri.toString(), cursor.getLong(0), cursor.getLong(1)),
                        )
                    }
                }
            }
        }
    }

    fun cancelRequests() {
        wanted = emptySet()
        pageWaitLock.lock()
        try {
            pageWaitCond.signalAll()
        } finally {
            pageWaitLock.unlock()
        }
    }

    fun sourcesChanged() {
        synchronized(memory) {
            retry.clear()
            refused.clear()
        }
    }

    fun clearCache() {
        synchronized(diskLock) {
            synchronized(memory) {
                cacheEpoch++
                memory.clear()
                retry.clear()
                refused.clear()
            }
            fileVersions.clear()
            AnalysisDiskCache(dir()).clear()
        }
    }

    fun cacheBytes(): Long = synchronized(diskLock) { AnalysisDiskCache(dir()).bytes() }

    private fun label(uri: Uri): String = uri.lastPathSegment?.takeLast(48).orEmpty()

    companion object {
        private const val PAGE_WAIT_MS = 25_000L
        private const val PAGE_POLL_MS = 250L
    }
}
