package com.music.spotui.data.offline

import android.util.Log
import app.myspoti.extensions.ExtensionMediaHttp
import app.myspoti.extensions.SafeNet
import com.music.spotui.data.DataSaver
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.MediaHttp
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request as OkHttpRequest

/**
 * HTTP transport for [OfflineDownloader] and [PodcastDownloader]: ranged chunked downloads with
 * player-starvation yielding, Content-Range validation, and cover downloads.
 */
internal object OfflineDownloadTransport {
    private const val TAG = "Offline"
    private const val CHUNK_BYTES = 4L * 1024 * 1024
    private const val BUFFER_BYTES = 256 * 1024
    private const val MAX_CHUNK_ATTEMPTS = 3
    private const val PLAYER_YIELD_MAX_MS = 30_000
    private const val PLAYER_YIELD_STEP_MS = 500
    private val CONTENT_RANGE_SPAN_RE = Regex("""^\s*bytes\s+(\d+)-(\d+)/(\d+|\*)\s*$""", RegexOption.IGNORE_CASE)

    // Covers and other plain files of the downloads (not music video): data saver aware, as before.
    private val plainHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(DataSaver.interceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun httpGet(url: String, out: File) = runInterruptible(Dispatchers.IO) {
        InterruptibleHttp.read(plainHttp.newCall(OkHttpRequest.Builder().url(url).build())) { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            val body = res.body
            out.outputStream().use { body.byteStream().copyTo(it) }
        }
    }

    /**
     * Downloads the file URL into [out] with HTTP Range requests in chunks,
     * reporting progress: a plain streaming GET with a browser User-Agent and the
     * extension's headers, retried per chunk on resets.
     */
    suspend fun fetchWithProgress(
        trackId: String,
        url: String,
        out: File,
        headers: Map<String, String> = emptyMap(),
        watcherScope: CoroutineScope,
        setStatus: suspend (String, OfflineStatus?) -> Unit,
    ): Boolean {
        // A quick HEAD for the size: the progress bar needs it (-1 when the server says nothing).
        val total = runInterruptible(Dispatchers.IO) { contentLength(url, headers) }
        val watcher = if (total > 0) watcherScope.launch {
            while (isActive) {
                setStatus(trackId, OfflineStatus.Downloading((out.length().toFloat() / total).coerceIn(0f, 1f)))
                delay(400)
            }
        } else null
        try {
            return rangedDownload(url, out, total, headers)
        } finally {
            watcher?.cancel()
            if (currentCoroutineContext().isActive) {
                setStatus(trackId, OfflineStatus.Downloading(-1f))
            }
        }
    }

    private class ChunkResult(val updatedTotal: Long, val done: Boolean)

    /**
     * The byte range loop, shared with [PodcastDownloader]: a publisher's MP3 is fetched the
     * same way (follows redirects safely, restarts from zero when a server ignores Range,
     * retries each chunk three times).
     */
    suspend fun rangedDownload(
        url: String,
        out: File,
        knownTotal: Long,
        headers: Map<String, String> = emptyMap(),
    ): Boolean = withContext(Dispatchers.IO) {
        var total = knownTotal
        RandomAccessFile(out, "rw").use { output ->
            output.setLength(0)
            while (true) {
                currentCoroutineContext().ensureActive()
                // A chunk is [start, end]; a retry resumes where the bytes stopped, never re-appends.
                val end = if (total > 0) minOf(output.length() + CHUNK_BYTES - 1, total - 1)
                else output.length() + CHUNK_BYTES - 1
                var done = false
                var attempt = 0
                yieldToPlayer()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    attempt++
                    val position = output.length()
                    try {
                        val result = runInterruptible(Dispatchers.IO) {
                            downloadChunk(url, output, position, end, total, headers)
                        }
                        total = result.updatedTotal
                        done = result.done
                        break
                    } catch (e: IOException) {
                        currentCoroutineContext().ensureActive()
                        if (attempt >= MAX_CHUNK_ATTEMPTS || e is ExtensionMediaHttp.Refused || SafeNet.isRefusal(e)) throw e
                        Log.w(TAG, "chunk at ${output.length()} failed (attempt $attempt): ${e.message}")
                    }
                }
                if (done) break
                if (total in 1..output.length()) break
            }
        }
        true
    }

    private fun downloadChunk(
        url: String,
        output: RandomAccessFile,
        position: Long,
        end: Long,
        currentTotal: Long,
        headers: Map<String, String>,
    ): ChunkResult {
        var total = currentTotal
        var done = false
        // The safe client (see MediaHttp): redirects followed by hand and re-checked, headers kept on their own host only.
        MediaHttp.open(
            url,
            headers = headers,
            fixed = mapOf("User-Agent" to OfflineDownloader.DownloadUa, "Range" to "bytes=$position-$end"),
            timeoutMs = 60_000,
        ).use { conn ->
            val code = conn.response.code
            // Asked past the end of a file whose size was unknown: it is complete.
            if (code == 416 && total <= 0 && position > 0) {
                return ChunkResult(total, true)
            }
            if (code !in 200..299) throw IOException("stream HTTP $code")
            val full = code != 206 // server ignored Range -> the whole body, from byte 0
            if (full) output.setLength(0)
            // A part must be the one asked for: bytes from elsewhere in the file would be
            // written at the wrong place and make a file that plays wrong.
            if (!full) {
                val span = contentRangeSpan(conn.response.header("Content-Range"))
                if (span == null || span.first != position || span.last > end) {
                    throw IOException("stream sent ${conn.response.header("Content-Range") ?: "no Content-Range"} for bytes $position-$end")
                }
            }
            if (total <= 0) total = contentRangeTotal(conn.response.header("Content-Range")) ?: -1L
            output.seek(output.length())
            val expected = if (full) -1L else end - position + 1
            var got = 0L
            conn.response.body.byteStream().use { input ->
                val buf = ByteArray(BUFFER_BYTES)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    // Never more than the part asked for, whatever the server sends after it.
                    val keep = if (expected >= 0) minOf(n.toLong(), expected - got).toInt() else n
                    output.write(buf, 0, keep)
                    got += keep
                    if (expected in 0..got) break
                }
            }
            if (full) done = true
            // A short chunk with the size still unknown is the end of the stream.
            else if (total <= 0 && got < expected) done = true
        }
        return ChunkResult(total, done)
    }

    /**
     * The song playing here is loading: downloads wait (up to 30 s) so they do not starve
     * it, or the player's stall watchdog would take it for stuck and skip it.
     */
    private suspend fun yieldToPlayer() {
        var waited = 0
        while (waited < PLAYER_YIELD_MAX_MS && playerStarving()) {
            delay(PLAYER_YIELD_STEP_MS.toLong())
            waited += PLAYER_YIELD_STEP_MS
        }
    }

    private fun playerStarving(): Boolean = runCatching {
        SongPlayer.isPlaying() && SongPlayer.isBuffering &&
            SongPlayer.activeDevice.value == null && !LocalPlayer.active.value
    }.getOrDefault(false)

    private fun contentLength(url: String, headers: Map<String, String> = emptyMap()): Long =
        runCatching {
            MediaHttp.open(url, "HEAD", headers, mapOf("User-Agent" to OfflineDownloader.DownloadUa)).use { conn ->
                conn.response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: -1L
            }
        }.getOrDefault(-1L)

    /** "bytes 100-199/1234" -> 100..199; null when absent or not that shape. */
    fun contentRangeSpan(header: String?): LongRange? {
        val m = CONTENT_RANGE_SPAN_RE.find(header ?: return null) ?: return null
        val first = m.groupValues[1].toLongOrNull() ?: return null
        val last = m.groupValues[2].toLongOrNull() ?: return null
        return if (last >= first) first..last else null
    }

    /** "bytes 0-99/1234" -> 1234; null when absent or "*". */
    fun contentRangeTotal(header: String?): Long? =
        header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()?.takeIf { it > 0 }
}
