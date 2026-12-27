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

    fun buildRequest(url: String, headers: Map<String, String>, addRange: Boolean): Request {
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        if (addRange && headers.keys.none { it.equals("Range", ignoreCase = true) }) {
            reqBuilder.header("Range", "bytes=0-")
        }
        return reqBuilder.build()
    }

    fun readStreamBytes(
        call: Call,
        response: Response,
        transform: FileTransform?,
        canceller: StreamCallCanceller?,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        consumeBodyStream(call, response, transform, canceller) { stream ->
            copyStream(stream, out, canceller)
        }
        return out.toByteArray()
    }

    fun writeStreamToFile(
        call: Call,
        response: Response,
        destination: File,
        transform: FileTransform?,
        canceller: StreamCallCanceller?,
    ) {
        consumeBodyStream(call, response, transform, canceller) { stream ->
            BufferedOutputStream(FileOutputStream(destination), COPY_BUFFER_BYTES).use { out ->
                copyStream(stream, out, canceller)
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

    inline fun consumeBodyStream(
        call: Call,
        response: Response,
        transform: FileTransform?,
        canceller: StreamCallCanceller?,
        block: (InputStream) -> Unit,
    ) {
        canceller?.track(call)
        try {
            response.use { res ->
                if (!res.isSuccessful && res.code != 206) throw IOException("Stream HTTP ${res.code}")
                val rawStream = res.body.byteStream()
                val input = if (transform != null) PatternedBlowfish.open(rawStream, transform, position = 0L) else rawStream
                input.use(block)
            }
        } catch (e: IOException) {
            if (canceller?.cancelled?.get() == true || canceller?.job?.isCancelled == true) {
                throw CancellationException("Stream download cancelled", e)
            }
            throw e
        } finally {
            canceller?.untrack(call)
        }
    }

    fun copyStream(input: InputStream, out: OutputStream, canceller: StreamCallCanceller?) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            ensureNotCancelled(canceller)
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) out.write(buffer, 0, read)
        }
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
