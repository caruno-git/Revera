/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.FileTransform
import app.myspoti.extensions.PatternedBlowfish
import app.revera.desktop.contracts.DesktopAudioTrack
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
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Opens local files, HTTP/HTTPS URLs (custom headers, Range downloads, optional PatternedBlowfish),
 * HLS .m3u8 live radio playlists, and base64 MPEG-DASH FLAC manifests into a [PcmAudioDecoder].
 */
class StreamMediaSource(
    private val httpClient: OkHttpClient,
    private val cache: DesktopStreamCache? = null,
    private val librespotOpener: ((String) -> PcmAudioDecoder)? = null,
) {
    fun open(
        track: DesktopAudioTrack,
        transform: FileTransform? = null,
        cachedFile: File? = null,
    ): PcmAudioDecoder = openImpl(track, transform, cachedFile, canceller = null) { it.execute() }

    suspend fun openCancellable(
        track: DesktopAudioTrack,
        transform: FileTransform? = null,
        cachedFile: File? = null,
    ): PcmAudioDecoder = withCallCanceller { canceller ->
        openImpl(track, transform, cachedFile, canceller) { awaitCallResponse(it) }
    }

    fun cacheTrackStream(
        track: DesktopAudioTrack,
        transform: FileTransform? = null,
    ): File? = cacheTrackStreamImpl(track, transform, canceller = null) { it.execute() }

    /** Cancels in-flight OkHttp [Call] immediately on coroutine cancellation and deletes partial `.tmp` files. */
    suspend fun cacheTrackStreamCancellable(
        track: DesktopAudioTrack,
        transform: FileTransform? = null,
    ): File? = withCallCanceller { canceller ->
        cacheTrackStreamImpl(track, transform, canceller) { awaitCallResponse(it) }
    }

    private class CallCanceller(val job: Job?) {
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

    private suspend fun <T> withCallCanceller(block: suspend (CallCanceller) -> T): T {
        currentCoroutineContext().ensureActive()
        return coroutineScope {
            val scopeJob = coroutineContext[Job]
            val canceller = CallCanceller(scopeJob)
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

    private inline fun openImpl(
        track: DesktopAudioTrack,
        transform: FileTransform?,
        cachedFile: File?,
        canceller: CallCanceller?,
        executeCall: (Call) -> Response,
    ): PcmAudioDecoder {
        openLocalOrHls(track, cachedFile)?.let { return it }
        val manifest = resolveDashManifest(track)
        if (manifest != null) {
            return openDashFlacImpl(track, manifest, canceller, executeCall)
        }
        val streamUrl = requireStreamUrl(track)
        val effectiveTransform = transform ?: extractTransformFromHeaders(track.streamHeaders)
        val cleanHeaders = stripInternalHeaders(track.streamHeaders)
        if (track.isLive && effectiveTransform == null) {
            val call = httpClient.newCall(buildRequest(streamUrl, cleanHeaders, addRange = false))
            return finalizeLiveResponse(streamUrl, cleanHeaders, track, executeCall(call))
        }
        val extHint = guessExtension(streamUrl, track.mimeType, track.codec)
        if (cache != null) {
            val downloaded = downloadToCacheImpl(
                activeCache = cache,
                cacheKey = "${track.id}:$streamUrl",
                url = streamUrl,
                headers = cleanHeaders,
                extHint = extHint,
                transform = effectiveTransform,
                canceller = canceller,
                executeCall = executeCall,
            )
            return AudioDecoderFactory.openFile(downloaded)
        }
        val call = httpClient.newCall(buildRequest(streamUrl, cleanHeaders, addRange = true))
        val bytes = readStreamBytes(call, executeCall(call), effectiveTransform, canceller)
        return AudioDecoderFactory.openBytes(bytes, hintExt = extHint, containerHint = extHint)
    }

    private inline fun cacheTrackStreamImpl(
        track: DesktopAudioTrack,
        transform: FileTransform?,
        canceller: CallCanceller?,
        executeCall: (Call) -> Response,
    ): File? {
        localFileIfPresent(track)?.let { return it }
        val activeCache = cache ?: return null
        val manifest = track.dashManifest?.trim().orEmpty()
        if (manifest.isNotEmpty()) {
            val key = "dash:${track.id}"
            activeCache.get(key, "flac")?.let { return it }
            val temp = activeCache.allocateTemp(key, "flac")
            return try {
                downloadDashFlacToFile(manifest, stripInternalHeaders(track.streamHeaders), temp, canceller, executeCall)
                activeCache.commitTemp(key, temp, "flac")
            } catch (e: CancellationException) {
                temp.delete()
                throw e
            } catch (e: IOException) {
                temp.delete()
                throw e
            }
        }
        val streamUrl = track.streamUrl?.trim().orEmpty()
        if (streamUrl.isEmpty() ||
            streamUrl.startsWith(DesktopLibrespotService.URI_SCHEME) ||
            track.isLive ||
            HlsLiveDecoder.isHlsUrl(streamUrl, track.mimeType)
        ) {
            return null
        }
        val effectiveTransform = transform ?: extractTransformFromHeaders(track.streamHeaders)
        val ext = guessExtension(streamUrl, track.mimeType, track.codec)
        return downloadToCacheImpl(
            activeCache = activeCache,
            cacheKey = "${track.id}:$streamUrl",
            url = streamUrl,
            headers = stripInternalHeaders(track.streamHeaders),
            extHint = ext,
            transform = effectiveTransform,
            canceller = canceller,
            executeCall = executeCall,
        )
    }

    private fun localFileIfPresent(track: DesktopAudioTrack): File? {
        val localPath = track.localPath?.trim().orEmpty()
        if (localPath.isEmpty()) return null
        return File(localPath).takeIf { it.isFile }
    }

    private fun openLocalOrHls(track: DesktopAudioTrack, cachedFile: File?): PcmAudioDecoder? {
        if (cachedFile != null && cachedFile.isFile && cachedFile.length() > 0L) {
            return AudioDecoderFactory.openFile(cachedFile)
        }
        localFileIfPresent(track)?.let { return AudioDecoderFactory.openFile(it) }
        if (resolveDashManifest(track) != null) return null
        val streamUrl = requireStreamUrl(track)
        if (streamUrl.startsWith(DesktopLibrespotService.URI_SCHEME)) {
            val opener = librespotOpener ?: throw IOException("Native Spotify librespot opener unavailable")
            return opener(streamUrl.removePrefix(DesktopLibrespotService.URI_SCHEME))
        }
        if (HlsLiveDecoder.isHlsUrl(streamUrl, track.mimeType)) {
            return HlsLiveDecoder(streamUrl, stripInternalHeaders(track.streamHeaders), httpClient)
        }
        return null
    }

    private fun resolveDashManifest(track: DesktopAudioTrack): String? {
        val manifest = track.dashManifest?.trim().orEmpty()
        if (manifest.isNotEmpty()) return manifest
        val streamUrl = track.streamUrl?.trim().orEmpty()
        if (streamUrl.startsWith("data:application/dash+xml;base64,", ignoreCase = true) || streamUrl.contains("<MPD")) {
            return streamUrl
        }
        return null
    }

    private fun requireStreamUrl(track: DesktopAudioTrack): String {
        val streamUrl = track.streamUrl?.trim().orEmpty()
        if (streamUrl.isEmpty()) {
            throw IOException("Track '${track.title}' has neither a local file nor a stream URL")
        }
        return streamUrl
    }

    private inline fun openDashFlacImpl(
        track: DesktopAudioTrack,
        manifest: String,
        canceller: CallCanceller?,
        executeCall: (Call) -> Response,
    ): PcmAudioDecoder {
        val headers = stripInternalHeaders(track.streamHeaders)
        val activeCache = cache
        if (activeCache != null) {
            val key = "dash:${track.id}"
            activeCache.get(key, "flac")?.let { return AudioDecoderFactory.openFile(it) }
            val temp = activeCache.allocateTemp(key, "flac")
            return try {
                downloadDashFlacToFile(manifest, headers, temp, canceller, executeCall)
                AudioDecoderFactory.openFile(activeCache.commitTemp(key, temp, "flac"))
            } catch (e: CancellationException) {
                temp.delete()
                throw e
            } catch (e: IOException) {
                temp.delete()
                throw e
            }
        }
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
        val flacBytes = DashFlacRemuxer.remuxSegmentsToBytes(initBytes, segments)
        return AudioDecoderFactory.openBytes(flacBytes, hintExt = "flac", containerHint = "flac")
    }

    private inline fun downloadDashFlacToFile(
        manifestOrUri: String,
        headers: Map<String, String>,
        destinationFile: File,
        canceller: CallCanceller?,
        executeCall: (Call) -> Response,
    ) {
        val plan = DashFlacRemuxer.parseMpd(manifestOrUri)
            ?: throw IOException("Invalid MPEG-DASH FLAC manifest")
        val initCall = httpClient.newCall(buildRequest(plan.initUrl, headers, addRange = false))
        val initBytes = readSingleResponseBytes(initCall, executeCall(initCall), canceller)
        val streamInfo = DashFlacRemuxer.extractStreamInfo(initBytes)
            ?: throw IOException("Missing dfLa STREAMINFO block in DASH init segment")
        BufferedOutputStream(FileOutputStream(destinationFile), COPY_BUFFER_BYTES).use { out ->
            out.write(FLAC_MAGIC)
            out.write(0x80)
            out.write((streamInfo.size ushr 16) and 0xFF)
            out.write((streamInfo.size ushr 8) and 0xFF)
            out.write(streamInfo.size and 0xFF)
            out.write(streamInfo)
            for (segUrl in plan.segmentUrls) {
                ensureNotCancelled(canceller)
                val segCall = httpClient.newCall(buildRequest(segUrl, headers, addRange = false))
                val segBytes = readSingleResponseBytes(segCall, executeCall(segCall), canceller)
                DashFlacRemuxer.writeMdatPayloads(segBytes, out)
            }
        }
    }

    private fun finalizeLiveResponse(
        url: String,
        headers: Map<String, String>,
        track: DesktopAudioTrack,
        response: Response,
    ): PcmAudioDecoder {
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw IOException("Live stream HTTP $code")
        }
        val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
        if (contentType.contains("mpegurl")) {
            response.close()
            return HlsLiveDecoder(url, headers, httpClient)
        }
        val extHint = guessExtension(url, contentType.ifBlank { track.mimeType }, track.codec)
        return LiveHttpStreamDecoder(response, response.body.byteStream(), extHint)
    }

    private inline fun downloadToCacheImpl(
        activeCache: DesktopStreamCache,
        cacheKey: String,
        url: String,
        headers: Map<String, String>,
        extHint: String,
        transform: FileTransform?,
        canceller: CallCanceller?,
        executeCall: (Call) -> Response,
    ): File {
        activeCache.get(cacheKey, extHint)?.let { return it }
        val temp = activeCache.allocateTemp(cacheKey, extHint)
        return try {
            val call = httpClient.newCall(buildRequest(url, headers, addRange = true))
            writeStreamToFile(call, executeCall(call), temp, transform, canceller)
            activeCache.commitTemp(cacheKey, temp, extHint)
        } catch (e: CancellationException) {
            temp.delete()
            throw e
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    private fun readStreamBytes(
        call: Call,
        response: Response,
        transform: FileTransform?,
        canceller: CallCanceller?,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        consumeBodyStream(call, response, transform, canceller) { stream ->
            copyStream(stream, out, canceller)
        }
        return out.toByteArray()
    }

    private fun writeStreamToFile(
        call: Call,
        response: Response,
        destination: File,
        transform: FileTransform?,
        canceller: CallCanceller?,
    ) {
        consumeBodyStream(call, response, transform, canceller) { stream ->
            BufferedOutputStream(FileOutputStream(destination), COPY_BUFFER_BYTES).use { out ->
                copyStream(stream, out, canceller)
            }
        }
    }

    private fun readSingleResponseBytes(call: Call, response: Response, canceller: CallCanceller?): ByteArray {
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

    private inline fun consumeBodyStream(
        call: Call,
        response: Response,
        transform: FileTransform?,
        canceller: CallCanceller?,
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

    private fun copyStream(input: InputStream, out: OutputStream, canceller: CallCanceller?) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            ensureNotCancelled(canceller)
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) out.write(buffer, 0, read)
        }
    }

    private fun ensureNotCancelled(canceller: CallCanceller?) {
        if (canceller != null && (canceller.cancelled.get() || canceller.job?.isActive == false)) {
            throw CancellationException("Stream download cancelled")
        }
    }

    private suspend fun awaitCallResponse(httpCall: Call): Response =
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

    private fun buildRequest(url: String, headers: Map<String, String>, addRange: Boolean): Request {
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        if (addRange && headers.keys.none { it.equals("Range", ignoreCase = true) }) {
            reqBuilder.header("Range", "bytes=0-")
        }
        return reqBuilder.build()
    }

    /**
     * Decodes a continuous non-HLS HTTP live stream (e.g. Icecast/Shoutcast MP3/AAC) in rolling chunks.
     */
    private class LiveHttpStreamDecoder(
        private val response: Response,
        private val stream: InputStream,
        private val extHint: String,
    ) : PcmAudioDecoder {
        private var active: PcmAudioDecoder? = null
        private var closed = false
        override val info: AudioStreamInfo

        init {
            val first = readNextChunkDecoder()
                ?: throw IOException("Unable to decode initial live stream audio chunk")
            active = first
            info = first.info.copy(
                durationMs = 0L,
                container = "live-$extHint",
                decoderBackend = "${first.info.decoderBackend} (Live)",
            )
        }

        override fun readFrames(outInterleavedFloat: FloatArray, maxFrames: Int): Int {
            if (closed || maxFrames <= 0) return 0
            while (!closed) {
                val dec = active
                if (dec != null) {
                    val read = dec.readFrames(outInterleavedFloat, maxFrames)
                    if (read > 0) return read
                    dec.close()
                    active = null
                }
                val next = readNextChunkDecoder() ?: return 0
                active = next
            }
            return 0
        }

        override fun seekMs(positionMs: Long): Boolean = false

        override fun close() {
            if (!closed) {
                closed = true
                try {
                    active?.close()
                } catch (_: IOException) {
                    // Ignore close error on teardown.
                }
                active = null
                response.close()
            }
        }

        private fun readNextChunkDecoder(): PcmAudioDecoder? {
            val buffer = ByteArray(LIVE_CHUNK_BYTES)
            var filled = 0
            while (filled < LIVE_CHUNK_BYTES && !closed) {
                val n = try {
                    stream.read(buffer, filled, LIVE_CHUNK_BYTES - filled)
                } catch (_: IOException) {
                    return null
                }
                if (n < 0) break
                filled += n
            }
            if (filled == 0) return null
            val slice = if (filled == buffer.size) buffer else buffer.copyOf(filled)
            return try {
                AudioDecoderFactory.openBytes(slice, hintExt = extHint, containerHint = extHint)
            } catch (_: IOException) {
                null
            }
        }
    }

    companion object {
        const val HEADER_BLOWFISH_KEY = "X-Revera-Blowfish-Key"
        const val HEADER_BLOWFISH_IV = "X-Revera-Blowfish-Iv"
        const val HEADER_BLOWFISH_SEGMENT = "X-Revera-Blowfish-Segment"
        const val HEADER_BLOWFISH_EVERY = "X-Revera-Blowfish-Every"
        const val HEADER_BLOWFISH_OFFSET = "X-Revera-Blowfish-Offset"
        private const val COPY_BUFFER_BYTES = 32 * 1024
        private const val LIVE_CHUNK_BYTES = 64 * 1024
        private val FLAC_MAGIC = byteArrayOf(0x66, 0x4C, 0x61, 0x43)

        fun extractTransformFromHeaders(headers: Map<String, String>): FileTransform? {
            val key = headers.entries.firstOrNull { it.key.equals(HEADER_BLOWFISH_KEY, ignoreCase = true) }?.value
                ?: return null
            val iv = headers.entries.firstOrNull { it.key.equals(HEADER_BLOWFISH_IV, ignoreCase = true) }?.value
                ?: return null
            val segment = headers.entries.firstOrNull { it.key.equals(HEADER_BLOWFISH_SEGMENT, ignoreCase = true) }
                ?.value?.toIntOrNull() ?: 2048
            val every = headers.entries.firstOrNull { it.key.equals(HEADER_BLOWFISH_EVERY, ignoreCase = true) }
                ?.value?.toIntOrNull() ?: 3
            val offset = headers.entries.firstOrNull { it.key.equals(HEADER_BLOWFISH_OFFSET, ignoreCase = true) }
                ?.value?.toIntOrNull() ?: 0
            return FileTransform(keyHex = key, ivHex = iv, segmentBytes = segment, every = every, offset = offset).checked()
        }

        private fun stripInternalHeaders(headers: Map<String, String>): Map<String, String> =
            headers.filterKeys { !it.startsWith("X-Revera-Blowfish-", ignoreCase = true) }

        fun guessExtension(url: String, mimeType: String?, codec: String?): String {
            val cleanCodec = codec?.trim()?.lowercase(Locale.ROOT).orEmpty()
            when {
                cleanCodec.contains("flac") -> return "flac"
                cleanCodec.contains("mp3") -> return "mp3"
                cleanCodec.contains("aac") || cleanCodec.contains("mp4a") -> return "m4a"
                cleanCodec.contains("vorbis") || cleanCodec.contains("opus") -> return "ogg"
                cleanCodec.contains("wav") || cleanCodec.contains("pcm") -> return "wav"
                cleanCodec.contains("alac") -> return "m4a"
            }
            val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
            when {
                mime.contains("flac") -> return "flac"
                mime.contains("mpeg") || mime.contains("mp3") -> return "mp3"
                mime.contains("mp4") || mime.contains("aac") || mime.contains("m4a") -> return "m4a"
                mime.contains("ogg") || mime.contains("opus") -> return "ogg"
                mime.contains("wav") -> return "wav"
                mime.contains("webm") || mime.contains("matroska") -> return "mkv"
            }
            val path = url.substringBefore('?').substringBefore('#')
            val dot = path.lastIndexOf('.')
            if (dot >= 0 && dot < path.length - 1) {
                val ext = path.substring(dot + 1).lowercase(Locale.ROOT)
                if (ext.length in 2..5 && ext.all(Char::isLetterOrDigit)) {
                    return ext
                }
            }
            return "audio"
        }
    }
}
