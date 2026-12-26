/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.myspoti.extensions.AudioStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.Locale

/**
 * Pure-JVM HLS (`.m3u8`) parser and audio variant selector for YouTube and generic HLS manifests.
 * Produces [AudioStream] entries pointing directly at an audio media playlist compatible with
 * [HlsLiveDecoder] and Revera's Rust Symphonia + 32-bit DSP pipeline.
 */
object DesktopHlsAudioFetcher {
    const val HLS_MIME_TYPE = "application/vnd.apple.mpegurl"

    private val ATTR_REGEX = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,\s]+))""", RegexOption.IGNORE_CASE)
    private val ITAG_PATH_REGEX = Regex("""/itag/(\d+)""")
    private val VIDEO_CODEC_PREFIXES = listOf("avc1", "avc3", "hvc1", "hev1", "vp09", "vp9", "av01", "mp4v")

    data class MediaSegment(
        val uri: String,
        val durationSec: Double,
    )

    data class MediaPlaylist(
        val segments: List<MediaSegment>,
        val initSegmentUrl: String?,
        val targetDurationSec: Double?,
        val isEndList: Boolean,
    ) {
        val totalDurationMs: Long
            get() = (segments.sumOf { it.durationSec } * 1000.0).toLong().coerceAtLeast(0L)
    }

    private data class AudioRendition(
        val uri: String,
        val groupId: String,
        val name: String,
        val isDefault: Boolean,
        val isAutoSelect: Boolean,
        val characteristics: String,
        val channels: Int,
        val codecHint: String,
    )

    private data class StreamVariant(
        val uri: String,
        val bandwidth: Long,
        val audioGroup: String,
        val codecs: String,
        val hasResolution: Boolean,
    )

    suspend fun extractStreamFromMaster(
        httpClient: OkHttpClient,
        masterUrl: String,
        headers: Map<String, String> = emptyMap(),
        durationMs: Long? = null,
        preferCompact: Boolean = false,
        providerId: String = DesktopBuiltinAudioResolver.PROVIDER_ID,
    ): AudioStream? {
        val body = fetchPlaylistText(httpClient, masterUrl, headers) ?: return null
        if (!body.contains("#EXTM3U")) return null

        val hasMasterTags = body.contains("#EXT-X-MEDIA:") || body.contains("#EXT-X-STREAM-INF:")
        if (hasMasterTags) {
            val variantUrl = pickBestAudioPlaylistUrl(body, masterUrl, preferCompact) ?: return null
            return AudioStream(
                url = variantUrl,
                headers = headers,
                mimeType = HLS_MIME_TYPE,
                durationMs = durationMs,
                providerId = providerId,
                bitDepth = 16,
                sampleRate = 44_100,
                codec = inferCodecFromPlaylist(body, variantUrl),
            )
        }

        val media = parseMediaPlaylist(body, masterUrl)
        if (media.segments.isEmpty()) return null
        val resolvedDuration = durationMs ?: media.totalDurationMs.takeIf { it > 0L }
        return AudioStream(
            url = masterUrl,
            headers = headers,
            mimeType = HLS_MIME_TYPE,
            durationMs = resolvedDuration,
            providerId = providerId,
            bitDepth = 16,
            sampleRate = 44_100,
            codec = inferCodecFromPlaylist(body, masterUrl),
        )
    }

    fun pickBestAudioPlaylistUrl(
        masterM3u8: String,
        baseUrl: String,
        preferCompact: Boolean = false,
    ): String? {
        val lines = masterM3u8.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val audioRenditions = ArrayList<AudioRendition>()
        val variants = ArrayList<StreamVariant>()

        var pendingVariantAttrs: Map<String, String>? = null
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val type = attrs["TYPE"].orEmpty()
                    val uri = attrs["URI"].orEmpty()
                    if (type.equals("AUDIO", ignoreCase = true) && uri.isNotBlank()) {
                        audioRenditions += AudioRendition(
                            uri = resolveUrl(baseUrl, uri),
                            groupId = attrs["GROUP-ID"].orEmpty(),
                            name = attrs["NAME"].orEmpty(),
                            isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                            isAutoSelect = attrs["AUTOSELECT"].equals("YES", ignoreCase = true),
                            characteristics = attrs["CHARACTERISTICS"].orEmpty(),
                            channels = attrs["CHANNELS"].orEmpty().substringBefore('/').toIntOrNull() ?: 2,
                            codecHint = attrs["CODECS"].orEmpty(),
                        )
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    pendingVariantAttrs = parseAttributes(line.substringAfter(':'))
                }
                !line.startsWith("#") && pendingVariantAttrs != null -> {
                    val attrs = pendingVariantAttrs
                    val bandwidth = attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                        ?: attrs["BANDWIDTH"]?.toLongOrNull()
                        ?: 0L
                    variants += StreamVariant(
                        uri = resolveUrl(baseUrl, line),
                        bandwidth = bandwidth,
                        audioGroup = attrs["AUDIO"].orEmpty(),
                        codecs = attrs["CODECS"].orEmpty(),
                        hasResolution = !attrs["RESOLUTION"].isNullOrBlank(),
                    )
                    pendingVariantAttrs = null
                }
            }
        }

        if (audioRenditions.isNotEmpty()) {
            val groupBandwidth = HashMap<String, Long>()
            for (v in variants) {
                if (v.audioGroup.isNotEmpty()) {
                    val prev = groupBandwidth[v.audioGroup]
                    if (prev == null || v.bandwidth > prev) {
                        groupBandwidth[v.audioGroup] = v.bandwidth
                    }
                }
            }
            val chosen = audioRenditions.maxByOrNull { r ->
                scoreAudioRendition(r, groupBandwidth[r.groupId] ?: 0L, preferCompact)
            }
            if (chosen != null) return chosen.uri
        }

        if (variants.isEmpty()) return null

        val audioOnly = variants.filter { isAudioOnlyVariant(it) }
        if (audioOnly.isNotEmpty()) {
            val best = if (preferCompact) {
                audioOnly.minByOrNull { it.bandwidth }
            } else {
                audioOnly.maxByOrNull { it.bandwidth }
            }
            if (best != null) return best.uri
        }

        return variants.minByOrNull { it.bandwidth }?.uri
    }

    fun parseMediaPlaylist(mediaM3u8: String, baseUrl: String): MediaPlaylist {
        val lines = mediaM3u8.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val segments = ArrayList<MediaSegment>()
        var initSegmentUrl: String? = null
        var targetDurationSec: Double? = null
        var isEndList = false
        var pendingDurationSec = 0.0

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-ENDLIST") -> isEndList = true
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    targetDurationSec = line.substringAfter(':').trim().toDoubleOrNull()
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val uri = parseAttributes(line.substringAfter(':'))["URI"]
                    if (!uri.isNullOrBlank()) {
                        initSegmentUrl = resolveUrl(baseUrl, uri)
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    val durText = line.substringAfter(':').substringBefore(',').trim()
                    pendingDurationSec = durText.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                }
                !line.startsWith("#") -> {
                    segments += MediaSegment(
                        uri = resolveUrl(baseUrl, line),
                        durationSec = pendingDurationSec,
                    )
                    pendingDurationSec = 0.0
                }
            }
        }

        return MediaPlaylist(
            segments = segments,
            initSegmentUrl = initSegmentUrl,
            targetDurationSec = targetDurationSec,
            isEndList = isEndList,
        )
    }

    fun resolveUrl(baseUrl: String, ref: String): String {
        val trimmed = ref.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val okResolved = baseUrl.toHttpUrlOrNull()?.resolve(trimmed)?.toString()
        if (okResolved != null) return okResolved
        return runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

    internal fun parseAttributes(raw: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (match in ATTR_REGEX.findAll(raw)) {
            val key = match.groupValues[1].uppercase(Locale.ROOT)
            val value = match.groupValues[3].ifEmpty { match.groupValues[4] }
            result[key] = value
        }
        return result
    }

    private fun scoreAudioRendition(
        rendition: AudioRendition,
        linkedBandwidth: Long,
        preferCompact: Boolean,
    ): Long {
        var score = 0L
        if (rendition.isDefault) score += 100_000L
        if (rendition.isAutoSelect) score += 30_000L
        val lowerName = rendition.name.lowercase(Locale.ROOT)
        val lowerChars = rendition.characteristics.lowercase(Locale.ROOT)
        if ("describes-video" in lowerChars || "descriptive" in lowerName || "commentary" in lowerName) {
            score -= 200_000L
        }
        val itag = extractItagHint(rendition)
        val qualityRank = when (itag) {
            141, 258, 327 -> 4_000L
            234, 140 -> 3_000L
            233, 139 -> 1_000L
            else -> (linkedBandwidth / 1_000L).coerceIn(0L, 5_000L)
        }
        score += if (preferCompact) -qualityRank else qualityRank
        if (rendition.channels == 2) score += 500L
        if (rendition.codecHint.lowercase(Locale.ROOT).contains("mp4a")) score += 250L
        return score
    }

    private fun extractItagHint(rendition: AudioRendition): Int? {
        rendition.groupId.toIntOrNull()?.let { return it }
        return ITAG_PATH_REGEX.find(rendition.uri)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun isAudioOnlyVariant(variant: StreamVariant): Boolean {
        if (variant.hasResolution) return false
        val lowerCodecs = variant.codecs.lowercase(Locale.ROOT)
        if (lowerCodecs.isBlank()) return false
        return VIDEO_CODEC_PREFIXES.none { lowerCodecs.contains(it) }
    }

    private fun inferCodecFromPlaylist(playlistText: String, url: String): String {
        val combined = "$playlistText $url".lowercase(Locale.ROOT)
        return when {
            combined.contains("mp4a") || combined.contains("aac") -> "aac"
            combined.contains("mp3") || combined.contains("audio/mpeg") -> "mp3"
            else -> "aac"
        }
    }

    private suspend fun fetchPlaylistText(
        httpClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
    ): String? = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        for ((k, v) in headers) {
            builder.header(k, v)
        }
        try {
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body.string()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
