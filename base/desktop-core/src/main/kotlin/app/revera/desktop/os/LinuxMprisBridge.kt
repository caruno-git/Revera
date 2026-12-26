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
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class MprisMetadataPayload(
    val playbackStatus: String,
    val trackObjectPath: String,
    val title: String,
    val artists: List<String>,
    val album: String,
    val artUrl: String? = null,
    val lengthUs: Long = 0L,
    val positionUs: Long = 0L,
    val canGoNext: Boolean = true,
    val canGoPrevious: Boolean = true,
)

sealed interface MprisEvent {
    data class Ready(val available: Boolean, val reason: String? = null) : MprisEvent
    data class Command(val command: DesktopMediaCommand) : MprisEvent
    data class Seek(val positionMs: Long) : MprisEvent
}

@Serializable
private data class RawMprisEvent(
    val type: String = "",
    val command: String? = null,
    val positionMs: Long? = null,
    val available: Boolean? = null,
    val reason: String? = null,
)

class LinuxMprisBridge(
    private val logger: DesktopLogger? = null,
    private val env: (String) -> String? = System::getenv,
    private val processStarter: () -> Process = {
        ProcessBuilder(buildPythonBridgeCommand())
            .redirectErrorStream(false)
            .start()
    },
) : OsMediaController {

    private val lock = Any()
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val available = AtomicBoolean(hasSessionBus(env))
    private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 32)
    private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)

    private var process: Process? = null
    private var stdinWriter: BufferedWriter? = null
    private var readerThread: Thread? = null
    private var stderrThread: Thread? = null
    private var lastMetadata: DesktopMediaMetadata? = null

    override val supported: Boolean
        get() = !closed.get() && available.get()

    override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
    override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

    override fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        if (!hasSessionBus(env)) {
            available.set(false)
            logger?.info(TAG, "D-Bus session bus not detected; Linux MPRIS2 disabled")
            return
        }

        val proc = try {
            processStarter()
        } catch (e: IOException) {
            available.set(false)
            logger?.warn(TAG, "Unable to start Linux MPRIS2 helper process", e)
            return
        } catch (e: SecurityException) {
            available.set(false)
            logger?.warn(TAG, "Security policy prevented starting Linux MPRIS2 helper", e)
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

        val outReader = Thread({ readStdoutLoop(proc) }, "revera-mpris-stdout").apply {
            isDaemon = true
            start()
        }
        val errReader = Thread({ drainStderrLoop(proc) }, "revera-mpris-stderr").apply {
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
        val payload = encodeMetadataPayload(metadata)
        synchronized(lock) {
            lastMetadata = metadata
            if (!available.get()) return
            writePayloadLocked(payload)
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
        }

        try {
            writerToClose?.close()
        } catch (_: IOException) {
            logger?.debug(TAG, "MPRIS stdin already closed during shutdown")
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
                logger?.debug(TAG, "Linux MPRIS2 stdout closed: ${e.message}")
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
                    if (line.isNotBlank()) {
                        logger?.debug(TAG, "MPRIS stderr: $line")
                    }
                }
            }
        } catch (_: IOException) {
            return
        }
    }

    private fun handleEvent(event: MprisEvent) {
        when (event) {
            is MprisEvent.Ready -> {
                available.set(event.available)
                if (event.available) {
                    logger?.info(TAG, "Linux MPRIS2 service published at $BUS_NAME")
                    synchronized(lock) {
                        lastMetadata?.let { writePayloadLocked(encodeMetadataPayload(it)) }
                    }
                } else {
                    logger?.warn(TAG, "Linux MPRIS2 unavailable: ${event.reason ?: "D-Bus bindings missing"}")
                }
            }
            is MprisEvent.Command -> {
                commandsFlow.tryEmit(event.command)
            }
            is MprisEvent.Seek -> {
                seekCommandsFlow.tryEmit(event.positionMs)
            }
        }
    }

    private fun writePayloadLocked(jsonLine: String) {
        val writer = stdinWriter ?: return
        try {
            writer.write(jsonLine)
            writer.newLine()
            writer.flush()
        } catch (e: IOException) {
            available.set(false)
            stdinWriter = null
            logger?.warn(TAG, "Failed to write metadata update to Linux MPRIS2 helper", e)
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
        const val BUS_NAME = "org.mpris.MediaPlayer2.revera"
        const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
        private const val TRACK_PATH_PREFIX = "/org/mpris/MediaPlayer2/Track/"
        private const val TAG = "LinuxMpris"

        private val nonDbusSegmentChars = Regex("[^A-Za-z0-9_]")

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun hasSessionBus(env: (String) -> String? = System::getenv): Boolean {
            val directAddress = env("DBUS_SESSION_BUS_ADDRESS")?.trim().orEmpty()
            if (directAddress.isNotEmpty()) return true
            val runtimeDir = env("XDG_RUNTIME_DIR")?.trim().orEmpty()
            return runtimeDir.isNotEmpty() && File(runtimeDir, "bus").exists()
        }

        fun buildTrackObjectPath(trackId: String): String {
            val cleaned = nonDbusSegmentChars.replace(trackId.trim(), "_")
                .trim('_')
                .take(96)
            return TRACK_PATH_PREFIX + cleaned.ifEmpty { "current" }
        }

        fun resolveArtUrl(coverLocalPath: String?, coverUrl: String?): String? {
            val local = coverLocalPath?.trim()?.takeIf { it.isNotEmpty() }
            if (local != null) {
                return if (local.startsWith("file://", ignoreCase = true)) {
                    local
                } else {
                    File(local).toURI().toASCIIString()
                }
            }
            return coverUrl?.trim()?.takeIf { it.isNotEmpty() }
        }

        fun toMprisPayload(metadata: DesktopMediaMetadata): MprisMetadataPayload {
            val playbackStatus = when {
                metadata.isPlaying -> "Playing"
                metadata.trackId.isBlank() && metadata.title.isBlank() -> "Stopped"
                else -> "Paused"
            }
            val artists = metadata.artist
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf(metadata.artist.trim()).filter { it.isNotEmpty() } }

            return MprisMetadataPayload(
                playbackStatus = playbackStatus,
                trackObjectPath = buildTrackObjectPath(metadata.trackId),
                title = metadata.title,
                artists = artists,
                album = metadata.album,
                artUrl = resolveArtUrl(metadata.coverLocalPath, metadata.coverUrl),
                lengthUs = metadata.durationMs.coerceAtLeast(0L) * 1_000L,
                positionUs = metadata.positionMs.coerceAtLeast(0L) * 1_000L,
                canGoNext = metadata.canNext,
                canGoPrevious = metadata.canPrevious,
            )
        }

        fun encodeMetadataPayload(metadata: DesktopMediaMetadata): String =
            json.encodeToString(MprisMetadataPayload.serializer(), toMprisPayload(metadata))

        fun parseCommandName(name: String): DesktopMediaCommand? =
            when (name.trim().uppercase(Locale.ROOT)) {
                "PLAY" -> DesktopMediaCommand.PLAY
                "PAUSE" -> DesktopMediaCommand.PAUSE
                "PLAYPAUSE", "PLAY_PAUSE", "TOGGLE_PLAY_PAUSE" -> DesktopMediaCommand.TOGGLE_PLAY_PAUSE
                "NEXT" -> DesktopMediaCommand.NEXT
                "PREVIOUS", "PREV" -> DesktopMediaCommand.PREVIOUS
                "STOP" -> DesktopMediaCommand.STOP
                "RAISE", "SHOW_WINDOW" -> DesktopMediaCommand.SHOW_WINDOW
                "QUIT" -> DesktopMediaCommand.QUIT
                else -> null
            }

        fun parseEventLine(line: String): MprisEvent? {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return null
            if (!trimmed.startsWith("{")) {
                val direct = parseCommandName(trimmed) ?: return null
                return MprisEvent.Command(direct)
            }
            if (!trimmed.endsWith("}")) return null
            val raw = try {
                json.decodeFromString(RawMprisEvent.serializer(), trimmed)
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            return when (raw.type.trim().lowercase(Locale.ROOT)) {
                "ready" -> MprisEvent.Ready(
                    available = raw.available == true,
                    reason = raw.reason?.takeIf { it.isNotBlank() },
                )
                "command" -> {
                    val cmd = raw.command?.let(::parseCommandName) ?: return null
                    MprisEvent.Command(cmd)
                }
                "seek" -> {
                    val posMs = raw.positionMs ?: return null
                    MprisEvent.Seek(posMs.coerceAtLeast(0L))
                }
                else -> null
            }
        }

        fun buildPythonBridgeCommand(): List<String> = listOf(
            "python3",
            "-u",
            "-c",
            PYTHON_MPRIS_SCRIPT,
        )

        // Publishes org.mpris.MediaPlayer2.revera on the D-Bus session bus using python3-gi.
        internal val PYTHON_MPRIS_SCRIPT = """
            import json
            import sys
            import threading

            def emit(payload):
                sys.stdout.write(json.dumps(payload) + "\n")
                sys.stdout.flush()

            try:
                from gi.repository import Gio, GLib
            except Exception as exc:
                emit({"type": "ready", "available": False, "reason": str(exc)})
                sys.exit(0)

            XML = '''<node>
              <interface name="org.mpris.MediaPlayer2">
                <method name="Raise"/>
                <method name="Quit"/>
                <property name="CanQuit" type="b" access="read"/>
                <property name="CanRaise" type="b" access="read"/>
                <property name="HasTrackList" type="b" access="read"/>
                <property name="Identity" type="s" access="read"/>
                <property name="DesktopEntry" type="s" access="read"/>
                <property name="SupportedUriSchemes" type="as" access="read"/>
                <property name="SupportedMimeTypes" type="as" access="read"/>
              </interface>
              <interface name="org.mpris.MediaPlayer2.Player">
                <method name="Next"/>
                <method name="Previous"/>
                <method name="Pause"/>
                <method name="PlayPause"/>
                <method name="Stop"/>
                <method name="Play"/>
                <method name="Seek"><arg direction="in" name="Offset" type="x"/></method>
                <method name="SetPosition">
                  <arg direction="in" name="TrackId" type="o"/>
                  <arg direction="in" name="Position" type="x"/>
                </method>
                <property name="PlaybackStatus" type="s" access="read"/>
                <property name="Rate" type="d" access="readwrite"/>
                <property name="Metadata" type="a{sv}" access="read"/>
                <property name="Volume" type="d" access="readwrite"/>
                <property name="Position" type="x" access="read"/>
                <property name="MinimumRate" type="d" access="read"/>
                <property name="MaximumRate" type="d" access="read"/>
                <property name="CanGoNext" type="b" access="read"/>
                <property name="CanGoPrevious" type="b" access="read"/>
                <property name="CanPlay" type="b" access="read"/>
                <property name="CanPause" type="b" access="read"/>
                <property name="CanSeek" type="b" access="read"/>
                <property name="CanControl" type="b" access="read"/>
              </interface>
            </node>'''

            state = {
                "playbackStatus": "Stopped",
                "trackObjectPath": "/org/mpris/MediaPlayer2/Track/current",
                "title": "",
                "artists": [],
                "album": "",
                "artUrl": None,
                "lengthUs": 0,
                "positionUs": 0,
                "canGoNext": True,
                "canGoPrevious": True,
            }
            bus_ref = {"conn": None}
            loop = GLib.MainLoop()

            def build_metadata_dict():
                meta = {
                    "mpris:trackid": GLib.Variant("o", state["trackObjectPath"]),
                    "mpris:length": GLib.Variant("x", int(state["lengthUs"])),
                    "xesam:title": GLib.Variant("s", str(state["title"])),
                    "xesam:artist": GLib.Variant("as", [str(a) for a in state["artists"]]),
                    "xesam:album": GLib.Variant("s", str(state["album"])),
                }
                if state["artUrl"]:
                    meta["mpris:artUrl"] = GLib.Variant("s", str(state["artUrl"]))
                return meta

            def get_prop(conn, sender, path, iface, prop):
                if iface == "org.mpris.MediaPlayer2":
                    root = {
                        "CanQuit": GLib.Variant("b", True),
                        "CanRaise": GLib.Variant("b", True),
                        "HasTrackList": GLib.Variant("b", False),
                        "Identity": GLib.Variant("s", "Revera"),
                        "DesktopEntry": GLib.Variant("s", "revera"),
                        "SupportedUriSchemes": GLib.Variant("as", []),
                        "SupportedMimeTypes": GLib.Variant("as", []),
                    }
                    return root.get(prop)
                if iface == "org.mpris.MediaPlayer2.Player":
                    player = {
                        "PlaybackStatus": GLib.Variant("s", state["playbackStatus"]),
                        "Rate": GLib.Variant("d", 1.0),
                        "Metadata": GLib.Variant("a{sv}", build_metadata_dict()),
                        "Volume": GLib.Variant("d", 1.0),
                        "Position": GLib.Variant("x", int(state["positionUs"])),
                        "MinimumRate": GLib.Variant("d", 1.0),
                        "MaximumRate": GLib.Variant("d", 1.0),
                        "CanGoNext": GLib.Variant("b", bool(state["canGoNext"])),
                        "CanGoPrevious": GLib.Variant("b", bool(state["canGoPrevious"])),
                        "CanPlay": GLib.Variant("b", True),
                        "CanPause": GLib.Variant("b", True),
                        "CanSeek": GLib.Variant("b", True),
                        "CanControl": GLib.Variant("b", True),
                    }
                    return player.get(prop)
                return None

            def on_method(conn, sender, path, iface, method, params, invocation):
                if method == "Seek":
                    offset_us = params.unpack()[0]
                    target_ms = max(0, int((state["positionUs"] + offset_us) // 1000))
                    emit({"type": "seek", "positionMs": target_ms})
                elif method == "SetPosition":
                    _, pos_us = params.unpack()
                    emit({"type": "seek", "positionMs": max(0, int(pos_us // 1000))})
                else:
                    emit({"type": "command", "command": method})
                invocation.return_value(None)

            def apply_update(data):
                state.update(data)
                conn = bus_ref["conn"]
                if conn is not None:
                    changed = {
                        "PlaybackStatus": GLib.Variant("s", state["playbackStatus"]),
                        "Metadata": GLib.Variant("a{sv}", build_metadata_dict()),
                        "CanGoNext": GLib.Variant("b", bool(state["canGoNext"])),
                        "CanGoPrevious": GLib.Variant("b", bool(state["canGoPrevious"])),
                    }
                    conn.emit_signal(
                        None,
                        "$OBJECT_PATH",
                        "org.freedesktop.DBus.Properties",
                        "PropertiesChanged",
                        GLib.Variant("(sa{sv}as)", ("org.mpris.MediaPlayer2.Player", changed, [])),
                    )
                return False

            def stdin_reader():
                for raw in sys.stdin:
                    line = raw.strip()
                    if not line:
                        continue
                    try:
                        parsed = json.loads(line)
                        GLib.idle_add(apply_update, parsed)
                    except Exception:
                        pass
                GLib.idle_add(loop.quit)

            def on_bus_acquired(conn, name):
                bus_ref["conn"] = conn
                node = Gio.DBusNodeInfo.new_for_xml(XML)
                for iface_info in node.interfaces:
                    conn.register_object("$OBJECT_PATH", iface_info, on_method, get_prop, None)

            def on_name_acquired(conn, name):
                emit({"type": "ready", "available": True})

            def on_name_lost(conn, name):
                if bus_ref["conn"] is None:
                    emit({"type": "ready", "available": False, "reason": "Unable to acquire D-Bus name"})
                loop.quit()

            Gio.bus_own_name(
                Gio.BusType.SESSION,
                "$BUS_NAME",
                Gio.BusNameOwnerFlags.NONE,
                on_bus_acquired,
                on_name_acquired,
                on_name_lost,
            )
            threading.Thread(target=stdin_reader, daemon=True).start()
            loop.run()
        """.trimIndent()
    }
}
