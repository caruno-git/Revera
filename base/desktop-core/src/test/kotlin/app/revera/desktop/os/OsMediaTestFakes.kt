/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopAudioTrack
import app.revera.desktop.contracts.DesktopDownloadItem
import app.revera.desktop.contracts.DesktopDownloadManager
import app.revera.desktop.contracts.DesktopMediaCommand
import app.revera.desktop.contracts.DesktopMediaMetadata
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.TimeUnit

internal class FakeMediaProcess : Process() {
    private val stdinLock = Any()
    private val stdinCapture = ByteArrayOutputStream()
    private val synchronizedStdin = object : OutputStream() {
        override fun write(b: Int) = synchronized(stdinLock) { stdinCapture.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) = synchronized(stdinLock) {
            stdinCapture.write(b, off, len)
        }
        override fun flush() = synchronized(stdinLock) { stdinCapture.flush() }
    }
    private val stdoutWriter = PipedOutputStream()
    private val stdoutStream = PipedInputStream(stdoutWriter)
    private val stderrStream = ByteArrayInputStream(ByteArray(0))

    @Volatile
    private var alive = true

    override fun getOutputStream(): OutputStream = synchronizedStdin
    override fun getInputStream(): InputStream = stdoutStream
    override fun getErrorStream(): InputStream = stderrStream
    override fun waitFor(): Int = 0
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive
    override fun exitValue(): Int = 0
    override fun destroy() {
        alive = false
        closeStreams()
    }
    override fun destroyForcibly(): Process {
        destroy()
        return this
    }
    override fun isAlive(): Boolean = alive

    fun emitStdout(line: String) {
        stdoutWriter.write("$line\n".toByteArray(Charsets.UTF_8))
        stdoutWriter.flush()
    }

    fun writtenLines(): List<String> = synchronized(stdinLock) {
        stdinCapture.toString(Charsets.UTF_8.name())
            .lineSequence()
            .filter { it.isNotBlank() }
            .toList()
    }

    fun closeStreams() {
        runCatching { stdoutWriter.close() }
        runCatching { stdoutStream.close() }
    }
}

internal class FakeMediaController : OsMediaController {
    private val commandsFlow = MutableSharedFlow<DesktopMediaCommand>(extraBufferCapacity = 16)
    private val seekCommandsFlow = MutableSharedFlow<Long>(extraBufferCapacity = 16)

    var started = false
    var closed = false
    var lastMetadata: DesktopMediaMetadata? = null

    override val supported: Boolean
        get() = !closed

    override val commands: SharedFlow<DesktopMediaCommand> = commandsFlow.asSharedFlow()
    override val seekCommands: SharedFlow<Long> = seekCommandsFlow.asSharedFlow()

    override fun start() {
        started = true
    }

    override fun updateMetadata(metadata: DesktopMediaMetadata) {
        lastMetadata = metadata
    }

    override fun close() {
        closed = true
    }

    fun emitCommand(command: DesktopMediaCommand) {
        commandsFlow.tryEmit(command)
    }

    fun emitSeek(positionMs: Long) {
        seekCommandsFlow.tryEmit(positionMs)
    }
}

internal class FakeSingleDownloadManager(
    private val item: DesktopDownloadItem,
) : DesktopDownloadManager {
    override val items: StateFlow<List<DesktopDownloadItem>> = MutableStateFlow(listOf(item))
    override suspend fun enqueue(track: DesktopAudioTrack, preferredSourceId: String?) = error("unused")
    override suspend fun retry(trackId: String, alternateSourceId: String?) = Unit
    override suspend fun retryAllFailed(): Int = 0
    override suspend fun cancel(trackId: String) = Unit
    override suspend fun remove(trackId: String, deleteFile: Boolean) = Unit
    override fun close() = Unit
    override fun downloadedTrack(trackId: String): DesktopDownloadItem? =
        item.takeIf { it.trackId == trackId }
}

internal suspend fun FakeMediaProcess.awaitMprisPayload(
    timeoutMs: Long = 3_000L,
    predicate: (MprisMetadataPayload) -> Boolean,
): MprisMetadataPayload? {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        val match = writtenLines()
            .map { Json.decodeFromString(MprisMetadataPayload.serializer(), it) }
            .lastOrNull(predicate)
        if (match != null) return match
        delay(15L)
    }
    return null
}

internal suspend fun FakeMediaProcess.awaitSmtcPayload(
    timeoutMs: Long = 3_000L,
    predicate: (SmtcMetadataPayload) -> Boolean,
): SmtcMetadataPayload? {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        val match = writtenLines()
            .map { Json.decodeFromString(SmtcMetadataPayload.serializer(), it) }
            .lastOrNull(predicate)
        if (match != null) return match
        delay(15L)
    }
    return null
}

internal object PythonMprisScriptTestHarness {
    fun findPython3Executable(): String? {
        for (candidate in listOf("python3", "python")) {
            val ok = runCatching {
                val proc = ProcessBuilder(candidate, "-c", "import sys; sys.exit(0 if sys.version_info[0] == 3 else 1)")
                    .redirectErrorStream(true)
                    .start()
                proc.waitFor(5, TimeUnit.SECONDS) && proc.exitValue() == 0
            }.getOrDefault(false)
            if (ok) return candidate
        }
        return null
    }

    fun verifySyntaxAndRuntimeBehavior(pythonExe: String, tempDir: File, scriptSource: String): String {
        val scriptFile = File(tempDir, "mpris_bridge.py")
        scriptFile.writeText(scriptSource, Charsets.UTF_8)

        val compileProc = ProcessBuilder(pythonExe, "-m", "py_compile", scriptFile.absolutePath)
            .redirectErrorStream(true)
            .start()
        val compileOut = compileProc.inputStream.bufferedReader(Charsets.UTF_8).readText()
        if (!compileProc.waitFor(10, TimeUnit.SECONDS) || compileProc.exitValue() != 0) {
            return "py_compile failed (exit=${compileProc.exitValue()}): $compileOut"
        }

        val runnerFile = File(tempDir, "mpris_harness.py")
        runnerFile.writeText(MOCK_HARNESS_SCRIPT, Charsets.UTF_8)
        val runProc = ProcessBuilder(pythonExe, runnerFile.absolutePath, scriptFile.absolutePath)
            .redirectErrorStream(true)
            .start()
        val runOut = runProc.inputStream.bufferedReader(Charsets.UTF_8).readText()
        if (!runProc.waitFor(15, TimeUnit.SECONDS) || runProc.exitValue() != 0) {
            return "harness failed (exit=${runProc.exitValue()}): $runOut"
        }
        return ""
    }

    private val MOCK_HARNESS_SCRIPT = """
import io
import json
import sys
import types
import xml.etree.ElementTree as ET

script_path = sys.argv[1]
source = open(script_path, "r", encoding="utf-8").read()

class FakeVariant:
    def __init__(self, fmt, value):
        self.fmt = fmt
        self.value = value
    def unpack(self):
        return self.value

class FakeNodeInfo:
    def __init__(self, xml_text):
        root = ET.fromstring(xml_text)
        self.interfaces = [el.attrib["name"] for el in root.findall("interface")]
        player_el = next(el for el in root.findall("interface") if el.attrib["name"] == "org.mpris.MediaPlayer2.Player")
        assert any(s.attrib["name"] == "Seeked" for s in player_el.findall("signal")), "Seeked signal missing in XML"
    @classmethod
    def new_for_xml(cls, xml_text):
        return cls(xml_text)

class FakeConn:
    def __init__(self):
        self.registered = {}
        self.signals = []
    def register_object(self, path, iface, on_method, get_prop, set_prop):
        self.registered[iface] = (on_method, get_prop, set_prop)
        return len(self.registered)
    def emit_signal(self, dest, path, iface, name, params):
        self.signals.append((path, iface, name, params.fmt, params.value))

class FakeMainLoop:
    def run(self):
        pass
    def quit(self):
        pass

owned_callbacks = {}
def fake_bus_own_name(bus_type, name, flags, on_bus, on_name, on_lost):
    owned_callbacks["bus"] = (name, on_bus, on_name, on_lost)

fake_time = [100.0]

gi_mod = types.ModuleType("gi")
repo_mod = types.ModuleType("gi.repository")
gio_mod = types.ModuleType("gi.repository.Gio")
glib_mod = types.ModuleType("gi.repository.GLib")
gio_mod.DBusNodeInfo = FakeNodeInfo
gio_mod.BusType = types.SimpleNamespace(SESSION=1)
gio_mod.BusNameOwnerFlags = types.SimpleNamespace(NONE=0)
gio_mod.bus_own_name = fake_bus_own_name
glib_mod.Variant = FakeVariant
glib_mod.MainLoop = FakeMainLoop
glib_mod.idle_add = lambda fn, *args: None
repo_mod.Gio = gio_mod
repo_mod.GLib = glib_mod
gi_mod.repository = repo_mod

sys.modules["gi"] = gi_mod
sys.modules["gi.repository"] = repo_mod
sys.modules["gi.repository.Gio"] = gio_mod
sys.modules["gi.repository.GLib"] = glib_mod

captured_stdout = io.StringIO()
orig_stdout, orig_stdin = sys.stdout, sys.stdin
sys.stdout = captured_stdout
sys.stdin = io.StringIO("")
ns = {}
try:
    exec(compile(source, script_path, "exec"), ns)
    ns["time"].monotonic = lambda: fake_time[0]
    conn = FakeConn()
    name, on_bus, on_name, on_lost = owned_callbacks["bus"]
    on_bus(conn, name)
    on_name(conn, name)

    apply_update = ns["apply_update"]
    get_prop = ns["get_prop"]
    on_method = ns["on_method"]

    base = {
        "playbackStatus": "Playing",
        "trackObjectPath": "/org/mpris/MediaPlayer2/Track/t1",
        "title": "Enter Sandman",
        "artists": ["Metallica"],
        "album": "Metallica",
        "artUrl": "https://cdn.example/cover.jpg",
        "lengthUs": 331_000_000,
        "positionUs": 10_000_000,
        "canGoNext": True,
        "canGoPrevious": True,
    }
    apply_update(base)
    assert len(conn.signals) == 1
    _, iface, sig_name, sig_fmt, sig_val = conn.signals[0]
    assert iface == "org.freedesktop.DBus.Properties" and sig_name == "PropertiesChanged" and sig_fmt == "(sa{sv}as)"
    changed = sig_val[1]
    assert set(changed.keys()) == {"PlaybackStatus", "Metadata", "CanGoNext", "CanGoPrevious"}
    meta_dict = changed["Metadata"].value
    assert meta_dict["mpris:trackid"].fmt == "o"
    assert meta_dict["mpris:length"].fmt == "x" and meta_dict["mpris:length"].value == 331_000_000
    assert meta_dict["mpris:artUrl"].fmt == "s" and meta_dict["mpris:artUrl"].value == "https://cdn.example/cover.jpg"
    assert meta_dict["xesam:title"].fmt == "s"
    assert meta_dict["xesam:artist"].fmt == "as" and meta_dict["xesam:artist"].value == ["Metallica"]
    assert meta_dict["xesam:album"].fmt == "s"

    # Steady 200ms position ticks must NOT emit PropertiesChanged or Seeked.
    conn.signals.clear()
    for step in range(1, 6):
        fake_time[0] += 0.2
        tick = dict(base)
        tick["positionUs"] = base["positionUs"] + step * 200_000
        apply_update(tick)
    assert conn.signals == [], f"Expected zero signals on steady ticks, got {conn.signals}"

    # Position interpolates while Playing.
    fake_time[0] += 2.5
    pos_var = get_prop(conn, None, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", "Position")
    assert pos_var.fmt == "x" and pos_var.value == 13_500_000, f"Unexpected interpolated position: {pos_var.value}"

    # Large jump emits Seeked without Metadata PropertiesChanged.
    conn.signals.clear()
    seek_update = dict(base)
    seek_update["positionUs"] = 90_000_000
    apply_update(seek_update)
    assert len(conn.signals) == 1
    assert conn.signals[0][2] == "Seeked" and conn.signals[0][3] == "(x)" and conn.signals[0][4] == (90_000_000,)

    # Pausing emits ONLY PlaybackStatus (not Metadata) and freezes Position.
    conn.signals.clear()
    paused = dict(seek_update)
    paused["playbackStatus"] = "Paused"
    apply_update(paused)
    assert len(conn.signals) == 1 and set(conn.signals[0][4][1].keys()) == {"PlaybackStatus"}
    fake_time[0] += 5.0
    paused_pos = get_prop(conn, None, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", "Position")
    assert paused_pos.value == 90_000_000

    # Updating artUrl to local file:/// emits ONLY Metadata once.
    conn.signals.clear()
    with_file_art = dict(paused)
    with_file_art["artUrl"] = "file:///tmp/revera/cover.jpg"
    apply_update(with_file_art)
    assert len(conn.signals) == 1 and set(conn.signals[0][4][1].keys()) == {"Metadata"}
    assert conn.signals[0][4][1]["Metadata"].value["mpris:artUrl"].value == "file:///tmp/revera/cover.jpg"

    # Switching to a track without artUrl removes mpris:artUrl cleanly.
    conn.signals.clear()
    no_art = dict(with_file_art)
    no_art["trackObjectPath"] = "/org/mpris/MediaPlayer2/Track/t2"
    no_art["title"] = "Fairytale"
    no_art["artUrl"] = None
    no_art["positionUs"] = 0
    apply_update(no_art)
    assert len(conn.signals) == 1 and "Metadata" in conn.signals[0][4][1]
    assert "mpris:artUrl" not in conn.signals[0][4][1]["Metadata"].value

    # SetPosition rejects mismatched TrackId and accepts matching TrackId.
    inv = types.SimpleNamespace(return_value=lambda v: None)
    before_out = captured_stdout.getvalue()
    on_method(conn, None, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", "SetPosition", FakeVariant("(ox)", ("/org/mpris/MediaPlayer2/Track/wrong", 12_000_000)), inv)
    assert captured_stdout.getvalue() == before_out
    on_method(conn, None, "/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player", "SetPosition", FakeVariant("(ox)", ("/org/mpris/MediaPlayer2/Track/t2", 12_000_000)), inv)
    new_lines = [l for l in captured_stdout.getvalue()[len(before_out):].splitlines() if l.strip()]
    assert json.loads(new_lines[-1]) == {"type": "seek", "positionMs": 12000}
finally:
    sys.stdout = orig_stdout
    sys.stdin = orig_stdin
""".trimIndent()
}
