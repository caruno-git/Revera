/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.runtime

import app.myspoti.api.NowPlaying
import app.myspoti.api.Repeat
import app.myspoti.api.Uri
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.LocalNow
import app.myspoti.api.sync.SyncTrack
import app.myspoti.extensions.TrackInfo
import app.revera.desktop.audio.DesktopBuiltinAudioResolver
import app.revera.desktop.audio.DesktopLibrespotService
import app.revera.desktop.contracts.DesktopAudioEngine
import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopDspConfig
import app.revera.desktop.contracts.DesktopDspSettings
import app.revera.desktop.contracts.DesktopExtensionHost
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import app.revera.desktop.contracts.DesktopOsIntegration
import app.revera.desktop.contracts.DesktopPlaybackController
import app.revera.desktop.contracts.DesktopPlaybackState
import app.revera.desktop.contracts.DesktopSettingsStore
import app.revera.desktop.contracts.DesktopTrackSource
import app.revera.desktop.host.DesktopSlimChromiumAudioHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal object DesktopPlaybackAdapters {
    internal const val CASCADE_FALLBACK_PROVIDER_ID = "revera.builtin.cascade"

    fun toExtensionTrackInfo(track: DesktopAudioTrack): TrackInfo = TrackInfo(
        id = track.id, uri = track.uri, title = track.title, artist = track.artist,
        artists = track.artists, album = track.album, durationMs = track.durationMs,
        isrc = track.isrc, cover = track.coverUrl,
    )

    fun toLocalNow(state: DesktopPlaybackState, speed: Float, contextUri: String = ""): LocalNow? {
        val current = state.currentTrack ?: return null
        val eligibleSource = when (current.source) {
            DesktopTrackSource.EXTENSION -> true
            DesktopTrackSource.YTMUSIC -> current.uri.startsWith("spotify:track:")
            DesktopTrackSource.LOCAL_FILE, DesktopTrackSource.DOWNLOAD, DesktopTrackSource.LIVE_RADIO, DesktopTrackSource.SPOTIFY_WEB -> false
        }
        if (!eligibleSource) return null
        val nextTrack = state.queue.getOrNull(state.queueIndex + 1)?.let(::toSyncTrack)
        val prevTrack = state.queue.getOrNull(state.queueIndex - 1)?.let(::toSyncTrack)
        return LocalNow(
            track = toSyncTrack(current),
            live = true,
            playing = state.isPlaying,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            buffering = state.isBuffering,
            audible = state.isPlaying && !state.muted,
            rate = speed,
            contextUri = contextUri,
            next = nextTrack,
            previous = prevTrack,
            repeatsCurrent = state.repeat == Repeat.TRACK,
        )
    }

    fun toSyncTrack(track: DesktopAudioTrack): SyncTrack {
        val ids = buildMap {
            if (track.uri.startsWith("spotify:track:")) {
                put("spotify", track.uri.removePrefix("spotify:track:"))
            } else if (track.uri.startsWith("ytmusic:track:")) {
                put("ytmusic", track.uri.removePrefix("ytmusic:track:"))
            }
        }
        return SyncTrack(
            ids = ids,
            isrc = track.isrc,
            title = track.title,
            artists = track.artists.ifEmpty { listOfNotNull(track.artist.takeIf { it.isNotBlank() }) },
            durationMs = track.durationMs,
        )
    }

    fun toOsMediaMetadata(
        state: DesktopPlaybackState,
        usingRemoteSpotify: Boolean,
        canAutoplay: Boolean = false,
    ): DesktopMediaMetadata? {
        val track = state.currentTrack ?: return null
        val isSpotify = usingRemoteSpotify || track.source == DesktopTrackSource.SPOTIFY_WEB
        return DesktopMediaMetadata(
            trackId = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            coverUrl = track.coverUrl,
            coverLocalPath = track.localPath,
            durationMs = state.durationMs,
            positionMs = state.positionMs,
            isPlaying = state.isPlaying,
            canNext = state.queue.size > 1 || state.repeat != Repeat.OFF || isSpotify || canAutoplay,
            canPrevious = state.queue.size > 1 || state.positionMs > 0L || state.repeat != Repeat.OFF || isSpotify,
        )
    }

    fun toPersistedSettings(config: DesktopDspConfig, previous: DesktopDspSettings): DesktopDspSettings =
        previous.copy(
            eqEnabled = config.eqEnabled,
            eqPresetName = config.eqPreset.name,
            customBandGainsDb = if (config.eqPreset.name == "CUSTOM") config.bandGainsDb else previous.customBandGainsDb,
            customPreampDb = if (config.eqPreset.name == "CUSTOM") config.preampDb else previous.customPreampDb,
            autoEqEnabled = config.autoEqEnabled,
            autoEqName = config.autoEqName,
            autoEqGainsDb = if (config.autoEqEnabled) config.bandGainsDb else previous.autoEqGainsDb,
            autoEqPreampDb = if (config.autoEqEnabled) config.preampDb else previous.autoEqPreampDb,
            autoEqFixedBands = config.fixedBands,
            spatialEnabled = config.spatialEnabled,
            spatialWidth = config.spatialWidth,
            reverbEnabled = config.reverbEnabled,
            reverbPresetName = config.reverbPreset.name,
            reverbMix = config.reverbMix,
            reverbRoomSize = config.reverbRoomSize,
            reverbDamping = config.reverbDamping,
            speed = config.speed,
            pitch = config.pitch,
            linkPitchToSpeed = config.linkPitchToSpeed,
            normalizeVolume = config.normalizeVolume,
            normalizeTargetLufs = config.normalizeTargetLufs,
            crossfadeSeconds = config.crossfadeSeconds,
            autoMixEnabled = config.autoMixEnabled,
            bitPerfectBypass = config.bitPerfectBypass,
        )

    fun createListenSyncHost(
        scope: CoroutineScope,
        audioEngine: DesktopAudioEngine,
        settingsStore: DesktopSettingsStore,
        logger: DesktopLogger,
        tag: String,
        playbackProvider: () -> DesktopPlaybackState,
        contextUriProvider: () -> String? = { null },
        usingRemoteSpotify: () -> Boolean,
        routingToExtension: () -> Boolean,
        allowRemoteControl: Boolean = false,
        onPlayRemotePick: suspend (DesktopAudioTrack, Long) -> Unit,
    ): ListenSyncHost = object : ListenSyncHost {
        override fun local(): LocalNow? = toLocalNow(
            playbackProvider(),
            audioEngine.dspConfig.value.speed,
            contextUriProvider().orEmpty(),
        )

        override fun queued(): List<SyncTrack> {
            val state = playbackProvider()
            if (state.queueIndex < 0 || state.queueIndex + 1 >= state.queue.size) return emptyList()
            return state.queue.drop(state.queueIndex + 1).map(::toSyncTrack)
        }

        override val localActive: Boolean get() = !usingRemoteSpotify() && playbackProvider().currentTrack != null
        override val routing: Boolean get() = routingToExtension()
        override val enabled: Boolean get() = settingsStore.current().listenSyncEnabled
        override val dataSaver: Boolean get() = settingsStore.current().dataSaverEnabled
        override val engineIntended: Boolean get() = usingRemoteSpotify()
        override fun pause() { if (allowRemoteControl) scope.launch { audioEngine.pause() } }
        override fun resume() { if (allowRemoteControl) scope.launch { audioEngine.resume() } }
        override fun seekTo(ms: Long) { if (allowRemoteControl) scope.launch { audioEngine.seekTo(ms) } }
        override fun next() { if (allowRemoteControl) scope.launch { audioEngine.next() } }
        override fun previous() { if (allowRemoteControl) scope.launch { audioEngine.previous() } }
        override fun stop() { if (allowRemoteControl) scope.launch { audioEngine.pause() } }
        override fun playHereAgain() { if (allowRemoteControl) scope.launch { audioEngine.resume() } }
        override fun syncRunning(on: Boolean) { logger.debug(tag, "Listen sync active=$on") }
        override fun log(line: String) { logger.debug(tag, "ListenSync: $line") }
        override fun playRemotePick(item: NowPlaying, contextUri: Uri?, positionMs: Long) {
            if (!allowRemoteControl) return
            scope.launch {
                val track = DesktopAudioTrack(
                    id = item.uri.substringAfterLast(':'),
                    uri = item.uri,
                    title = item.name,
                    artist = item.artists.joinToString(", ") { it.name },
                    artists = item.artists.map { it.name },
                    primaryArtistUri = item.artists.firstOrNull()?.uri?.takeIf { it.isNotBlank() },
                    album = item.album?.name.orEmpty(),
                    albumUri = item.album?.uri?.takeIf { it.isNotBlank() },
                    durationMs = item.durationMs,
                    coverUrl = item.imageUrl,
                    source = DesktopTrackSource.EXTENSION,
                )
                onPlayRemotePick(track, positionMs)
            }
        }
    }

    fun enrichTrackWithDownload(
        track: DesktopAudioTrack,
        downloads: DesktopDownloadManager,
    ): DesktopAudioTrack {
        if (!track.localPath.isNullOrBlank()) return track
        val offline = downloads.downloadedTrack(track.id) ?: return track
        val path = offline.outputPath?.takeIf { it.isNotBlank() } ?: return track
        return track.copy(
            source = DesktopTrackSource.DOWNLOAD,
            localPath = path,
            coverUrl = track.coverUrl?.takeIf { it.isNotBlank() } ?: offline.coverUrl?.takeIf { it.isNotBlank() },
        )
    }

    fun observeOsMediaCommands(
        scope: CoroutineScope,
        os: DesktopOsIntegration,
        controller: DesktopPlaybackController,
        logger: DesktopLogger,
        tag: String,
    ): List<Job> = listOf(
        scope.launch {
            os.commands.collect { cmd ->
                try {
                    when (cmd) {
                        DesktopMediaCommand.PLAY -> controller.resume()
                        DesktopMediaCommand.PAUSE, DesktopMediaCommand.STOP -> controller.pause()
                        DesktopMediaCommand.TOGGLE_PLAY_PAUSE -> controller.togglePlayPause()
                        DesktopMediaCommand.NEXT -> controller.next()
                        DesktopMediaCommand.PREVIOUS -> controller.previous()
                        DesktopMediaCommand.SHOW_WINDOW, DesktopMediaCommand.QUIT -> Unit
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(tag, "OS media command $cmd failed: ${e.message}", e)
                }
            }
        },
        scope.launch {
            os.seekCommands.collect { posMs ->
                try {
                    controller.seekTo(posMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(tag, "OS media seek failed: ${e.message}", e)
                }
            }
        },
    )

    suspend fun resolveStreamForEngine(
        track: DesktopAudioTrack,
        ahead: Boolean,
        downloads: DesktopDownloadManager,
        settingsStore: DesktopSettingsStore,
        extensions: DesktopExtensionHost,
        routingToExtension: AtomicBoolean,
        builtinAudioResolver: DesktopBuiltinAudioResolver? = null,
        librespotService: DesktopLibrespotService? = null,
    ): DesktopAudioTrack {
        val downloaded = if (track.sourceExtensionId.isNullOrBlank()) {
            enrichTrackWithDownload(track, downloads)
        } else {
            track
        }
        if (!downloaded.localPath.isNullOrBlank() ||
            !downloaded.streamUrl.isNullOrBlank() ||
            !downloaded.dashManifest.isNullOrBlank()
        ) {
            return downloaded
        }
        val settings = settingsStore.current()
        val skipLibrespot = track.sourceExtensionId == CASCADE_FALLBACK_PROVIDER_ID
        val rawPreferredExt = if (skipLibrespot) {
            null
        } else {
            track.sourceExtensionId?.takeIf { it.isNotBlank() }
                ?: settings.perTrackSourceOverrides[track.id]?.takeIf { it.isNotBlank() }
        }
        val preferredExt = rawPreferredExt?.takeIf { it != DesktopSlimChromiumAudioHost.PROVIDER_ID }
        val forceBuiltin = DesktopBuiltinAudioResolver.isBuiltinProviderId(preferredExt)
        val allowLibrespot = !skipLibrespot &&
            track.uri.startsWith("spotify:track:") &&
            librespotService?.isPremiumReady == true &&
            (preferredExt == null || preferredExt == DesktopLibrespotService.PROVIDER_ID)
        if (allowLibrespot) {
            val kbps = DesktopLibrespotService.resolveTargetBitrateKbps(
                quality = settings.audioQuality,
                dataSaver = settings.dataSaverEnabled,
            )
            return downloaded.copy(
                source = DesktopTrackSource.SPOTIFY_WEB,
                sourceExtensionId = DesktopLibrespotService.PROVIDER_ID,
                streamUrl = "${DesktopLibrespotService.URI_SCHEME}${track.uri}",
                streamHeaders = emptyMap(),
                dashManifest = null,
                mimeType = "audio/ogg",
                codec = "vorbis",
                bitrateKbps = kbps,
            )
        }
        val trackInfo = toExtensionTrackInfo(track)
        routingToExtension.set(true)
        return try {
            val extensionPref = if (preferredExt == DesktopLibrespotService.PROVIDER_ID) null else preferredExt
            val fromExtension = if (forceBuiltin) {
                null
            } else {
                extensions.resolveAudio(trackInfo, ahead = ahead, preferredExtensionId = extensionPref)
            }
            val stream = fromExtension ?: builtinAudioResolver?.resolve(
                track = trackInfo,
                quality = settings.audioQuality,
                dataSaver = settings.dataSaverEnabled,
                preferredProviderId = if (forceBuiltin) preferredExt else null,
            ) ?: return downloaded
            downloaded.copy(
                source = DesktopTrackSource.EXTENSION,
                sourceExtensionId = stream.providerId ?: preferredExt,
                streamUrl = stream.url.ifBlank { null },
                streamHeaders = stream.headers,
                dashManifest = stream.manifest,
                mimeType = stream.mimeType,
                codec = stream.codec ?: downloaded.codec,
                sampleRateHz = stream.sampleRate ?: downloaded.sampleRateHz,
                bitDepth = stream.bitDepth ?: downloaded.bitDepth,
                durationMs = stream.durationMs ?: downloaded.durationMs,
            )
        } finally {
            routingToExtension.set(false)
        }
    }
}
