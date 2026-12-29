"""Shared ADB, DevTools WebView discovery, and debug test-broadcast helpers for tools/*.py."""
import json
import os
import re
import shlex
import subprocess
import urllib.request

import cdp

DEFAULT_ADB = cdp.ADB
DEFAULT_CDP_PORT = cdp.PORT
DEFAULT_DEBUG_PKG = "app.orpheon.beta.dev"
TEST_BROADCAST_ACTION = "app.myspoti.TEST"

# Shared page-side React container walk used by latency tools (skip_latency.py, tap_latency.py).
REACT_PLATFORM_JS = """window.__mspPlat = () => { const host = document.getElementById('main') || document.body;
  for (const el of [host, ...host.querySelectorAll('*')]) { const key = Object.keys(el).find(k => k.startsWith('__reactContainer$')); if (!key) continue;
    const stack = [el[key]]; while (stack.length) { const f = stack.pop(); const v = f.memoizedProps && f.memoizedProps.value;
      if (v && typeof v === 'object' && typeof v.getRegistry === 'function') return v; if (f.sibling) stack.push(f.sibling); if (f.child) stack.push(f.child); } } }; true"""

_RESUMED_ACTIVITY_RE = re.compile(r"ResumedActivity: ActivityRecord\{\S+ \S+ ([\w.]+)/")


def adb_cmd(args, serial=None, adb_bin=None):
    """Build an adb argv list, including `-s <serial>` only when a serial is set."""
    binary = adb_bin or DEFAULT_ADB
    return [binary] + (["-s", serial] if serial else []) + list(args)


def run_adb(*args, serial=None, check=True, timeout=60, adb_bin=None):
    """Run an adb command and return stripped stdout."""
    r = subprocess.run(adb_cmd(args, serial=serial, adb_bin=adb_bin), capture_output=True, text=True, timeout=timeout)
    if check and r.returncode:
        raise RuntimeError(f"adb {' '.join(args)}: {r.stderr.strip()}")
    return r.stdout.strip()


def first_device_serial(adb_bin=None):
    """Return the first connected authorized device serial from `adb devices`, or None."""
    out = run_adb("devices", check=False, timeout=15, adb_bin=adb_bin)
    return next((line.split()[0] for line in out.splitlines()[1:] if line.endswith("device")), None)


def find_webview_pid(packages, serial=None, adb_bin=None):
    """Locate the PID of the first running package that exposes a WebView DevTools abstract socket."""
    pkg_set = {packages} if isinstance(packages, str) else set(packages)
    ps = run_adb("shell", "ps", "-A", "-o", "PID,NAME", serial=serial, adb_bin=adb_bin)
    unix = run_adb("shell", "cat", "/proc/net/unix", serial=serial, adb_bin=adb_bin)
    for line in ps.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[-1] in pkg_set and f"webview_devtools_remote_{parts[0]}" in unix:
            return parts[0]
    return ""


def open_spotify_page_ws(packages, serial=None, port=DEFAULT_CDP_PORT, adb_bin=None, timeout=5):
    """Forward WebView DevTools for [packages] and open a WebSocket to the open.spotify.com engine page."""
    pid = find_webview_pid(packages, serial=serial, adb_bin=adb_bin)
    if not pid:
        raise RuntimeError("app not running")
    run_adb("forward", f"tcp:{port}", f"localabstract:webview_devtools_remote_{pid}", serial=serial, adb_bin=adb_bin)
    with urllib.request.urlopen(f"http://127.0.0.1:{port}/json", timeout=timeout) as resp:
        pages = json.load(resp)
    cands = [p for p in pages if p.get("type") == "page" and "open.spotify.com" in p.get("url", "")]
    page = next((p for p in cands if '"height":800' in p.get("description", "")), cands[0] if cands else None)
    if not page:
        raise RuntimeError("no open.spotify.com page")
    return cdp.ws_connect(page["webSocketDebuggerUrl"])


def send_test_broadcast(cmd, pkg=DEFAULT_DEBUG_PKG, serial=None, int_extras=None, extras=None, adb_bin=None, check=True):
    """Send a debug TestControlReceiver broadcast with typed extras (`--ei` for int_extras, `--el`/`--es` for extras)."""
    args = ["shell", "am", "broadcast", "-a", TEST_BROADCAST_ACTION, "-p", pkg, "--es", "cmd", cmd]
    for k, v in (int_extras or {}).items():
        args += ["--ei", k, str(int(v))]
    for k, v in (extras or {}).items():
        args += ["--el", k, str(v)] if isinstance(v, int) else ["--es", k, shlex.quote(str(v))]
    return run_adb(*args, serial=serial, check=check, adb_bin=adb_bin)


def find_resumed_activity_pkg(serial=None, timeout=20, adb_bin=None):
    """Return the package name of the currently resumed activity, or None."""
    out = run_adb("shell", "dumpsys", "activity", "activities", serial=serial, check=False, timeout=timeout, adb_bin=adb_bin)
    m = _RESUMED_ACTIVITY_RE.search(out)
    return m.group(1) if m else None


def count_widevine_429(lines):
    """Count logcat lines indicating Spotify Widevine licence HTTP 429 throttling."""
    count = 0
    for line in lines:
        lower = line.lower()
        if "http 429" in lower and "widevine" in lower:
            count += 1
    return count
