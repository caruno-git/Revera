/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

// Publishes org.mpris.MediaPlayer2.revera on the Linux D-Bus session bus using python3-gi.
// Deduplicates PropertiesChanged so steady position updates never spam Metadata signals,
// interpolates Position smoothly while Playing, and emits Seeked on large position jumps.
internal fun buildLinuxMprisPythonScript(busName: String, objectPath: String): String = """
import json
import sys
import threading
import time

out_lock = threading.Lock()

def emit(payload):
    with out_lock:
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
    <signal name="Seeked"><arg name="Position" type="x"/></signal>
    <property name="PlaybackStatus" type="s" access="read"/>
    <property name="Rate" type="d" access="readwrite"/>
    <property name="Metadata" type="a{sv}" access="read"/>
    <property name="Volume" type="d" access="readwrite"/>
    <property name="Position" type="x" access="read">
      <annotation name="org.freedesktop.DBus.Property.EmitsChangedSignal" value="false"/>
    </property>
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

DEFAULT_TRACK_PATH = "/org/mpris/MediaPlayer2/Track/current"

state = {
    "playbackStatus": "Stopped",
    "trackObjectPath": DEFAULT_TRACK_PATH,
    "title": "",
    "artists": [],
    "album": "",
    "artUrl": None,
    "lengthUs": 0,
    "positionUs": 0,
    "canGoNext": True,
    "canGoPrevious": True,
}
pos_anchor = {"mono": time.monotonic()}
emitted = {
    "initialized": False,
    "status": None,
    "meta": None,
    "canGoNext": None,
    "canGoPrevious": None,
}
bus_ref = {"conn": None, "acquired": False}
loop = GLib.MainLoop()

def is_empty_stopped():
    return (
        state["playbackStatus"] == "Stopped"
        and not state["title"]
        and not state["artists"]
        and not state["album"]
        and not state["artUrl"]
    )

def current_position_us():
    base = max(0, int(state["positionUs"]))
    if state["playbackStatus"] != "Playing":
        return base
    elapsed_us = int(max(0.0, time.monotonic() - pos_anchor["mono"]) * 1_000_000)
    pos = base + elapsed_us
    length_us = int(state["lengthUs"])
    if length_us > 0:
        pos = min(pos, length_us)
    return pos

def build_metadata_dict():
    if is_empty_stopped():
        return {}
    meta = {
        "mpris:trackid": GLib.Variant("o", state["trackObjectPath"]),
        "xesam:title": GLib.Variant("s", str(state["title"])),
        "xesam:artist": GLib.Variant("as", [str(a) for a in state["artists"]]),
        "xesam:album": GLib.Variant("s", str(state["album"])),
    }
    length_us = int(state["lengthUs"])
    if length_us > 0:
        meta["mpris:length"] = GLib.Variant("x", length_us)
    art_url = state["artUrl"]
    if art_url:
        meta["mpris:artUrl"] = GLib.Variant("s", str(art_url))
    return meta

def current_meta_key():
    return (
        is_empty_stopped(),
        state["trackObjectPath"],
        state["title"],
        tuple(state["artists"]),
        state["album"],
        state["artUrl"],
        int(state["lengthUs"]),
    )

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
            "Position": GLib.Variant("x", int(current_position_us())),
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
    try:
        if method == "Seek":
            offset_us = int(params.unpack()[0])
            target_ms = max(0, int((current_position_us() + offset_us) // 1000))
            emit({"type": "seek", "positionMs": target_ms})
        elif method == "SetPosition":
            track_id, pos_us = params.unpack()
            if not track_id or track_id == state["trackObjectPath"]:
                emit({"type": "seek", "positionMs": max(0, int(int(pos_us) // 1000))})
        else:
            emit({"type": "command", "command": method})
    except Exception:
        pass
    invocation.return_value(None)

def apply_update(data):
    if not isinstance(data, dict):
        return False
    prev_track = state["trackObjectPath"]
    prev_status = state["playbackStatus"]
    expected_pos_us = current_position_us()

    state["playbackStatus"] = str(data.get("playbackStatus") or "Stopped")
    raw_path = data.get("trackObjectPath")
    state["trackObjectPath"] = str(raw_path) if isinstance(raw_path, str) and raw_path.startswith("/") else DEFAULT_TRACK_PATH
    state["title"] = str(data.get("title") or "")
    raw_artists = data.get("artists")
    state["artists"] = [str(a) for a in raw_artists] if isinstance(raw_artists, list) else []
    state["album"] = str(data.get("album") or "")
    raw_art = data.get("artUrl")
    state["artUrl"] = raw_art.strip() if isinstance(raw_art, str) and raw_art.strip() else None
    state["lengthUs"] = max(0, int(data.get("lengthUs") or 0))
    new_pos_us = max(0, int(data.get("positionUs") or 0))
    state["positionUs"] = new_pos_us
    state["canGoNext"] = bool(data.get("canGoNext", True))
    state["canGoPrevious"] = bool(data.get("canGoPrevious", True))
    pos_anchor["mono"] = time.monotonic()

    conn = bus_ref["conn"]
    if conn is None:
        return False

    meta_key = current_meta_key()
    changed = {}
    if not emitted["initialized"] or state["playbackStatus"] != emitted["status"]:
        changed["PlaybackStatus"] = GLib.Variant("s", state["playbackStatus"])
    if not emitted["initialized"] or meta_key != emitted["meta"]:
        changed["Metadata"] = GLib.Variant("a{sv}", build_metadata_dict())
    if not emitted["initialized"] or state["canGoNext"] != emitted["canGoNext"]:
        changed["CanGoNext"] = GLib.Variant("b", state["canGoNext"])
    if not emitted["initialized"] or state["canGoPrevious"] != emitted["canGoPrevious"]:
        changed["CanGoPrevious"] = GLib.Variant("b", state["canGoPrevious"])

    if changed:
        conn.emit_signal(
            None,
            "$objectPath",
            "org.freedesktop.DBus.Properties",
            "PropertiesChanged",
            GLib.Variant("(sa{sv}as)", ("org.mpris.MediaPlayer2.Player", changed, [])),
        )

    if emitted["initialized"] and state["trackObjectPath"] == prev_track:
        threshold_us = 1_500_000 if prev_status == "Playing" else 1_000_000
        if abs(new_pos_us - expected_pos_us) >= threshold_us:
            conn.emit_signal(
                None,
                "$objectPath",
                "org.mpris.MediaPlayer2.Player",
                "Seeked",
                GLib.Variant("(x)", (new_pos_us,)),
            )

    emitted["initialized"] = True
    emitted["status"] = state["playbackStatus"]
    emitted["meta"] = meta_key
    emitted["canGoNext"] = state["canGoNext"]
    emitted["canGoPrevious"] = state["canGoPrevious"]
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
        conn.register_object("$objectPath", iface_info, on_method, get_prop, None)

def on_name_acquired(conn, name):
    bus_ref["acquired"] = True
    emit({"type": "ready", "available": True})

def on_name_lost(conn, name):
    if not bus_ref["acquired"]:
        emit({"type": "ready", "available": False, "reason": "Unable to acquire D-Bus name"})
    loop.quit()

Gio.bus_own_name(
    Gio.BusType.SESSION,
    "$busName",
    Gio.BusNameOwnerFlags.NONE,
    on_bus_acquired,
    on_name_acquired,
    on_name_lost,
)
threading.Thread(target=stdin_reader, daemon=True).start()
loop.run()
""".trimIndent()
