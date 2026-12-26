#!/usr/bin/env python3
"""Reproducible builder for Revera Desktop Linux portable (.tar.gz) & AppDir bundles.

Supports running directly on Linux OR cross-packaging from Windows by passing a Linux x64 JDK
(--linux-jdk) so jlink builds a minimal Linux runtime with POSIX 0755 executable permissions.
"""

from __future__ import annotations

import argparse
import io
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tarfile

DESKTOP_DIR = pathlib.Path(__file__).resolve().parents[1]
REPO_ROOT = DESKTOP_DIR.parents[1]

JLINK_MODULES = [
    "java.desktop",
    "java.logging",
    "java.naming",
    "java.net.http",
    "java.sql",
    "java.xml",
    "jdk.crypto.ec",
    "jdk.unsupported",
]

JVM_ARGS = [
    "-Dfile.encoding=UTF-8",
    "-Dsun.java2d.uiScale.enabled=true",
    "-Xms48m",
    "-Xmx256m",
    "-XX:SoftMaxHeapSize=160m",
    "-XX:+UseG1GC",
    "-XX:MaxGCPauseMillis=25",
    "-XX:G1PeriodicGCInterval=30000",
    "-XX:+G1PeriodicGCInvokesConcurrent",
    "-XX:MinHeapFreeRatio=10",
    "-XX:MaxHeapFreeRatio=25",
    "-XX:-ShrinkHeapInSteps",
    "-XX:+UseStringDeduplication",
    "-XX:MaxMetaspaceSize=160m",
    "-Xss512k",
]


def launcher_script(jar_name: str) -> str:
    jvm_flags = " \\\n  ".join(JVM_ARGS)
    return f"""#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${{BASH_SOURCE[0]}}")" && pwd)"
APP_ROOT="$(cd -- "$SCRIPT_DIR/.." && pwd)"

PORTABLE=0
PASS_ARGS=()
for arg in "$@"; do
  if [[ "$arg" == "--portable" ]]; then
    PORTABLE=1
  else
    PASS_ARGS+=("$arg")
  fi
done

if [[ "$PORTABLE" -eq 1 || -f "$APP_ROOT/.portable" ]]; then
  DATA_ROOT="$APP_ROOT/portable-data"
  mkdir -p "$DATA_ROOT/config" "$DATA_ROOT/data" "$DATA_ROOT/cache"
  export XDG_CONFIG_HOME="$DATA_ROOT/config"
  export XDG_DATA_HOME="$DATA_ROOT/data"
  export XDG_CACHE_HOME="$DATA_ROOT/cache"
fi

export LD_LIBRARY_PATH="$APP_ROOT/lib:${{LD_LIBRARY_PATH:-}}"
export REVERA_NATIVE_LIB="$APP_ROOT/lib/liborpheon_audio.so"

JAVA_BIN="$APP_ROOT/runtime/bin/java"
if [[ ! -x "$JAVA_BIN" ]]; then
  JAVA_BIN="java"
fi

exec "$JAVA_BIN" \\
  {jvm_flags} \\
  -Dcompose.application.resources.dir="$APP_ROOT/lib" \\
  -jar "$APP_ROOT/app/{jar_name}" \\
  "${{PASS_ARGS[@]}}"
"""


def desktop_entry(version: str) -> str:
    return f"""[Desktop Entry]
Type=Application
Name=Revera
Comment=Revera desktop music client
Version={version}
Exec=AppRun %U
Icon=revera
Categories=AudioVideo;Audio;Player;
Terminal=false
StartupWMClass=app-revera-desktop-MainKt
MimeType=audio/mpeg;audio/flac;audio/ogg;audio/wav;audio/mp4;audio/opus;
"""


def app_run_script() -> str:
    return """#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
exec "$HERE/bin/revera" "$@"
"""


def find_uber_jar(explicit: pathlib.Path | None) -> pathlib.Path:
    if explicit is not None:
        if not explicit.is_file():
            raise FileNotFoundError(f"Uber JAR not found: {explicit}")
        return explicit
    jars_dir = DESKTOP_DIR / "build" / "compose" / "jars"
    candidates = sorted(jars_dir.glob("*.jar"), key=lambda p: p.stat().st_mtime, reverse=True)
    if not candidates:
        raise FileNotFoundError(
            f"No uber JAR found in {jars_dir}. Run './gradlew :desktop:packageUberJarForCurrentOS' first."
        )
    return candidates[0]


def build_jlink_runtime(linux_jdk: pathlib.Path, out_runtime: pathlib.Path, host_jlink: str | None) -> None:
    jmods_dir = linux_jdk / "jmods"
    if not jmods_dir.is_dir():
        raise FileNotFoundError(f"Expected jmods directory inside Linux JDK: {jmods_dir}")

    jlink_exe = host_jlink
    if jlink_exe is None:
        java_home = os.environ.get("JAVA_HOME")
        if java_home:
            ext = ".exe" if os.name == "nt" else ""
            candidate = pathlib.Path(java_home) / "bin" / f"jlink{ext}"
            if candidate.is_file():
                jlink_exe = str(candidate)
    if jlink_exe is None:
        jlink_exe = shutil.which("jlink")
    if not jlink_exe:
        raise RuntimeError("jlink not found; set JAVA_HOME or pass --host-jlink")

    if out_runtime.exists():
        shutil.rmtree(out_runtime)

    cmd = [
        jlink_exe,
        "--module-path",
        str(jmods_dir),
        "--add-modules",
        ",".join(JLINK_MODULES),
        "--strip-debug",
        "--no-man-pages",
        "--no-header-files",
        "--compress=zip-6",
        "--output",
        str(out_runtime),
    ]
    subprocess.run(cmd, check=True)


def should_mark_executable(rel_posix: str) -> bool:
    if rel_posix in {"AppRun", "bin/revera"}:
        return True
    if rel_posix.startswith("runtime/bin/"):
        return True
    if rel_posix.endswith(".so") or ".so." in pathlib.PurePosixPath(rel_posix).name:
        return True
    if rel_posix.endswith("jspawnhelper") or rel_posix.endswith("jexec"):
        return True
    return False


def write_posix_tar_gz(appdir: pathlib.Path, archive_root: str, out_tar_gz: pathlib.Path) -> None:
    out_tar_gz.parent.mkdir(parents=True, exist_ok=True)
    with tarfile.open(out_tar_gz, "w:gz", format=tarfile.PAX_FORMAT) as tf:
        for path in sorted(appdir.rglob("*")):
            rel = path.relative_to(appdir).as_posix()
            arcname = f"{archive_root}/{rel}"
            info = tarfile.TarInfo(name=arcname)
            info.uname = "root"
            info.gname = "root"
            info.uid = 0
            info.gid = 0
            st = path.stat()
            info.mtime = int(st.st_mtime)
            if path.is_dir():
                info.type = tarfile.DIRTYPE
                info.mode = 0o755
                tf.addfile(info)
            else:
                data = path.read_bytes()
                info.size = len(data)
                info.mode = 0o755 if should_mark_executable(rel) else 0o644
                tf.addfile(info, io.BytesIO(data))


def main() -> int:
    parser = argparse.ArgumentParser(description="Build Revera Desktop Linux portable .tar.gz + AppDir")
    parser.add_argument("--version", default="1.1.0", help="Release version string")
    parser.add_argument("--uber-jar", type=pathlib.Path, default=None, help="Path to Revera desktop uber JAR")
    parser.add_argument("--linux-jdk", type=pathlib.Path, default=None, help="Linux x64 JDK directory for cross-jlink")
    parser.add_argument("--host-jlink", default=None, help="Explicit path to host jlink executable")
    parser.add_argument(
        "--out-dir",
        type=pathlib.Path,
        default=DESKTOP_DIR / "build" / "packaging" / "linux",
        help="Output directory for AppDir and .tar.gz archive",
    )
    args = parser.parse_args()

    uber_jar = find_uber_jar(args.uber_jar)
    native_so = DESKTOP_DIR / "resources" / "linux-x64" / "liborpheon_audio.so"
    icon_png = DESKTOP_DIR / "packaging" / "icons" / "revera.png"
    license_file = REPO_ROOT / "LICENSE"

    archive_root = f"revera-{args.version}-linux-x64"
    appdir = args.out_dir / f"{archive_root}.AppDir"
    if appdir.exists():
        shutil.rmtree(appdir)

    (appdir / "app").mkdir(parents=True, exist_ok=True)
    (appdir / "bin").mkdir(parents=True, exist_ok=True)
    (appdir / "lib").mkdir(parents=True, exist_ok=True)

    jar_dest = appdir / "app" / "revera-desktop.jar"
    shutil.copy2(uber_jar, jar_dest)

    if native_so.is_file():
        shutil.copy2(native_so, appdir / "lib" / "liborpheon_audio.so")

    if icon_png.is_file():
        shutil.copy2(icon_png, appdir / "revera.png")
        shutil.copy2(icon_png, appdir / ".DirIcon")

    if license_file.is_file():
        shutil.copy2(license_file, appdir / "LICENSE")

    if args.linux_jdk is not None:
        build_jlink_runtime(args.linux_jdk, appdir / "runtime", args.host_jlink)

    bin_launcher = appdir / "bin" / "revera"
    bin_launcher.write_text(launcher_script(jar_dest.name), encoding="utf-8", newline="\n")
    apprun = appdir / "AppRun"
    apprun.write_text(app_run_script(), encoding="utf-8", newline="\n")
    (appdir / "revera.desktop").write_text(desktop_entry(args.version), encoding="utf-8", newline="\n")

    if os.name != "nt":
        for exe in (bin_launcher, apprun):
            exe.chmod(exe.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

    out_tar = args.out_dir / f"{archive_root}.tar.gz"
    write_posix_tar_gz(appdir, archive_root, out_tar)
    print(f"Built Linux AppDir: {appdir}")
    print(f"Built Linux portable archive: {out_tar}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
