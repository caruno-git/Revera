// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** The file of a track the engine plays, picked from its manifest. */
class ChosenFile(val fileId: String, val format: Int, val bitrate: Int, val audioQuality: String, val gainDb: Double?)

/**
 * Track -> playable media: picks the file from the state machine's manifest, then asks
 * storage-resolve for CDN URLs and the seektable for the fragment layout and PSSH. Results are
 * cached per file until their CDN token expires (24 h measured), which is what makes a preloaded
 * skip free of network round trips.
 */
internal class Resolver(
    private val sp: SpClient,
    private val config: EngineConfig,
    private val env: Environment,
) {
    private val cache = LinkedHashMap<String, PlayableMedia>()
    var spclient: String = ""

    // Cache access is serialized by NativeEngine. Only fetch(), which does not touch it, runs in lookahead jobs.
    fun isFresh(media: PlayableMedia): Boolean = media.expiresAtMs - 60_000 > env.nowMs()
    fun cached(fileId: String): PlayableMedia? {
        val media = cache.remove(fileId) ?: return null
        if (!isFresh(media)) return null
        cache[fileId] = media
        return media
    }
    fun remember(media: PlayableMedia) {
        cache.remove(media.fileId)
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val iter = cache.entries.iterator()
            while (iter.hasNext()) {
                if (!isFresh(iter.next().value)) iter.remove()
            }
            while (cache.size >= MAX_CACHE_ENTRIES) {
                val oldest = cache.keys.firstOrNull() ?: break
                cache.remove(oldest)
            }
        }
        cache[media.fileId] = media
    }

    suspend fun resolve(track: SmTrack, file: ChosenFile): PlayableMedia =
        cached(file.fileId) ?: fetch(track, file).also(::remember)

    suspend fun fetch(track: SmTrack, file: ChosenFile): PlayableMedia {
        val (sr, st) = coroutineScope {
            val srDeferred = async {
                EngineJson.decodeFromString(
                    StorageResolveResponse.serializer(),
                    sp.send("GET", storageResolveUrl(spclient, file), HeaderProfile.AUTH).text(),
                )
            }
            val stDeferred = async {
                EngineJson.decodeFromString(
                    SeektableResponse.serializer(),
                    sp.send("GET", EngineConfig.SEEKTABLES + file.fileId, HeaderProfile.NONE).text(),
                )
            }
            srDeferred.await() to stDeferred.await()
        }
        if (sr.result != "CDN" || sr.cdnUrls.isEmpty()) throw EngineException.Protocol("storage-resolve ${sr.result} for ${file.fileId}")
        return toMedia(track, file, sr, st, config, env.nowMs())
    }

    /** `track-playback/v1/media/{uri}`: a track's manifest outside any state machine. */
    suspend fun lookup(uri: String): SmTrack? {
        val r = sp.send("GET", "$spclient/track-playback/v1/media/$uri?$MANIFEST_FORMATS_QUERY", HeaderProfile.PLAYER)
        return EngineJson.decodeFromString(MediaResponse.serializer(), r.text()).media[uri]?.item
    }

    companion object {
        private const val MAX_CACHE_ENTRIES = 64
        /** Lists tried in order; the Web Player played `file_ids_mp4` when both lists were allowed. */
        private val LISTS = listOf("file_ids_mp4", "file_ids_mp4_dual")
        private val MANIFEST_FORMATS_QUERY = EngineConfig.MANIFEST_FORMATS.joinToString("&") { "manifestFileFormat=$it" }
        private val CDN_EXPIRY_PREFIX = Regex("""^(\d{9,11})_""")
        private val CDN_EXPIRY_PARAM = Regex("""exp=(\d{9,11})""")

        /**
         * The best audio file the account may play: in [LISTS] order, the highest bitrate whose
         * format bit is set in the register answer's `file_format_filter` (5160 on free: formats
         * 3, 5, 10, 12, so AAC 128 kbit/s although the manifest also lists 256 kbit/s files).
         */
        /** The best file the account may play, or the smallest one when [lowest] (a listen mirror, never heard). */
        fun chooseFile(track: SmTrack, filter: Long, lowest: Boolean = false): ChosenFile? {
            for (list in LISTS) {
                val files = track.manifest[list] ?: continue
                var bestFile: ManifestFile? = null
                var bestFileId = ""
                var bestFormat = 0
                var bestScore = if (lowest) Int.MAX_VALUE else Int.MIN_VALUE
                for (i in files.indices) {
                    val f = files[i]
                    val fileId = f.fileId ?: continue
                    if (f.trackType == "VIDEO") continue
                    val fmt = f.format?.toIntOrNull() ?: continue
                    if (filter != 0L && (fmt !in 0..62 || ((filter shr fmt) and 1L) != 1L)) continue
                    val score = if (lowest) f.bitrate?.takeIf { it > 0 } ?: Int.MAX_VALUE else f.bitrate ?: 0
                    if (bestFile == null || (if (lowest) score < bestScore else score > bestScore)) {
                        bestFile = f
                        bestFileId = fileId
                        bestFormat = fmt
                        bestScore = score
                    }
                }
                if (bestFile != null) {
                    return ChosenFile(bestFileId, bestFormat, bestFile.bitrate ?: 0, bestFile.audioQuality ?: "HIGH", bestFile.gainDb)
                }
            }
            return null
        }

        /** Query string constants measured on every storage-resolve call (Firefox and Chrome). */
        fun storageResolveUrl(spclient: String, file: ChosenFile) =
            "$spclient/storage-resolve/v2/files/audio/interactive/${file.format}/${file.fileId}?version=10000000&product=9&platform=39&alt=json"

        @OptIn(ExperimentalEncodingApi::class)
        fun toMedia(track: SmTrack, file: ChosenFile, sr: StorageResolveResponse, st: SeektableResponse, config: EngineConfig, now: Long): PlayableMedia {
            var offset = st.offset
            var time = 0L
            val segments = st.segments.map { s ->
                val seg = PlayableMedia.Segment(offset until offset + s.size, time, s.duration)
                offset += s.size
                time += s.duration
                seg
            }
            val init = st.initRange?.let { it.start..it.end } ?: (0L until st.offset)
            // Rounded, not truncated: the Web Player's file duration for this seektable (150.2266 s)
            // was 150227 in `ms_file_duration` and the finalized PUT (end-of-track, 2026-11-10).
            val durationMs = if (st.timescale > 0) (time * 1000 + st.timescale / 2) / st.timescale else track.metadata.duration
            return PlayableMedia(
                trackUri = track.metadata.uri,
                fileId = file.fileId,
                format = file.format,
                codec = "mp4a.40.2",
                bitrate = file.bitrate,
                cdnUrls = sr.cdnUrls,
                cdnHeaders = browserHeaders(sr.cdnUrls.first(), config),
                initRange = init,
                firstSegmentOffset = st.offset,
                timescale = st.timescale,
                segments = segments,
                widevinePssh = st.pssh["widevine"]?.takeIf { it.isNotEmpty() }?.let { Base64.decode(it) },
                durationMs = durationMs,
                gainDb = file.gainDb,
                expiresAtMs = cdnExpiry(sr.cdnUrls.first()) ?: (now + sr.ttl * 1000),
            )
        }

        /** The CDN token starts with its expiry in epoch seconds: `?1794354467_...`, `exp=1794354467~`. */
        fun cdnExpiry(url: String): Long? {
            val q = url.substringAfter('?', "")
            if (q.isEmpty()) return null
            val s = CDN_EXPIRY_PREFIX.find(q)?.groupValues?.get(1)
                ?: CDN_EXPIRY_PARAM.find(q)?.groupValues?.get(1)
            return s?.toLongOrNull()?.times(1000)
        }
    }
}
