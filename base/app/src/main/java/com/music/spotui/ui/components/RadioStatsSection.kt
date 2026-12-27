package com.music.spotui.ui.components

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import app.myspoti.engine.R
import com.music.spotui.di.LocalPlayer
import com.music.spotui.radio.RadioPlayer
import com.music.spotui.radio.RadioStreamInfo
import java.util.Locale

/**
 * "Stats for nerds" of a Live Radio station: what the player really got from the stream (the HTTP
 * answer, the playlist, the tracks it chose), never what the directory lists. What cannot be
 * found out says so ("Not available") instead of being guessed. Read every second while the sheet is open.
 */
internal object RadioNerdStats {
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun section(c: Context): NerdSection? {
        val station = RadioPlayer.current() ?: return null
        val track = LocalPlayer.current()
        val rows = ArrayList<Pair<String, String>>()
        val na = c.getString(R.string.nerd_radio_not_available)
        fun row(label: Int, value: String?, fallback: String? = null) {
            (value?.takeIf { it.isNotBlank() } ?: fallback)?.let { rows += c.getString(label) to it }
        }

        val main = RadioStreamInfo.main
        val latest = RadioStreamInfo.latest
        val manifest = LocalPlayer.currentManifest() as? androidx.media3.exoplayer.hls.HlsManifest
        val hls = manifest != null
        val audio = LocalPlayer.currentTracks()?.groups
            ?.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let(g::getTrackFormat) }
        val decoder = LocalPlayer.audioFormat()
        val server = RadioStreamInfo.header("server")
        val icy = (main ?: latest)?.headers.orEmpty().filterKeys { it.startsWith("icy-") }

        row(R.string.nerd_radio_station, listOf(station.name, station.country).filter { it.isNotBlank() }.joinToString(" · "))
        row(R.string.nerd_radio_protocol, protocol(c, hls, server, icy.isNotEmpty(), (main?.resolved ?: station.streamUrl)), na)

        // ── The addresses: what the player was given, where it ended up, and for HLS the playlist it reads.
        row(R.string.nerd_radio_stream_url, track?.uri?.toString() ?: station.streamUrl)
        main?.resolved?.takeIf { it != main.requested }?.let { row(R.string.nerd_radio_resolved_url, it) }
        if (manifest != null) {
            row(R.string.nerd_radio_playlist_url, manifest.mediaPlaylist.baseUri.takeIf { it.isNotBlank() })
        }

        // ── The bit rate: only what was measured or what the stream's own playlist says. A server's claim is labelled as one.
        val bitrateRows = ArrayList<Pair<String, String>>()
        if (manifest != null) {
            val variant = manifest.multivariantPlaylist.variants.firstOrNull { it.url.toString() == manifest.mediaPlaylist.baseUri }?.format
                ?: audio
            val peak = listOfNotNull(variant?.peakBitrate, variant?.bitrate).firstOrNull { it > 0 }
            val average = variant?.averageBitrate?.takeIf { it > 0 }
            val text = listOfNotNull(
                average?.let { c.getString(R.string.nerd_radio_average, it / 1000) },
                peak?.let { c.getString(R.string.nerd_radio_peak, it / 1000) },
            ).joinToString(" · ")
            bitrateRows += c.getString(R.string.nerd_radio_bitrate_variant) to text.ifBlank { na }
            val all = manifest.multivariantPlaylist.variants.mapNotNull { v -> listOfNotNull(v.format.peakBitrate, v.format.bitrate).firstOrNull { it > 0 } }
                .map { it / 1000 }.distinct().sorted()
            if (all.size > 1) bitrateRows += c.getString(R.string.nerd_radio_variants) to all.joinToString(", ") { "$it kbit/s" }
        } else {
            val measured = LocalPlayer.bufferedPositionMs()?.let { RadioStreamInfo.measure(it) } ?: RadioStreamInfo.measured()
            bitrateRows += c.getString(R.string.nerd_radio_bitrate_measured) to
                (measured?.let { c.getString(R.string.nerd_bitrate_value, it) } ?: c.getString(R.string.nerd_radio_measuring))
        }
        rows += bitrateRows
        announced(icy["icy-br"])?.let { row(R.string.nerd_radio_bitrate_announced, c.getString(R.string.nerd_bitrate_value, it)) }
        if (station.bitrateKbps > 0) row(R.string.nerd_radio_bitrate_directory, c.getString(R.string.nerd_bitrate_value, station.bitrateKbps))

        // ── The audio itself.
        val format = audio ?: decoder
        val mime = format?.sampleMimeType ?: format?.codecs
        row(R.string.nerd_codec, mime?.let { codecLabel(it, format?.codecs) }, na)
        val rate = decoder?.sampleRate?.takeIf { it > 0 } ?: format?.sampleRate?.takeIf { it > 0 }
        row(R.string.nerd_sample_rate, rate?.let { if (it % 1000 == 0) "${it / 1000} kHz ($it Hz)" else "%.1f kHz (%d Hz)".format(Locale.US, it / 1000.0, it) }, na)
        val channels = decoder?.channelCount?.takeIf { it > 0 } ?: format?.channelCount?.takeIf { it > 0 }
        row(R.string.nerd_channels, channels?.let {
            when (it) { 1 -> c.getString(R.string.nerd_radio_mono); 2 -> c.getString(R.string.nerd_radio_stereo); else -> c.getString(R.string.nerd_radio_channels, it) }
        }, na)
        row(R.string.nerd_radio_content_type, RadioStreamInfo.header("content-type") ?: latest?.headers?.get("content-type"), na)
        row(R.string.nerd_container, audio?.containerMimeType ?: decoder?.containerMimeType)
        row(R.string.nerd_radio_stream_format, streamFormat(c, hls, latest?.headers?.get("content-type"), latest?.requested, mime), na)
        manifest?.mediaPlaylist?.let { p ->
            row(R.string.nerd_radio_playlist, c.getString(R.string.nerd_radio_playlist_value, p.targetDurationUs / 1_000_000.0, p.segments.size))
        }

        // ── The server and what the stream says about itself.
        row(R.string.nerd_radio_server, server, na)
        row(R.string.nerd_radio_icy_name, icy["icy-name"])
        row(R.string.nerd_radio_icy_genre, icy["icy-genre"])
        row(R.string.nerd_radio_icy_url, icy["icy-url"])
        row(R.string.nerd_radio_icy_description, icy["icy-description"])
        row(R.string.nerd_radio_icy_interval, icy["icy-metaint"]?.let { c.getString(R.string.nerd_radio_bytes, it) })
        row(R.string.nerd_radio_now_playing, LocalPlayer.streamTitle(), c.getString(R.string.nerd_radio_none_announced))
        return NerdSection(c.getString(R.string.nerd_section_radio), rows, c.getString(R.string.nerd_radio_note))
    }

    /** The first number of an "icy-br" header ("128" or "128,128"), or null. */
    internal fun announced(value: String?): Int? =
        value?.split(',', ' ')?.firstNotNullOfOrNull { it.trim().toIntOrNull() }?.takeIf { it > 0 }

    private fun protocol(c: Context, hls: Boolean, server: String?, icy: Boolean, url: String): String {
        val transport = if (url.startsWith("https", ignoreCase = true)) "HTTPS" else "HTTP"
        val name = when {
            hls -> c.getString(R.string.nerd_radio_proto_hls)
            server?.contains("icecast", ignoreCase = true) == true -> "Icecast"
            server?.contains("shoutcast", ignoreCase = true) == true -> "SHOUTcast"
            icy -> c.getString(R.string.nerd_radio_proto_icy)
            else -> c.getString(R.string.nerd_radio_proto_http)
        }
        return "$name · $transport"
    }

    /** What the stream is made of, from what its answers and the player's tracks say. */
    private fun streamFormat(c: Context, hls: Boolean, segmentType: String?, segmentUrl: String?, mime: String?): String? {
        if (!hls) return mime?.let { c.getString(R.string.nerd_radio_format_continuous, codecName(it)) }
        val type = segmentType?.substringBefore(';')?.trim()?.lowercase()
        val path = segmentUrl?.substringBefore('?')?.lowercase().orEmpty()
        val container = when {
            type == "video/mp2t" || path.endsWith(".ts") -> "MPEG-TS"
            type == "audio/mp4" || type == "video/mp4" || path.endsWith(".m4s") || path.endsWith(".mp4") || path.endsWith(".m4a") -> "fMP4 (CMAF)"
            type == "audio/aac" || path.endsWith(".aac") -> "AAC (ADTS)"
            type == "audio/mpeg" || path.endsWith(".mp3") -> "MP3"
            else -> return null
        }
        return c.getString(R.string.nerd_radio_format_segments, container)
    }

    /** The codec with its profile where the stream says it (AAC-LC, HE-AAC = AAC+). */
    internal fun codecLabel(mime: String, codecs: String?): String {
        val cs = codecs?.lowercase().orEmpty()
        return when {
            cs.startsWith("mp4a.40.2") -> "AAC-LC"
            cs.startsWith("mp4a.40.5") -> "HE-AAC (AAC+)"
            cs.startsWith("mp4a.40.29") -> "HE-AAC v2 (AAC+ v2)"
            cs.startsWith("mp4a.40.42") -> "xHE-AAC"
            cs.startsWith("mp4a.40.34") || cs.startsWith("mp4a.6b") || cs.startsWith("mp4a.69") -> "MP3"
            mime == MimeTypes.AUDIO_AC3 -> "AC-3"
            mime == MimeTypes.AUDIO_E_AC3 -> "E-AC-3"
            else -> codecName(mime)
        } + (if (cs.isNotBlank() && !mime.equals(codecs, ignoreCase = true)) " ($cs)" else "")
    }
}
