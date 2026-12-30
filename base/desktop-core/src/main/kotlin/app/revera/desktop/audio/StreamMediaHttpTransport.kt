/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.FileTransform
import app.myspoti.extensions.PatternedBlowfish
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class StreamCallCanceller(val job: Job?) {
    val cancelled = AtomicBoolean(false)
    private val activeCalls = CopyOnWriteArrayList<Call>()

    fun track(call: Call) {
        activeCalls += call
        if (cancelled.get() || job?.isCancelled == true) call.cancel()
    }

    fun untrack(call: Call) {
        activeCalls -= call
    }

    fun cancelAll() {
        cancelled.set(true)
        for (call in activeCalls) call.cancel()
    }
}

internal suspend fun <T> withStreamCallCanceller(block: suspend (StreamCallCanceller) -> T): T {
    currentCoroutineContext().ensureActive()
    return coroutineScope {
        val scopeJob = coroutineContext[Job]
        val canceller = StreamCallCanceller(scopeJob)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            suspendCancellableCoroutine<Nothing> { cont ->
                cont.invokeOnCancellation {
                    if (scopeJob?.isCancelled == true) canceller.cancelAll()
                }
            }
        }
        try {
            block(canceller)
        } finally {
            watcher.cancel()
        }
    }
}

internal suspend fun awaitOkHttpCallResponse(httpCall: Call): Response =
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            httpCall.cancel()
        }
        httpCall.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isCancelled) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                        if (cont.isCancelled) {
                            response.close()
                        }
                    } else {
                        response.close()
                    }
                }
            },
        )
    }

/**
 * Low-level HTTP streaming, cancellation tracking, Blowfish decryption, and DASH FLAC downloading
 * shared by [StreamMediaSource].
 */
internal object StreamMediaHttpTransport {
    const val COPY_BUFFER_BYTES = 32 * 1024
    private const val MAX_RANGE_CHUNKS = 256
    private val CONTENT_RANGE_REGEX = Regex("""(?i)bytes\s+(\d+)-(\d+)/(\d+)""")

    internal data class ContentRangeInfo(
        val start: Long,
        val end: Long,
        val total: Long,
    )

    fun parseContentRange(header: String?): ContentRangeInfo? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE_REGEX.find(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        if (start < 0L || end < start || total <= end) return null
        return ContentRangeInfo(start = start, end = end, total = total)
    }

    fun buildRequest(
        url: String,
        headers: Map<String, String>,
        addRange: Boolean,
        rangeStart: Long = 0L,
    ): Request {
        val reqBuilder = Request.Builder().url(url)
        val hasExplicitRange = headers.keys.any { it.equals("Range", ignoreCase = true) }
        for ((k, v) in headers) {
            if (rangeStart > 0L && k.equals("Range", ignoreCase = true)) continue
            reqBuilder.header(k, v)
        }
        if (rangeStart > 0L) {
            reqBuilder.header("Range", "bytes=$rangeStart-")
        } else if (addRange && !hasExplicitRange) {
            reqBuilder.header("Range", "bytes=0-")
        }
        return reqBuilder.build()
    }

    inline fun downloadStreamToBytes(
        httpClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        addRange: Boolean,
        transform: FileTransform?,
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        downloadStreamToOutput(httpClient, url, headers, addRange, out, transform, canceller, executeCall)
        return out.toByteArray()
    }

    inline fun downloadStreamToFile(
        httpClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        addRange: Boolean,
        destination: File,
        transform: FileTransform?,
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ) {
        BufferedOutputStream(FileOutputStream(destination), COPY_BUFFER_BYTES).use { out ->
            downloadStreamToOutput(httpClient, url, headers, addRange, out, transform, canceller, executeCall)
        }
    }

    inline fun downloadStreamToOutput(
        httpClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        addRange: Boolean,
        out: OutputStream,
        transform: FileTransform?,
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ) {
        var offset = 0L
        var chunks = 0
        while (chunks < MAX_RANGE_CHUNKS) {
            ensureNotCancelled(canceller)
            val req = buildRequest(url, headers, addRange = addRange || offset > 0L, rangeStart = offset)
            val call = httpClient.newCall(req)
            var nextRangeTotal = -1L
            var chunkCopied = 0L
            canceller?.track(call)
            try {
                executeCall(call).use { res ->
                    if (!res.isSuccessful && res.code != 206) throw IOException("Stream HTTP ${res.code}")
                    val rangeInfo = if (res.code == 206) parseContentRange(res.header("Content-Range")) else null
                    if (offset > 0L && (res.code != 206 || rangeInfo == null || rangeInfo.start != offset)) {
                        throw IOException("Unexpected range continuation response (HTTP ${res.code}, offset=$offset)")
                    }
                    val hasEncoding = !res.header("Content-Encoding").isNullOrBlank()
                    val declaredLen = res.body.contentLength()
                    val rawStream = res.body.byteStream()
                    val input = if (transform != null) PatternedBlowfish.open(rawStream, transform, position = offset) else rawStream
                    chunkCopied = input.use { stream -> copyStream(stream, out, canceller) }
                    if (!hasEncoding && declaredLen >= 0L && chunkCopied < declaredLen) {
                        throw IOException("Truncated audio stream: received $chunkCopied of $declaredLen bytes")
                    }
                    if (rangeInfo != null) {
                        val rangeLen = rangeInfo.end - rangeInfo.start + 1L
                        if (chunkCopied < rangeLen) {
                            throw IOException("Truncated audio range chunk: received $chunkCopied of $rangeLen bytes")
                        }
                        nextRangeTotal = rangeInfo.total
                    }
                }
            } catch (e: IOException) {
                if (canceller?.cancelled?.get() == true || canceller?.job?.isCancelled == true) {
                    throw CancellationException("Stream download cancelled", e)
                }
                throw e
            } finally {
                canceller?.untrack(call)
            }
            offset += chunkCopied
            chunks++
            if (nextRangeTotal <= 0L || offset >= nextRangeTotal || chunkCopied <= 0L) {
                break
            }
        }
    }

    fun readSingleResponseBytes(call: Call, response: Response, canceller: StreamCallCanceller?): ByteArray {
        canceller?.track(call)
        try {
            response.use { res ->
                if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
                val out = ByteArrayOutputStream()
                res.body.byteStream().use { stream -> copyStream(stream, out, canceller) }
                return out.toByteArray()
            }
        } catch (e: IOException) {
            if (canceller?.cancelled?.get() == true || canceller?.job?.isCancelled == true) {
                throw CancellationException("HTTP download cancelled", e)
            }
            throw e
        } finally {
            canceller?.untrack(call)
        }
    }

    fun copyStream(input: InputStream, out: OutputStream, canceller: StreamCallCanceller?): Long {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var total = 0L
        while (true) {
            ensureNotCancelled(canceller)
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) {
                out.write(buffer, 0, read)
                total += read
            }
        }
        return total
    }

    fun ensureNotCancelled(canceller: StreamCallCanceller?) {
        if (canceller != null && (canceller.cancelled.get() || canceller.job?.isActive == false)) {
            throw CancellationException("Stream download cancelled")
        }
    }

    inline fun downloadDashFlacToFile(
        httpClient: OkHttpClient,
        manifestOrUri: String,
        headers: Map<String, String>,
        destinationFile: File,
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ) {
        val plan = DashFlacRemuxer.parseMpd(manifestOrUri)
            ?: throw IOException("Invalid MPEG-DASH FLAC manifest")
        val initCall = httpClient.newCall(buildRequest(plan.initUrl, headers, addRange = false))
        val initBytes = readSingleResponseBytes(initCall, executeCall(initCall), canceller)
        val streamInfo = DashFlacRemuxer.extractStreamInfo(initBytes)
            ?: throw IOException("Missing dfLa STREAMINFO block in DASH init segment")
        BufferedOutputStream(FileOutputStream(destinationFile), COPY_BUFFER_BYTES).use { out ->
            DashFlacRemuxer.writeFlacHeader(out, streamInfo)
            for (segUrl in plan.segmentUrls) {
                ensureNotCancelled(canceller)
                val segCall = httpClient.newCall(buildRequest(segUrl, headers, addRange = false))
                val segBytes = readSingleResponseBytes(segCall, executeCall(segCall), canceller)
                DashFlacRemuxer.writeMdatPayloads(segBytes, out)
            }
        }
    }

    inline fun downloadDashFlacToBytes(
        httpClient: OkHttpClient,
        manifest: String,
        headers: Map<String, String>,
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ): ByteArray {
        val plan = DashFlacRemuxer.parseMpd(manifest)
            ?: throw IOException("Invalid MPEG-DASH FLAC manifest")
        val initCall = httpClient.newCall(buildRequest(plan.initUrl, headers, addRange = false))
        val initBytes = readSingleResponseBytes(initCall, executeCall(initCall), canceller)
        val segments = ArrayList<ByteArray>(plan.segmentUrls.size)
        for (segUrl in plan.segmentUrls) {
            ensureNotCancelled(canceller)
            val segCall = httpClient.newCall(buildRequest(segUrl, headers, addRange = false))
            segments += readSingleResponseBytes(segCall, executeCall(segCall), canceller)
        }
        return DashFlacRemuxer.remuxSegmentsToBytes(initBytes, segments)
    }
}
