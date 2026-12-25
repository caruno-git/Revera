/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.FileTransform
import app.myspoti.extensions.PatternedBlowfish
import app.revera.desktop.contracts.DesktopAudioTrack
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

/**
 * Opens local files, HTTP/HTTPS URLs (custom headers, Range downloads, optional PatternedBlowfish),
 * HLS .m3u8 live radio playlists, and base64 MPEG-DASH FLAC manifests into a [PcmAudioDecoder].
 */
class StreamMediaSource(
    private val httpClient: OkHttpClient,
    private val cache: DesktopStreamCache? = null,
) {
    fun open(
        track: DesktopAudioTrack,
        transform: FileTransform? = null,
        cachedFile: File? = null,
    ): PcmAudioDecoder {
        if (cachedFile != null && cachedFile.isFile && cachedFile.length() > 0L) {
            return AudioDecoderFactory.openFile(cachedFile)
        }

        val localPath = track.localPath?.trim().orEmpty()
        if (localPath.isNotEmpty()) {
            val file = File(localPath)
            if (file.isFile) {
                return AudioDecoderFactory.openFile(file)
            }
        }

        val manifest = track.dashManifest?.trim().orEmpty()
        if (manifest.isNotEmpty()) {
            return openDashFlac(track, manifest)
        }

        val streamUrl = track.streamUrl?.trim().orEmpty()
        if (streamUrl.isEmpty()) {
            throw IOException("Track '${track.title}' has neither a local file nor a stream URL")
        }
        if (streamUrl.startsWith("data:application/dash+xml;base64,", ignoreCase = true) || streamUrl.contains("<MPD")) {
            return openDashFlac(track, streamUrl)
        }
        if (HlsLiveDecoder.isHlsUrl(streamUrl, track.mimeType)) {
            return HlsLiveDecoder(streamUrl, stripInternalHeaders(track.streamHeaders), httpClient)
        }

        val effectiveTransform = transform ?: extractTransformFromHeaders(track.streamHeaders)
        val cleanHeaders = stripInternalHeaders(track.streamHeaders)
        if (track.isLive && effectiveTransform == null) {
            return openProgressiveHttpOrHls(streamUrl, cleanHeaders, track)
        }
        val extHint = guessExtension(streamUrl, track.mimeType, track.codec)
        if (cache != null) {
            val downloaded = downloadToCache(
                activeCache = cache,
                cacheKey = "${track.id}:$streamUrl",
                url = streamUrl,
                headers = cleanHeaders,
                extHint = extHint,
                transform = effectiveTransform,
            )
            return AudioDecoderFactory.openFile(downloaded)
        }
        val bytes = fetchStreamToBytes(streamUrl, cleanHeaders, effectiveTransform)
        return AudioDecoderFactory.openBytes(bytes, hintExt = extHint, containerHint = extHint)
    }

    fun cacheTrackStream(
        track: DesktopAudioTrack,
        transform: FileTransform? = null,
    ): File? {
        val localPath = track.localPath?.trim().orEmpty()
        if (localPath.isNotEmpty()) {
            val file = File(localPath)
            if (file.isFile) return file
        }
        val activeCache = cache ?: return null
        val manifest = track.dashManifest?.trim().orEmpty()
        if (manifest.isNotEmpty()) {
            val key = "dash:${track.id}"
            activeCache.get(key, "flac")?.let { return it }
            val temp = activeCache.allocateTemp(key, "flac")
            return try {
                DashFlacRemuxer.downloadAndRemux(
                    manifestOrUri = manifest,
                    headers = stripInternalHeaders(track.streamHeaders),
                    httpClient = httpClient,
                    destinationFile = temp,
                )
                activeCache.commitTemp(key, temp, "flac")
            } catch (e: IOException) {
                temp.delete()
                throw e
            }
        }
        val streamUrl = track.streamUrl?.trim().orEmpty()
        if (streamUrl.isEmpty() || track.isLive || HlsLiveDecoder.isHlsUrl(streamUrl, track.mimeType)) {
            return null
        }
        val effectiveTransform = transform ?: extractTransformFromHeaders(track.streamHeaders)
        val ext = guessExtension(streamUrl, track.mimeType, track.codec)
        return downloadToCache(
            activeCache = activeCache,
            cacheKey = "${track.id}:$streamUrl",
            url = streamUrl,
            headers = stripInternalHeaders(track.streamHeaders),
            extHint = ext,
            transform = effectiveTransform,
        )
    }

    private fun openDashFlac(track: DesktopAudioTrack, manifest: String): PcmAudioDecoder {
        val headers = stripInternalHeaders(track.streamHeaders)
        val activeCache = cache
        if (activeCache != null) {
            val key = "dash:${track.id}"
            activeCache.get(key, "flac")?.let { cached ->
                return AudioDecoderFactory.openFile(cached)
            }
            val temp = activeCache.allocateTemp(key, "flac")
            try {
                DashFlacRemuxer.downloadAndRemux(manifest, headers, httpClient, temp)
                val committed = activeCache.commitTemp(key, temp, "flac")
                return AudioDecoderFactory.openFile(committed)
            } catch (e: IOException) {
                temp.delete()
                throw e
            }
        }
        val plan = DashFlacRemuxer.parseMpd(manifest)
            ?: throw IOException("Invalid MPEG-DASH FLAC manifest")
        val initBytes = fetchSingleBytes(plan.initUrl, headers)
        val segments = plan.segmentUrls.map { fetchSingleBytes(it, headers) }
        val flacBytes = DashFlacRemuxer.remuxSegmentsToBytes(initBytes, segments)
        return AudioDecoderFactory.openBytes(flacBytes, hintExt = "flac", containerHint = "flac")
    }

    private fun openProgressiveHttpOrHls(
        url: String,
        headers: Map<String, String>,
        track: DesktopAudioTrack,
    ): PcmAudioDecoder {
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        val response = httpClient.newCall(reqBuilder.build()).execute()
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

    private fun downloadToCache(
        activeCache: DesktopStreamCache,
        cacheKey: String,
        url: String,
        headers: Map<String, String>,
        extHint: String,
        transform: FileTransform?,
    ): File {
        activeCache.get(cacheKey, extHint)?.let { return it }
        val temp = activeCache.allocateTemp(cacheKey, extHint)
        try {
            fetchStreamToFile(url, headers, temp, transform)
            return activeCache.commitTemp(cacheKey, temp, extHint)
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    private fun fetchStreamToBytes(
        url: String,
        headers: Map<String, String>,
        transform: FileTransform?,
    ): ByteArray {
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        if (headers.keys.none { it.equals("Range", ignoreCase = true) }) {
            reqBuilder.header("Range", "bytes=0-")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("Stream HTTP ${response.code}")
            }
            val rawStream = response.body.byteStream()
            val input = if (transform != null) {
                PatternedBlowfish.open(rawStream, transform, position = 0L)
            } else {
                rawStream
            }
            return input.use { it.readBytes() }
        }
    }

    private fun fetchStreamToFile(
        url: String,
        headers: Map<String, String>,
        destination: File,
        transform: FileTransform?,
    ) {
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        val supportsRangeHeader = headers.keys.none { it.equals("Range", ignoreCase = true) }
        if (supportsRangeHeader) {
            reqBuilder.header("Range", "bytes=0-")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("Stream HTTP ${response.code}")
            }
            val rawStream = response.body.byteStream()
            val input = if (transform != null) {
                PatternedBlowfish.open(rawStream, transform, position = 0L)
            } else {
                rawStream
            }
            input.use { stream ->
                BufferedOutputStream(FileOutputStream(destination), 32 * 1024).use { out ->
                    stream.copyTo(out, bufferSize = 32 * 1024)
                }
            }
        }
    }

    private fun fetchSingleBytes(url: String, headers: Map<String, String>): ByteArray {
        val reqBuilder = Request.Builder().url(url)
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}")
            }
            return response.body.bytes()
        }
    }

    /**
     * Decodes a continuous non-HLS HTTP live stream (e.g. Icecast/Shoutcast MP3/AAC) in rolling chunks.
     */
    private class LiveHttpStreamDecoder(
        private val response: okhttp3.Response,
        private val stream: java.io.InputStream,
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
        private const val LIVE_CHUNK_BYTES = 64 * 1024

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
            return FileTransform(
                keyHex = key,
                ivHex = iv,
                segmentBytes = segment,
                every = every,
                offset = offset,
            ).checked()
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
