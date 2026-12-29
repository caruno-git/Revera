/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDebugEventKind
import app.revera.desktop.contracts.DesktopDebugEventStatus
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.runtime.DesktopDebugMonitorImpl
import app.revera.desktop.runtime.DesktopPlaybackAdapters
import java.io.IOException

/**
 * Resolves, opens, and enriches a playback deck for [DesktopAudioEngineImpl], consuming
 * prefetched tracks when available and transparently falling back on librespot or stale HTTP URLs.
 */
internal class DesktopEngineDeckOpener(
    private val prefetcher: DesktopQueuePrefetcher,
    private val streamSource: StreamMediaSource,
    private val streamResolver: suspend (DesktopAudioTrack, Boolean) -> DesktopAudioTrack,
    private val streamInvalidator: ((DesktopAudioTrack) -> Unit)?,
    private val debugMonitor: DesktopDebugMonitorImpl?,
    private val logger: DesktopLogger,
) {
    suspend fun openDeck(queueIndex: Int, track: DesktopAudioTrack): OpenPlaybackDeck {
        val openStartNs = System.nanoTime()
        val prefetched = prefetcher.awaitAndConsume(track.id)
        if (prefetched != null) {
            debugMonitor?.recordEvent(
                kind = DesktopDebugEventKind.CACHE,
                status = DesktopDebugEventStatus.CACHE_HIT,
                source = prefetched.track.sourceExtensionId ?: prefetched.track.source.name,
                summary = "Prefetch hit '${track.title}'",
                detail = track.artist,
                durationMs = (System.nanoTime() - openStartNs) / 1_000_000L,
                bytes = prefetched.cachedFile?.takeIf { it.isFile }?.length(),
            )
        }
        var resolved = prefetched?.track ?: streamResolver(track, false)
        val decoder = try {
            streamSource.openCancellable(resolved, cachedFile = prefetched?.cachedFile)
        } catch (e: IOException) {
            val recovered = recoverOpenFailure(track, resolved, e) ?: throw e
            resolved = recovered.first
            recovered.second
        }
        if (prefetched == null) {
            debugMonitor?.recordEvent(
                kind = DesktopDebugEventKind.CACHE,
                status = DesktopDebugEventStatus.OK,
                source = resolved.sourceExtensionId ?: resolved.source.name,
                summary = "Opened stream '${track.title}'",
                detail = "${resolved.codec ?: decoder.info.codec} · ${track.artist}",
                durationMs = (System.nanoTime() - openStartNs) / 1_000_000L,
            )
        }
        val enriched = resolved.copy(
            durationMs = if (decoder.info.durationMs > 0L) decoder.info.durationMs else resolved.durationMs,
            codec = resolved.codec ?: decoder.info.codec,
            sampleRateHz = resolved.sampleRateHz ?: decoder.info.sampleRateHz,
            bitDepth = resolved.bitDepth ?: decoder.info.bitDepth,
            bitrateKbps = resolved.bitrateKbps ?: decoder.info.bitrateKbps.takeIf { it > 0 },
        )
        return OpenPlaybackDeck(queueIndex = queueIndex, track = enriched, decoder = decoder)
    }

    private suspend fun recoverOpenFailure(
        originalTrack: DesktopAudioTrack,
        failedTrack: DesktopAudioTrack,
        error: IOException,
    ): Pair<DesktopAudioTrack, PcmAudioDecoder>? {
        val msg = error.message.orEmpty()
        val isLibrespot = failedTrack.streamUrl?.startsWith(DesktopLibrespotService.URI_SCHEME) == true
        if (isLibrespot) {
            logger.warn(TAG, "librespot open failed for '${originalTrack.title}', falling back: $msg")
            val fallbackTrack = streamResolver(
                originalTrack.copy(
                    streamUrl = null,
                    dashManifest = null,
                    sourceExtensionId = DesktopPlaybackAdapters.CASCADE_FALLBACK_PROVIDER_ID,
                ),
                false,
            )
            if (!fallbackTrack.streamUrl.isNullOrBlank() &&
                !fallbackTrack.streamUrl.startsWith(DesktopLibrespotService.URI_SCHEME)
            ) {
                return fallbackTrack to streamSource.openCancellable(fallbackTrack, cachedFile = null)
            }
            return null
        }
        val isStaleHttp = msg.contains("HTTP 403") || msg.contains("HTTP 410") || msg.contains("HTTP 401")
        if (isStaleHttp && streamInvalidator != null && failedTrack.localPath.isNullOrBlank()) {
            streamInvalidator.invoke(failedTrack)
            val refreshed = streamResolver(originalTrack.copy(streamUrl = null, dashManifest = null), false)
            if (!refreshed.streamUrl.isNullOrBlank() && refreshed.streamUrl != failedTrack.streamUrl) {
                return refreshed to streamSource.openCancellable(refreshed, cachedFile = null)
            }
        }
        return null
    }

    companion object {
        private const val TAG = "DesktopAudioEngine"
    }
}
