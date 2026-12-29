#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Reproducible builder for Revera Desktop Linux portable (.tar.gz) & AppDir bundles.

Supports running directly on Linux OR cross-packaging from Windows by passing a Linux x64 JDK
(--linux-jdk) so jlink builds a minimal Linux runtime with POSIX 0755 executable permissions.
"""

from __future__ import annotations

import argparse
import os
import pathlib
import shutil
import stat
import struct
import subprocess
import sys
import tarfile
import zipfile

DESKTOP_DIR = pathlib.Path(__file__).resolve().parents[1]
REPO_ROOT = DESKTOP_DIR.parents[1]

SIGNED_META_INF_SUFFIXES = (".SF", ".RSA", ".DSA", ".EC")
MIN_ZIP_DATE_TIME = (1980, 1, 1, 0, 0, 0)
MIN_ORPHEON_JNI_EXPORTS = 22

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
    "-Xms32m",
    "-Xmx256m",
    "-XX:SoftMaxHeapSize=128m",
    "-XX:ReservedCodeCacheSize=64m",
    "-XX:ParallelGCThreads=2",
    "-XX:ConcGCThreads=1",
    "-XX:CICompilerCount=2",
    "-XX:MaxDirectMemorySize=64m",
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


def _handle_rmtree_error(func, path: str, _exc: object) -> None:
    try:
        os.chmod(path, stat.S_IWRITE | stat.S_IREAD)
    except OSError:
        pass
    parent = os.path.dirname(path)
    if parent:
        try:
            os.chmod(parent, stat.S_IWRITE | stat.S_IREAD)
        except OSError:
            pass
    func(path)


def rmtree_force(path: pathlib.Path) -> None:
    if not path.exists():
        return
    if sys.version_info >= (3, 12):
        shutil.rmtree(path, onexc=_handle_rmtree_error)
    else:
        shutil.rmtree(path, onerror=_handle_rmtree_error)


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


def strip_zip64_extra(extra: bytes) -> bytes:
    """Preserve non-ZIP64 extra subfields (such as Java's 0xCAFE JAR marker)."""
    if not extra:
        return b""
    kept = bytearray()
    offset = 0
    total = len(extra)
    while offset + 4 <= total:
        tag = int.from_bytes(extra[offset : offset + 2], "little")
        length = int.from_bytes(extra[offset + 2 : offset + 4], "little")
        end = offset + 4 + length
        if end > total:
            return extra
        if tag != 0x0001:
            kept.extend(extra[offset:end])
        offset = end
    return bytes(kept)


def is_signed_jar(zf: zipfile.ZipFile) -> bool:
    for name in zf.namelist():
        upper = name.upper()
        if upper.startswith("META-INF/") and upper.endswith(SIGNED_META_INF_SUFFIXES):
            return True
    return False


def clone_zip_info(src: zipfile.ZipInfo) -> zipfile.ZipInfo:
    date_time = src.date_time if src.date_time[0] >= 1980 else MIN_ZIP_DATE_TIME
    dst = zipfile.ZipInfo(filename=src.filename, date_time=date_time)
    dst.compress_type = zipfile.ZIP_STORED
    dst.create_system = src.create_system
    dst.create_version = src.create_version
    dst.extract_version = src.extract_version
    dst.internal_attr = src.internal_attr
    dst.external_attr = src.external_attr
    dst.comment = src.comment
    dst.extra = strip_zip64_extra(src.extra)
    return dst


def repack_jar_stored(jar_path: pathlib.Path) -> tuple[str, int, int]:
    st = jar_path.stat()
    before_size = st.st_size
    tmp_path = jar_path.with_name(jar_path.name + ".repack.tmp")

    with zipfile.ZipFile(jar_path, "r") as src_zf:
        if is_signed_jar(src_zf):
            return ("signed", before_size, before_size)
        infos = src_zf.infolist()
        if all(info.compress_type == zipfile.ZIP_STORED for info in infos):
            return ("already_stored", before_size, before_size)

        try:
            with zipfile.ZipFile(
                tmp_path,
                "w",
                compression=zipfile.ZIP_STORED,
                allowZip64=True,
            ) as dst_zf:
                dst_zf.comment = src_zf.comment
                for src_info in infos:
                    payload = b"" if src_info.is_dir() else src_zf.read(src_info)
                    dst_info = clone_zip_info(src_info)
                    dst_zf.writestr(dst_info, payload, compress_type=zipfile.ZIP_STORED)
        except Exception:
            tmp_path.unlink(missing_ok=True)
            raise

    os.chmod(jar_path, stat.S_IWRITE | stat.S_IREAD)
    os.replace(tmp_path, jar_path)
    os.utime(jar_path, ns=(st.st_atime_ns, st.st_mtime_ns))
    return ("repacked", before_size, jar_path.stat().st_size)


def repack_and_verify_jars(appdir: pathlib.Path) -> None:
    jars = sorted(p for p in appdir.rglob("*.jar") if p.is_file() and not p.is_symlink())
    counts = {"repacked": 0, "signed": 0, "already_stored": 0}
    for jar in jars:
        status, _before, _after = repack_jar_stored(jar)
        counts[status] += 1
        with zipfile.ZipFile(jar, "r") as zf:
            bad_entry = zf.testzip()
            if bad_entry is not None:
                raise RuntimeError(f"CRC check failed for {jar}: corrupt entry {bad_entry}")
    print(
        f"JARs processed: {len(jars)} "
        f"(repacked={counts['repacked']}, signed_skipped={counts['signed']}, "
        f"already_stored={counts['already_stored']}, CRC OK)"
    )


def find_strip_tool(explicit: str | None) -> str | None:
    if explicit is not None:
        if pathlib.Path(explicit).is_file():
            return explicit
        resolved = shutil.which(explicit)
        if resolved:
            return resolved
        raise FileNotFoundError(f"Strip tool not found: {explicit}")

    resolved = shutil.which("llvm-strip")
    if resolved:
        return resolved

    ext = ".exe" if os.name == "nt" else ""
    if os.name == "nt":
        host_tags = ("windows-x86_64",)
    elif sys.platform == "darwin":
        host_tags = ("darwin-arm64", "darwin-x86_64")
    else:
        host_tags = ("linux-x86_64",)

    ndk_roots: list[pathlib.Path] = []
    for env_var in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT"):
        val = os.environ.get(env_var)
        if val:
            ndk_roots.append(pathlib.Path(val))
    for sdk_var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(sdk_var)
        if val:
            ndk_parent = pathlib.Path(val) / "ndk"
            if ndk_parent.is_dir():
                ndk_roots.extend(sorted(ndk_parent.iterdir(), reverse=True))

    for ndk_root in ndk_roots:
        for host_tag in host_tags:
            candidate = (
                ndk_root / "toolchains" / "llvm" / "prebuilt" / host_tag / "bin" / f"llvm-strip{ext}"
            )
            if candidate.is_file():
                return str(candidate)

    # On Windows, GNU strip.exe from MinGW/Git targets PE/COFF rather than Linux ELF.
    if os.name != "nt":
        return shutil.which("strip")
    return None


def is_elf_file(path: pathlib.Path) -> bool:
    try:
        with path.open("rb") as fh:
            return fh.read(4) == b"\x7fELF"
    except OSError:
        return False


def is_strippable_linux_so(path: pathlib.Path) -> bool:
    if path.is_symlink() or not path.is_file():
        return False
    name = path.name
    if name.endswith(".sha256"):
        return False
    # Never strip Skiko native libraries; Skiko verifies libskiko-linux-x64.so.sha256 at runtime.
    if name == "libskiko-linux-x64.so" or name.startswith("libskiko-"):
        return False
    if not (name.endswith(".so") or ".so." in name):
        return False
    if path.with_name(name + ".sha256").exists():
        return False
    return is_elf_file(path)


def read_elf64_java_exports(path: pathlib.Path) -> set[str]:
    """Read defined global/weak Java_* symbols directly from ELF64 .dynsym/.dynstr."""
    data = path.read_bytes()
    if len(data) < 64 or data[:4] != b"\x7fELF":
        raise ValueError(f"Not an ELF binary: {path}")
    if data[4] != 2 or data[5] != 1:
        raise ValueError(f"Expected 64-bit little-endian ELF binary: {path}")

    e_shoff = struct.unpack_from("<Q", data, 40)[0]
    e_shentsize, e_shnum = struct.unpack_from("<HH", data, 58)
    if e_shoff == 0 or e_shentsize < 64:
        raise ValueError(f"Missing ELF section headers in {path}")
    if e_shnum == 0:
        e_shnum = struct.unpack_from("<Q", data, e_shoff + 32)[0]

    sections = [
        struct.unpack_from("<IIQQQQIIQQ", data, e_shoff + idx * e_shentsize)
        for idx in range(e_shnum)
    ]

    exports: set[str] = set()
    for sh in sections:
        sh_type, sh_offset, sh_size, sh_link, sh_entsize = sh[1], sh[4], sh[5], sh[6], sh[9]
        if sh_type != 11 or sh_entsize < 24 or sh_link >= len(sections):
            continue
        strtab = sections[sh_link]
        str_off, str_size = strtab[4], strtab[5]
        dynstr = data[str_off : str_off + str_size]
        count = sh_size // sh_entsize
        for idx in range(count):
            st_name, st_info, _st_other, st_shndx, _st_val, _st_sz = struct.unpack_from(
                "<IBBHQQ", data, sh_offset + idx * sh_entsize
            )
            if st_shndx == 0 or st_name == 0:
                continue
            bind = st_info >> 4
            if bind not in (1, 2):
                continue
            end = dynstr.find(b"\x00", st_name)
            if end < 0:
                continue
            name = dynstr[st_name:end].decode("utf-8", errors="replace")
            if name.startswith("Java_"):
                exports.add(name)
    return exports


def strip_linux_shared_libraries(appdir: pathlib.Path, strip_tool: str) -> tuple[int, int]:
    candidates = sorted(p for p in appdir.rglob("*") if is_strippable_linux_so(p))
    saved_bytes = 0
    for so_path in candidates:
        before_sz = so_path.stat().st_size
        os.chmod(so_path, stat.S_IWRITE | stat.S_IREAD | stat.S_IEXEC)
        subprocess.run([strip_tool, "--strip-unneeded", str(so_path)], check=True)
        after_sz = so_path.stat().st_size
        saved_bytes += max(0, before_sz - after_sz)
    return len(candidates), saved_bytes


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

    rmtree_force(out_runtime)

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
    with tarfile.open(out_tar_gz, "w:gz", format=tarfile.PAX_FORMAT, compresslevel=9) as tf:
        for path in sorted(appdir.rglob("*")):
            rel = path.relative_to(appdir).as_posix()
            arcname = f"{archive_root}/{rel}"
            info = tarfile.TarInfo(name=arcname)
            info.uname = "root"
            info.gname = "root"
            info.uid = 0
            info.gid = 0
            st = path.lstat()
            info.mtime = int(st.st_mtime)
            if path.is_symlink():
                info.type = tarfile.SYMTYPE
                info.linkname = os.readlink(path)
                info.mode = 0o777
                tf.addfile(info)
            elif path.is_dir():
                info.type = tarfile.DIRTYPE
                info.mode = 0o755
                tf.addfile(info)
            else:
                info.size = st.st_size
                info.mode = 0o755 if should_mark_executable(rel) else 0o644
                with path.open("rb") as fh:
                    tf.addfile(info, fh)


def main() -> int:
    parser = argparse.ArgumentParser(description="Build Revera Desktop Linux portable .tar.gz + AppDir")
    parser.add_argument("--version", default="1.1.0", help="Release version string")
    parser.add_argument("--uber-jar", type=pathlib.Path, default=None, help="Path to Revera desktop uber JAR")
    parser.add_argument("--linux-jdk", type=pathlib.Path, default=None, help="Linux x64 JDK directory for cross-jlink")
    parser.add_argument("--host-jlink", default=None, help="Explicit path to host jlink executable")
    parser.add_argument(
        "--strip-tool",
        default=None,
        help="Explicit path to llvm-strip/strip for Linux ELF .so binaries (auto-detected if omitted)",
    )
    parser.add_argument(
        "--no-strip",
        action="store_true",
        help="Disable optional --strip-unneeded on Linux ELF .so binaries",
    )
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
    rmtree_force(appdir)

    (appdir / "app").mkdir(parents=True, exist_ok=True)
    (appdir / "bin").mkdir(parents=True, exist_ok=True)
    (appdir / "lib").mkdir(parents=True, exist_ok=True)

    jar_dest = appdir / "app" / "revera-desktop.jar"
    shutil.copy2(uber_jar, jar_dest)

    staged_native_so = appdir / "lib" / "liborpheon_audio.so"
    before_jni_exports: set[str] | None = None
    if native_so.is_file():
        shutil.copy2(native_so, staged_native_so)
        before_jni_exports = read_elf64_java_exports(staged_native_so)
        if len(before_jni_exports) < MIN_ORPHEON_JNI_EXPORTS:
            raise RuntimeError(
                f"Expected at least {MIN_ORPHEON_JNI_EXPORTS} Java_* JNI exports in "
                f"{staged_native_so}, found {len(before_jni_exports)}"
            )

    if icon_png.is_file():
        shutil.copy2(icon_png, appdir / "revera.png")
        shutil.copy2(icon_png, appdir / ".DirIcon")

    if license_file.is_file():
        shutil.copy2(license_file, appdir / "LICENSE")

    if args.linux_jdk is not None:
        build_jlink_runtime(args.linux_jdk, appdir / "runtime", args.host_jlink)

    if not args.no_strip:
        strip_tool = find_strip_tool(args.strip_tool)
        if strip_tool is not None:
            stripped_count, saved_bytes = strip_linux_shared_libraries(appdir, strip_tool)
            print(
                f"Stripped {stripped_count} Linux ELF .so binaries with {strip_tool} "
                f"(saved {saved_bytes / (1024 * 1024):.2f} MiB)"
            )
        else:
            print("No ELF strip tool (llvm-strip/strip) detected; skipping .so stripping")

    if staged_native_so.is_file():
        after_jni_exports = read_elf64_java_exports(staged_native_so)
        if before_jni_exports is not None:
            missing = sorted(before_jni_exports - after_jni_exports)
            if missing:
                raise RuntimeError(
                    f"Stripping removed JNI exports from {staged_native_so}: {', '.join(missing)}"
                )
        if len(after_jni_exports) < MIN_ORPHEON_JNI_EXPORTS:
            raise RuntimeError(
                f"Expected at least {MIN_ORPHEON_JNI_EXPORTS} Java_* JNI exports in "
                f"{staged_native_so}, found {len(after_jni_exports)}"
            )
        print(
            f"Verified {staged_native_so.name}: "
            f"{len(after_jni_exports)} Java_* JNI symbols intact"
        )

    repack_and_verify_jars(appdir)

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
    print(f"Built Linux portable archive: {out_tar} ({out_tar.stat().st_size / (1024 * 1024):.2f} MiB)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
