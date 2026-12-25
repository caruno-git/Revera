/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@Serializable
data class SmtcMetadataPayload(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String? = null,
    val coverLocalPath: String? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val isPlaying: Boolean = false,
    val canNext: Boolean = true,
    val canPrevious: Boolean = true,
)

sealed interface SmtcEvent {
    data class Ready(val available: Boolean, val reason: String? = null) : SmtcEvent
    data class Command(val command: DesktopMediaCommand) : SmtcEvent
    data class Seek(val positionMs: Long) : SmtcEvent
}

@Serializable
private data class RawSmtcEvent(
    val type: String = "",
    val command: String? = null,
    val positionMs: Long? = null,
    val available: Boolean? = null,
    val reason: String? = null,
)

class WindowsSmtcBridge(
    private val logger: DesktopLogger? = null,
    private val processStarter: () -> Process = {
        ProcessBuilder(buildProcessCommand())
            .redirectErrorStream(false)
            .start()
    },
    private val clockMs: () -> Long = System::currentTimeMillis,
) : OsMediaController {

    private val lock = Any()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val available = AtomicBoolean(true)
    private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 32)
    private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)

    private var process: Process? = null
    private var stdinWriter: BufferedWriter? = null
    private var readerThread: Thread? = null
    private var stderrThread: Thread? = null
    private var lastMetadata: DesktopMediaMetadata? = null
    private var lastSentMetadata: DesktopMediaMetadata? = null
    private var lastSentPosMs: Long = 0L
    private var lastSentAtMs: Long = 0L

    override val supported: Boolean
        get() = !closed.get() && available.get()

    override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
    override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

    override fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        val proc = try {
            processStarter()
        } catch (e: IOException) {
            available.set(false)
            logger?.warn(TAG, "Unable to start Windows SMTC PowerShell host", e)
            return
        } catch (e: SecurityException) {
            available.set(false)
            logger?.warn(TAG, "Security policy prevented starting Windows SMTC host", e)
            return
        }

        synchronized(lock) {
            if (closed.get()) {
                destroyProcess(proc)
                return
            }
            process = proc
            stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
        }

        val outReader = Thread({ readStdoutLoop(proc) }, "revera-smtc-stdout").apply {
            isDaemon = true
            start()
        }
        val errReader = Thread({ drainStderrLoop(proc) }, "revera-smtc-stderr").apply {
            isDaemon = true
            start()
        }
        synchronized(lock) {
            readerThread = outReader
            stderrThread = errReader
        }
    }

    override fun updateMetadata(metadata: DesktopMediaMetadata) {
        if (closed.get()) return
        val nowMs = clockMs()
        synchronized(lock) {
            lastMetadata = metadata
            if (!available.get() || stdinWriter == null) return
            if (shouldSkipUpdate(lastSentMetadata, lastSentPosMs, lastSentAtMs, metadata, nowMs)) {
                return
            }
            val payload = encodeMetadataPayload(metadata)
            writePayloadLocked(payload, metadata, nowMs)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        available.set(false)
        val procToStop: Process?
        val writerToClose: BufferedWriter?
        val outThread: Thread?
        val errThread: Thread?
        synchronized(lock) {
            procToStop = process
            writerToClose = stdinWriter
            outThread = readerThread
            errThread = stderrThread
            process = null
            stdinWriter = null
            readerThread = null
            stderrThread = null
            lastSentMetadata = null
        }

        try {
            writerToClose?.close()
        } catch (_: IOException) {
            logger?.debug(TAG, "SMTC stdin already closed during shutdown")
        }
        if (procToStop != null) {
            destroyProcess(procToStop)
        }
        outThread?.interrupt()
        errThread?.interrupt()
    }

    private fun readStdoutLoop(proc: Process) {
        try {
            BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                while (!closed.get()) {
                    val line = reader.readLine() ?: break
                    val event = parseEventLine(line) ?: continue
                    handleEvent(event)
                }
            }
        } catch (e: IOException) {
            if (!closed.get()) {
                logger?.debug(TAG, "Windows SMTC stdout closed: ${e.message}")
            }
        } finally {
            if (!closed.get()) {
                available.set(false)
            }
        }
    }

    private fun drainStderrLoop(proc: Process) {
        try {
            BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { reader ->
                while (!closed.get()) {
                    val line = reader.readLine() ?: break
                    if (line.isNotBlank() && !line.startsWith("#< CLIXML")) {
                        logger?.debug(TAG, "SMTC stderr: $line")
                    }
                }
            }
        } catch (_: IOException) {
            return
        }
    }

    private fun handleEvent(event: SmtcEvent) {
        when (event) {
            is SmtcEvent.Ready -> {
                available.set(event.available)
                if (event.available) {
                    logger?.info(TAG, "Windows SMTC bridge ready")
                    val nowMs = clockMs()
                    synchronized(lock) {
                        lastMetadata?.let { pending ->
                            writePayloadLocked(encodeMetadataPayload(pending), pending, nowMs)
                        }
                    }
                } else {
                    logger?.warn(TAG, "Windows SMTC unavailable: ${event.reason ?: "WinRT controls disabled"}")
                }
            }
            is SmtcEvent.Command -> {
                commandsFlow.tryEmit(event.command)
            }
            is SmtcEvent.Seek -> {
                seekCommandsFlow.tryEmit(event.positionMs)
            }
        }
    }

    private fun writePayloadLocked(
        jsonLine: String,
        metadata: DesktopMediaMetadata,
        nowMs: Long,
    ) {
        val writer = stdinWriter ?: return
        try {
            writer.write(jsonLine)
            writer.newLine()
            writer.flush()
            lastSentMetadata = metadata
            lastSentPosMs = metadata.positionMs.coerceAtLeast(0L)
            lastSentAtMs = nowMs
        } catch (e: IOException) {
            available.set(false)
            stdinWriter = null
            lastSentMetadata = null
            logger?.warn(TAG, "Failed to send metadata update to Windows SMTC bridge", e)
        }
    }

    private fun destroyProcess(proc: Process) {
        try {
            if (!proc.waitFor(300, TimeUnit.MILLISECONDS)) {
                proc.destroy()
                if (!proc.waitFor(300, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            proc.destroyForcibly()
        }
    }

    companion object {
        private const val TAG = "WindowsSmtc"
        const val PAUSED_POSITION_TOLERANCE_MS = 1_000L
        const val PLAYING_DRIFT_TOLERANCE_MS = 1_500L

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun shouldSkipUpdate(
            previous: DesktopMediaMetadata?,
            lastSentPosMs: Long,
            lastSentAtMs: Long,
            current: DesktopMediaMetadata,
            nowMs: Long,
        ): Boolean {
            if (previous == null) return false
            val curDur = current.durationMs.coerceAtLeast(0L)
            val prevDur = previous.durationMs.coerceAtLeast(0L)
            if (previous.trackId != current.trackId ||
                previous.title != current.title ||
                previous.artist != current.artist ||
                previous.album != current.album ||
                previous.coverUrl != current.coverUrl ||
                previous.coverLocalPath != current.coverLocalPath ||
                prevDur != curDur ||
                previous.isPlaying != current.isPlaying ||
                previous.canNext != current.canNext ||
                previous.canPrevious != current.canPrevious
            ) {
                return false
            }
            val curPos = current.positionMs.coerceAtLeast(0L)
            if (!current.isPlaying) {
                return abs(curPos - lastSentPosMs) < PAUSED_POSITION_TOLERANCE_MS
            }
            val elapsedMs = (nowMs - lastSentAtMs).coerceAtLeast(0L)
            val expectedPosMs = (lastSentPosMs + elapsedMs).let { projected ->
                if (curDur > 0L) projected.coerceAtMost(curDur) else projected
            }
            return abs(curPos - expectedPosMs) <= PLAYING_DRIFT_TOLERANCE_MS
        }

        fun toPayload(metadata: DesktopMediaMetadata): SmtcMetadataPayload = SmtcMetadataPayload(
            trackId = metadata.trackId,
            title = metadata.title,
            artist = metadata.artist,
            album = metadata.album,
            coverUrl = metadata.coverUrl,
            coverLocalPath = metadata.coverLocalPath,
            durationMs = metadata.durationMs.coerceAtLeast(0L),
            positionMs = metadata.positionMs.coerceAtLeast(0L),
            isPlaying = metadata.isPlaying,
            canNext = metadata.canNext,
            canPrevious = metadata.canPrevious,
        )

        fun encodeMetadataPayload(metadata: DesktopMediaMetadata): String =
            json.encodeToString(SmtcMetadataPayload.serializer(), toPayload(metadata))

        fun parseCommandName(raw: String): DesktopMediaCommand? =
            when (raw.trim().uppercase(Locale.ROOT)) {
                "PLAY" -> DesktopMediaCommand.PLAY
                "PAUSE" -> DesktopMediaCommand.PAUSE
                "PLAYPAUSE", "PLAY_PAUSE", "TOGGLE_PLAY_PAUSE" -> DesktopMediaCommand.TOGGLE_PLAY_PAUSE
                "NEXT" -> DesktopMediaCommand.NEXT
                "PREVIOUS", "PREV" -> DesktopMediaCommand.PREVIOUS
                "STOP" -> DesktopMediaCommand.STOP
                else -> null
            }

        fun parseEventLine(line: String): SmtcEvent? {
            val trimmed = line.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
            val raw = try {
                json.decodeFromString(RawSmtcEvent.serializer(), trimmed)
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            return when (raw.type.trim().lowercase(Locale.ROOT)) {
                "ready" -> SmtcEvent.Ready(
                    available = raw.available == true,
                    reason = raw.reason?.takeIf { it.isNotBlank() },
                )
                "command" -> {
                    val cmd = raw.command?.let(::parseCommandName) ?: return null
                    SmtcEvent.Command(cmd)
                }
                "seek" -> {
                    val posMs = raw.positionMs ?: return null
                    SmtcEvent.Seek(posMs.coerceAtLeast(0L))
                }
                else -> null
            }
        }

        fun encodePowerShellScript(script: String): String =
            Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))

        fun buildProcessCommand(): List<String> = listOf(
            "powershell.exe",
            "-NoLogo",
            "-NoProfile",
            "-NonInteractive",
            "-OutputFormat",
            "Text",
            "-EncodedCommand",
            encodePowerShellScript(SMTC_POWERSHELL_SCRIPT),
        )

        // WinRT invokes ButtonPressed on MTA threadpool threads where PowerShell scriptblocks lack a runspace,
        // so a tiny inline C# sink handles callbacks safely, trims Roslyn's ~70 MB compilation working set,
        // and emits JSON lines to stdout.
        internal val SMTC_POWERSHELL_SCRIPT = """
            ${'$'}ErrorActionPreference = 'Stop'
            ${'$'}ProgressPreference = 'SilentlyContinue'
            [Console]::InputEncoding = [System.Text.Encoding]::UTF8
            [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
            try {
                [void][Windows.Media.Playback.MediaPlayer, Windows.Media.Playback, ContentType=WindowsRuntime]
                [void][Windows.Media.SystemMediaTransportControls, Windows.Media, ContentType=WindowsRuntime]
                [void][Windows.Media.SystemMediaTransportControlsButtonPressedEventArgs, Windows.Media, ContentType=WindowsRuntime]
                [void][Windows.Media.PlaybackPositionChangeRequestedEventArgs, Windows.Media, ContentType=WindowsRuntime]
                [void][Windows.Media.MediaPlaybackType, Windows.Media, ContentType=WindowsRuntime]
                [void][Windows.Media.MediaPlaybackStatus, Windows.Media, ContentType=WindowsRuntime]
                [void][Windows.Media.SystemMediaTransportControlsTimelineProperties, Windows.Media, ContentType=WindowsRuntime]
                [void][Windows.Storage.Streams.RandomAccessStreamReference, Windows.Storage.Streams, ContentType=WindowsRuntime]
                [void][Windows.Foundation.TypedEventHandler`2, Windows.Foundation, ContentType=WindowsRuntime]
                ${'$'}cs = @"
            using System;
            using System.Diagnostics;
            using System.Runtime.InteropServices;
            public sealed class ReveraSmtcSink {
                private static readonly object OutLock = new object();
                [DllImport("kernel32.dll", SetLastError = true)]
                private static extern bool SetProcessWorkingSetSize(IntPtr proc, IntPtr min, IntPtr max);
                public static void TrimMemory() {
                    try {
                        GC.Collect();
                        GC.WaitForPendingFinalizers();
                        GC.Collect();
                        using (var proc = Process.GetCurrentProcess()) {
                            SetProcessWorkingSetSize(proc.Handle, (IntPtr)(-1), (IntPtr)(-1));
                        }
                    } catch { }
                }
                public static void Emit(string jsonLine) {
                    lock (OutLock) {
                        Console.Out.WriteLine(jsonLine);
                        Console.Out.Flush();
                    }
                }
                public void OnButton(object sender, object args) {
                    if (args == null) return;
                    var prop = args.GetType().GetProperty("Button");
                    if (prop == null) return;
                    var val = prop.GetValue(args, null);
                    if (val == null) return;
                    string raw = val.ToString();
                    string cmd = null;
                    if (raw == "Play") cmd = "PLAY";
                    else if (raw == "Pause") cmd = "PAUSE";
                    else if (raw == "Next") cmd = "NEXT";
                    else if (raw == "Previous") cmd = "PREVIOUS";
                    else if (raw == "Stop") cmd = "STOP";
                    if (cmd != null) Emit("{\"type\":\"command\",\"command\":\"" + cmd + "\"}");
                }
                public void OnSeek(object sender, object args) {
                    if (args == null) return;
                    var prop = args.GetType().GetProperty("RequestedPlaybackPosition");
                    if (prop == null) return;
                    var val = prop.GetValue(args, null);
                    if (val is TimeSpan) {
                        long ms = (long)((TimeSpan)val).TotalMilliseconds;
                        if (ms < 0) ms = 0;
                        Emit("{\"type\":\"seek\",\"positionMs\":" + ms + "}");
                    }
                }
            }
            "@
                Add-Type -TypeDefinition ${'$'}cs
                try { [ReveraSmtcSink]::TrimMemory() } catch { ${'$'}null = ${'$'}_ }
                ${'$'}sink = New-Object ReveraSmtcSink
                ${'$'}player = [Windows.Media.Playback.MediaPlayer]::new()
                ${'$'}player.CommandManager.IsEnabled = ${'$'}false
                ${'$'}smtc = ${'$'}player.SystemMediaTransportControls
                ${'$'}smtc.IsEnabled = ${'$'}true
                ${'$'}smtc.IsPlayEnabled = ${'$'}true
                ${'$'}smtc.IsPauseEnabled = ${'$'}true
                ${'$'}smtc.IsStopEnabled = ${'$'}true
                ${'$'}smtc.IsNextEnabled = ${'$'}true
                ${'$'}smtc.IsPreviousEnabled = ${'$'}true
                ${'$'}btnType = [Windows.Foundation.TypedEventHandler[Windows.Media.SystemMediaTransportControls, Windows.Media.SystemMediaTransportControlsButtonPressedEventArgs]]
                ${'$'}seekType = [Windows.Foundation.TypedEventHandler[Windows.Media.SystemMediaTransportControls, Windows.Media.PlaybackPositionChangeRequestedEventArgs]]
                ${'$'}btnToken = ${'$'}smtc.add_ButtonPressed([System.Delegate]::CreateDelegate(${'$'}btnType, ${'$'}sink, ${'$'}sink.GetType().GetMethod("OnButton")))
                ${'$'}seekToken = ${'$'}smtc.add_PlaybackPositionChangeRequested([System.Delegate]::CreateDelegate(${'$'}seekType, ${'$'}sink, ${'$'}sink.GetType().GetMethod("OnSeek")))
                try { [ReveraSmtcSink]::TrimMemory() } catch { ${'$'}null = ${'$'}_ }
                [ReveraSmtcSink]::Emit('{"type":"ready","available":true}')
                ${'$'}lastMetaKey = ${'$'}null
                ${'$'}lastCoverUrl = ''
                ${'$'}sep = [char]31
                while ((${'$'}line = [Console]::In.ReadLine()) -ne ${'$'}null) {
                    if ([string]::IsNullOrWhiteSpace(${'$'}line)) { continue }
                    try {
                        ${'$'}msg = ${'$'}line | ConvertFrom-Json
                        ${'$'}smtc.IsNextEnabled = [bool]${'$'}msg.canNext
                        ${'$'}smtc.IsPreviousEnabled = [bool]${'$'}msg.canPrevious
                        if ([bool]${'$'}msg.isPlaying) {
                            ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Playing
                        } elseif ([string]::IsNullOrEmpty([string]${'$'}msg.title) -and [string]::IsNullOrEmpty([string]${'$'}msg.trackId)) {
                            ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Stopped
                        } else {
                            ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Paused
                        }
                        ${'$'}titleStr = [string]${'$'}msg.title
                        ${'$'}artistStr = [string]${'$'}msg.artist
                        ${'$'}albumStr = [string]${'$'}msg.album
                        ${'$'}coverStr = if (${'$'}msg.coverUrl -and (${'$'}msg.coverUrl -match '^https?://')) { [string]${'$'}msg.coverUrl } else { '' }
                        ${'$'}metaKey = ${'$'}titleStr + ${'$'}sep + ${'$'}artistStr + ${'$'}sep + ${'$'}albumStr + ${'$'}sep + ${'$'}coverStr
                        if (${'$'}metaKey -ne ${'$'}lastMetaKey) {
                            ${'$'}updater = ${'$'}smtc.DisplayUpdater
                            ${'$'}updater.Type = [Windows.Media.MediaPlaybackType]::Music
                            ${'$'}updater.MusicProperties.Title = ${'$'}titleStr
                            ${'$'}updater.MusicProperties.Artist = ${'$'}artistStr
                            ${'$'}updater.MusicProperties.AlbumTitle = ${'$'}albumStr
                            if (${'$'}coverStr -ne ${'$'}lastCoverUrl) {
                                if (${'$'}coverStr.Length -gt 0) {
                                    try {
                                        ${'$'}updater.Thumbnail = [Windows.Storage.Streams.RandomAccessStreamReference]::CreateFromUri([System.Uri]::new(${'$'}coverStr))
                                    } catch { ${'$'}null = ${'$'}_ }
                                } else {
                                    ${'$'}updater.Thumbnail = ${'$'}null
                                }
                                ${'$'}lastCoverUrl = ${'$'}coverStr
                            }
                            ${'$'}updater.Update()
                            ${'$'}lastMetaKey = ${'$'}metaKey
                        }
                        if ([long]${'$'}msg.durationMs -gt 0) {
                            ${'$'}tl = [Windows.Media.SystemMediaTransportControlsTimelineProperties]::new()
                            ${'$'}tl.StartTime = [TimeSpan]::Zero
                            ${'$'}tl.MinSeekTime = [TimeSpan]::Zero
                            ${'$'}tl.EndTime = [TimeSpan]::FromMilliseconds([double]${'$'}msg.durationMs)
                            ${'$'}tl.MaxSeekTime = ${'$'}tl.EndTime
                            ${'$'}pos = [Math]::Max(0.0, [Math]::Min([double]${'$'}msg.positionMs, [double]${'$'}msg.durationMs))
                            ${'$'}tl.Position = [TimeSpan]::FromMilliseconds(${'$'}pos)
                            ${'$'}smtc.UpdateTimelineProperties(${'$'}tl)
                        }
                    } catch { ${'$'}null = ${'$'}_ }
                }
                ${'$'}smtc.remove_ButtonPressed(${'$'}btnToken)
                ${'$'}smtc.remove_PlaybackPositionChangeRequested(${'$'}seekToken)
                ${'$'}smtc.IsEnabled = ${'$'}false
                ${'$'}player.Dispose()
            } catch {
                ${'$'}reason = (${'$'}_.Exception.Message -replace '[\\"]', '')
                [Console]::Out.WriteLine('{"type":"ready","available":false,"reason":"' + ${'$'}reason + '"}')
                [Console]::Out.Flush()
            }
        """.trimIndent()
    }
}
