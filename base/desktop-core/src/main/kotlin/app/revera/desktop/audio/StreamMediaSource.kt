/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.FileTransform
import app.revera.desktop.contracts.DesktopAudioTrack
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.Locale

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
    ): PcmAudioDecoder = withStreamCallCanceller { canceller ->
        openImpl(track, transform, cachedFile, canceller) { awaitOkHttpCallResponse(it) }
    }

    fun cacheTrackStream(
        track: DesktopAudioTrack,
        transform: FileTransform? = null,
    ): File? = cacheTrackStreamImpl(track, transform, canceller = null) { it.execute() }

    /** Cancels in-flight OkHttp [Call] immediately on coroutine cancellation and deletes partial `.tmp` files. */
    suspend fun cacheTrackStreamCancellable(
        track: DesktopAudioTrack,
        transform: FileTransform? = null,
    ): File? = withStreamCallCanceller { canceller ->
        cacheTrackStreamImpl(track, transform, canceller) { awaitOkHttpCallResponse(it) }
    }

    private inline fun openImpl(
        track: DesktopAudioTrack,
        transform: FileTransform?,
        cachedFile: File?,
        canceller: StreamCallCanceller?,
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
            val call = httpClient.newCall(StreamMediaHttpTransport.buildRequest(streamUrl, cleanHeaders, addRange = false))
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
        val bytes = StreamMediaHttpTransport.downloadStreamToBytes(
            httpClient = httpClient,
            url = streamUrl,
            headers = cleanHeaders,
            addRange = true,
            transform = effectiveTransform,
            canceller = canceller,
            executeCall = executeCall,
        )
        return AudioDecoderFactory.openBytes(bytes, hintExt = extHint, containerHint = extHint)
    }

    private inline fun cacheTrackStreamImpl(
        track: DesktopAudioTrack,
        transform: FileTransform?,
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ): File? {
        localFileIfPresent(track)?.let { return it }
        val activeCache = cache ?: return null
        val manifest = track.dashManifest?.trim().orEmpty()
        if (manifest.isNotEmpty()) {
            return downloadDashFlacToCache(activeCache, track, manifest, canceller, executeCall)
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
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ): PcmAudioDecoder {
        val activeCache = cache
        if (activeCache != null) {
            val file = downloadDashFlacToCache(activeCache, track, manifest, canceller, executeCall)
            return AudioDecoderFactory.openFile(file)
        }
        val headers = stripInternalHeaders(track.streamHeaders)
        val flacBytes = StreamMediaHttpTransport.downloadDashFlacToBytes(
            httpClient = httpClient,
            manifest = manifest,
            headers = headers,
            canceller = canceller,
            executeCall = executeCall,
        )
        return AudioDecoderFactory.openBytes(flacBytes, hintExt = "flac", containerHint = "flac")
    }

    private inline fun downloadDashFlacToCache(
        activeCache: DesktopStreamCache,
        track: DesktopAudioTrack,
        manifest: String,
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ): File {
        val key = "dash:${track.id}"
        activeCache.get(key, "flac")?.let { return it }
        val headers = stripInternalHeaders(track.streamHeaders)
        val temp = activeCache.allocateTemp(key, "flac")
        return try {
            StreamMediaHttpTransport.downloadDashFlacToFile(
                httpClient = httpClient,
                manifestOrUri = manifest,
                headers = headers,
                destinationFile = temp,
                canceller = canceller,
                executeCall = executeCall,
            )
            activeCache.commitTemp(key, temp, "flac")
        } catch (e: CancellationException) {
            temp.delete()
            throw e
        } catch (e: IOException) {
            temp.delete()
            throw e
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
        canceller: StreamCallCanceller?,
        executeCall: (Call) -> Response,
    ): File {
        activeCache.get(cacheKey, extHint)?.let { return it }
        val temp = activeCache.allocateTemp(cacheKey, extHint)
        return try {
            StreamMediaHttpTransport.downloadStreamToFile(
                httpClient = httpClient,
                url = url,
                headers = headers,
                addRange = true,
                destination = temp,
                transform = transform,
                canceller = canceller,
                executeCall = executeCall,
            )
            activeCache.commitTemp(cacheKey, temp, extHint)
        } catch (e: CancellationException) {
            temp.delete()
            throw e
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    companion object {
        const val HEADER_BLOWFISH_KEY = "X-Revera-Blowfish-Key"
        const val HEADER_BLOWFISH_IV = "X-Revera-Blowfish-Iv"
        const val HEADER_BLOWFISH_SEGMENT = "X-Revera-Blowfish-Segment"
        const val HEADER_BLOWFISH_EVERY = "X-Revera-Blowfish-Every"
        const val HEADER_BLOWFISH_OFFSET = "X-Revera-Blowfish-Offset"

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
