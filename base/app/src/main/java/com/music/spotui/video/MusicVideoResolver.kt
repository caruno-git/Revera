package com.music.spotui.video

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.myspoti.host.android.MyspotiRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves a track's official YouTube music video and aligns its soundtrack with the song
 * (fast prefix alignment on lookup, followed by full-track FFT refinement once playback starts).
 */
internal class MusicVideoResolver(
    private val appProvider: () -> Context,
) {
    // One look-up and one full refinement at a time (CPU / network).
    private val resolveLock = Mutex()
    private val refineLock = Mutex()

    private data class Retained(val request: Long, val files: RefinementFiles)

    private val retained = ConcurrentHashMap<String, Retained>()

    /**
     * The track's official clip, or none:
     * - only videos YouTube files as official music videos (MUSIC_VIDEO_TYPE_OMV,
     *   published by the artist or the label), never fan uploads;
     * - not a still image (some "official" uploads are the cover over the song);
     * - its soundtrack really is this song: the start of the song (45 s) is found in
     *   the start of the clip (100 s), which also gives the time offset.
     * null = could not decide (network / decoding error): not cached, retried later.
     */
    suspend fun resolve(
        trackId: String,
        title: String,
        artist: String,
        durationMs: Long,
        request: Long,
    ): MusicVideoController.State? = resolveLock.withLock {
        val t0 = SystemClock.elapsedRealtime()
        val token = UUID.randomUUID().toString()
        val safeId = safeTrackKey(trackId)
        val cacheDir = appProvider().cacheDir
        val refFile = File(cacheDir, "mv_ref_${safeId}_$token")
        val candidateFiles = mutableListOf<File>()
        try {
            coroutineScope {
                val song = async(Dispatchers.IO) {
                    runInterruptible { findReferenceAudio(title, artist, durationMs) }
                }
                // Spotify has a clip of this song (its "switch to video"): a label's upload that
                // YouTube files as an ordinary video can be it (Bu$hi's "6 O'clock").
                val spotifyHasVideo = async(Dispatchers.IO) {
                    withTimeoutOrNull(SPOTIFY_VIDEO_HINT_TIMEOUT_MS) {
                        try {
                            MyspotiRuntime.api.catalog.track("spotify:track:$trackId").hasVideo
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                    } ?: false
                }
                val candidates = withContext(Dispatchers.IO) {
                    YouTubeSource.videoCandidates(title, artist, durationMs)
                }.take(MAX_CANDIDATES)
                // No audio download until an official, moving clip needs verification.
                val referenceFeatures = async(Dispatchers.Default, start = CoroutineStart.LAZY) {
                    val reference = song.await() ?: error("No reference audio")
                    downloadAudioFile(reference.url, refFile)
                    runInterruptible { AudioAlign.features(AudioAlign.decode(refFile, PREFIX_SONG_SECONDS)) }
                }
                val relaxed = spotifyHasVideo.await()
                if (relaxed) Log.i(TAG, "$title: Spotify has a clip of it, ordinary uploads checked too")
                val result = firstVerifiedClip<YouTubeSource.Hit, MusicVideoController.State>(
                    candidates,
                    accepts = { it == "MUSIC_VIDEO_TYPE_OMV" || (relaxed && it == "MUSIC_VIDEO_TYPE_UGC") },
                    classify = { c ->
                        withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.musicVideoType(c.url) } }
                    },
                    verify = { c ->
                        val candFile = File(cacheDir, "mv_cand_${safeId}_${candidateFiles.size}_$token")
                        candidateFiles.add(candFile)
                        try {
                            val info = withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.info(c.url) } }
                            val trusted = YouTubeSource.isTrustedClip(info, artist, relaxed)
                            if (!trusted) {
                                Log.i(
                                    TAG,
                                    "candidate ${info.name} (${info.uploaderName}, verified=${info.isUploaderVerified}): not the artist's clip",
                                )
                            }
                            val still = if (trusted) {
                                withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.isStatic(info) } }
                            } else {
                                false
                            }
                            when {
                                !trusted -> ClipVerification()
                                still == null -> ClipVerification(failed = true)
                                still -> ClipVerification()
                                song.await() == null -> ClipVerification(MusicVideoController.State.Unavailable)
                                song.await()?.url == c.url -> ClipVerification()
                                else -> {
                                    referenceFeatures.start()
                                    downloadAudioFile(c.url, candFile)
                                    val candidate = withContext(Dispatchers.Default) {
                                        runInterruptible { AudioAlign.features(AudioAlign.decode(candFile, PREFIX_VIDEO_SECONDS)) }
                                    }
                                    val reference = referenceFeatures.await()
                                    val map = withContext(Dispatchers.Default) {
                                        AudioAlign.align(reference, candidate)
                                    }
                                    Log.i(TAG, "candidate ${c.name} (${c.uploader}): score ${"%.2f".format(Locale.US, map.score)}")
                                    if (map.score >= MusicVideoAnswerCache.MIN_SCORE && map.segments.isNotEmpty()) {
                                        val files = RefinementFiles.retain(refFile, candFile, cacheDir)
                                        val id = files?.let { owned ->
                                            val key = owned.reference.name
                                            retained[key] = Retained(request, owned)
                                            key
                                        }
                                        ClipVerification(MusicVideoController.State.Ready(trackId, c.url, map, refinementToken = id))
                                    } else {
                                        ClipVerification()
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            Log.w(TAG, "candidate failed: ${e.javaClass.simpleName}")
                            ClipVerification(failed = true)
                        } finally {
                            candFile.delete()
                        }
                    },
                )
                // A LAZY reference job must not keep the scope alive when no clip was tested.
                referenceFeatures.cancel()
                song.cancel()
                Log.i(TAG, "$title: clip lookup ${SystemClock.elapsedRealtime() - t0} ms, found=${result.value is MusicVideoController.State.Ready}")
                result.value ?: if (result.failed) null else MusicVideoController.State.Unavailable
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LinkageError) {
            // Linkage errors name the class a build lacks (a shrunk one, reported); others may carry a URL.
            // A class that failed to load says why in its cause (its own message is null).
            val cause = (e as? ExceptionInInitializerError)?.cause
                ?.let { " (${it.javaClass.simpleName}: ${it.message?.take(120)})" } ?: ""
            Log.w(TAG, "Video resolution failed: ${e.javaClass.simpleName}: ${e.message}$cause")
            null
        } catch (e: Exception) {
            Log.w(TAG, "Video resolution failed: ${e.javaClass.simpleName}")
            null
        } finally {
            refFile.delete()
            candidateFiles.forEach { it.delete() }
        }
    }

    /** Full-track FFT alignment using retained audio files when available, downloading otherwise. */
    suspend fun computeFullMap(
        ready: MusicVideoController.State.Ready,
        title: String,
        artist: String,
        durationMs: Long,
    ): AudioAlign.TimeMap? {
        var files = ready.refinementToken?.let { retained.remove(it)?.files }
        return try {
            val target = files ?: RefinementFiles.empty(appProvider().cacheDir).also { created ->
                files = created
                withContext(Dispatchers.IO) {
                    val song = runInterruptible { findReferenceAudio(title, artist, durationMs) }
                        ?: error("No reference audio for refinement")
                    coroutineScope {
                        val reference = async { downloadAudioFile(song.url, created.reference) }
                        val candidate = async { downloadAudioFile(ready.videoUrl, created.candidate) }
                        reference.await()
                        candidate.await()
                    }
                }
            }
            val full = refineLock.withLock {
                coroutineScope {
                    val reference = async(Dispatchers.Default) {
                        runInterruptible { AudioAlign.features(AudioAlign.decode(target.reference)) }
                    }
                    val candidate = async(Dispatchers.Default) {
                        runInterruptible { AudioAlign.features(AudioAlign.decode(target.candidate)) }
                    }
                    AudioAlign.align(reference.await(), candidate.await())
                }
            }
            currentCoroutineContext().ensureActive()
            full.takeIf { it.score >= MusicVideoAnswerCache.MIN_SCORE && it.segments.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Full alignment failed: ${e.javaClass.simpleName}")
            null
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { files?.close() }
        }
    }

    /** Delete only files not yet transferred to a running refinement. */
    fun discardRetained(scope: CoroutineScope, token: String? = null, request: Long? = null) {
        val keys = if (token != null) {
            listOf(token)
        } else {
            retained.entries.filter { request == null || it.value.request == request }.map { it.key }
        }
        val files = keys.mapNotNull { retained.remove(it)?.files }
        if (files.isNotEmpty()) {
            scope.launch(Dispatchers.IO) { files.forEach { it.close() } }
        }
    }

    private fun findReferenceAudio(title: String, artist: String, durationMs: Long): YouTubeSource.Hit? =
        YouTubeSource.findSong(title, artist, durationMs) ?: YouTubeSource.findAudio(title, artist, durationMs)

    /**
     * Downloads a YouTube item's audio into [out]: AAC first (same decoder on both
     * sides cancels its delay), lowest bitrate first; a stream YouTube no longer
     * serves (empty / truncated) falls back to the next; a refusal (403) gets fresh URLs once.
     */
    private suspend fun downloadAudioFile(url: String, out: File): File =
        try {
            downloadAudioFileOnce(out, runInterruptible(Dispatchers.IO) { YouTubeSource.info(url) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (e.message?.contains("403") != true) throw e
            downloadAudioFileOnce(out, runInterruptible(Dispatchers.IO) { YouTubeSource.info(url, fresh = true) })
        }

    private suspend fun downloadAudioFileOnce(out: File, info: StreamInfo): File {
        val streams = info.audioStreams
            .filter { it.format == MediaFormat.WEBMA_OPUS || it.format == MediaFormat.M4A }
            .sortedWith(
                compareBy(
                    { if (it.format == MediaFormat.M4A) 0 else 1 },
                    { if (it.averageBitrate > 0) it.averageBitrate else Int.MAX_VALUE },
                ),
            )
        if (streams.isEmpty()) error("no audio stream")
        var last: Exception? = null
        for (audio in streams.take(MAX_AUDIO_STREAM_ATTEMPTS)) {
            try {
                RangeAudioDownload.fetch(YouTubeSource.http, audio.content, out, MusicVideoPlayback.streamHeaders(audio.content))
                val expected = if (audio.averageBitrate > 0 && info.duration > 0) {
                    audio.averageBitrate * 1000L / 8 * info.duration
                } else {
                    0L
                }
                if (out.length() < MIN_AUDIO_BYTES || (expected > 0 && out.length() < expected * 0.6)) {
                    error("${out.length() / 1024} KB, expected ~${expected / 1024} KB")
                }
                return out
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                last = e
            }
        }
        throw last ?: IllegalStateException("no usable audio")
    }

    private companion object {
        const val TAG = "MusicVideo"
        const val SPOTIFY_VIDEO_HINT_TIMEOUT_MS = 4_000L
        const val MAX_CANDIDATES = 6
        const val PREFIX_SONG_SECONDS = 45
        const val PREFIX_VIDEO_SECONDS = 100
        const val MAX_AUDIO_STREAM_ATTEMPTS = 3
        const val MIN_AUDIO_BYTES = 50_000L
    }
}
