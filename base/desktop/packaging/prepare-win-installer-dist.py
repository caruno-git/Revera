#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Stage a compact lossless Windows distributable for Inno Setup.

Copies the jpackage distributable tree, repacks every unsigned app/*.jar with
ZIP_STORED so Inno Setup lzma2/ultra64 solid compression deduplicates across
JARs without double-compression overhead, verifies CRC integrity across all
staged JARs, and validates revera-keys.properties and revera-version.properties.
"""

from __future__ import annotations

import argparse
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

SCRIPT_DIR = pathlib.Path(__file__).resolve().parent
DESKTOP_DIR = SCRIPT_DIR.parent
DEFAULT_SRC = DESKTOP_DIR / "build" / "compose" / "binaries" / "main" / "app" / "Revera"
DEFAULT_DST = pathlib.Path(tempfile.gettempdir()) / "revera-win-installer-dist"
ISS_SCRIPT = SCRIPT_DIR / "revera-setup.iss"

SIGNED_META_INF_SUFFIXES = (".SF", ".RSA", ".DSA", ".EC")
REQUIRED_PROPERTIES = ("revera-keys.properties", "revera-version.properties")
MIN_ZIP_DATE_TIME = (1980, 1, 1, 0, 0, 0)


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


def parse_properties(text: str) -> dict[str, str]:
    result: dict[str, str] = {}
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or line.startswith("!"):
            continue
        sep_idx = -1
        for ch in ("=", ":"):
            idx = line.find(ch)
            if idx >= 0 and (sep_idx < 0 or idx < sep_idx):
                sep_idx = idx
        if sep_idx < 0:
            continue
        key = line[:sep_idx].strip()
        value = line[sep_idx + 1 :].strip()
        if key:
            result[key] = value
    return result


def verify_staged_jars(app_dir: pathlib.Path) -> tuple[int, dict[str, tuple[str, dict[str, str]]]]:
    jars = sorted(app_dir.glob("*.jar"))
    if not jars:
        raise RuntimeError(f"No JAR files found in staged app directory: {app_dir}")

    found_props: dict[str, tuple[str, dict[str, str]]] = {}
    for jar in jars:
        with zipfile.ZipFile(jar, "r") as zf:
            bad_entry = zf.testzip()
            if bad_entry is not None:
                raise RuntimeError(f"CRC check failed for {jar.name}: corrupt entry {bad_entry}")
            names = set(zf.namelist())
            for prop_name in REQUIRED_PROPERTIES:
                if prop_name in names:
                    raw = zf.read(prop_name).decode("utf-8")
                    parsed = parse_properties(raw)
                    if not parsed:
                        raise RuntimeError(f"{prop_name} inside {jar.name} is empty or unreadable")
                    found_props[prop_name] = (jar.name, parsed)

    missing = [name for name in REQUIRED_PROPERTIES if name not in found_props]
    if missing:
        raise RuntimeError(
            f"Missing required properties in staged JARs under {app_dir}: {', '.join(missing)}"
        )
    return len(jars), found_props


def derive_numeric_version(version: str) -> str:
    base = version.split("-", 1)[0]
    parts: list[str] = []
    for token in base.split("."):
        token = token.strip()
        if token.isdigit():
            parts.append(str(int(token)))
    if not parts:
        return "1.1.0.0"
    while len(parts) < 4:
        parts.append("0")
    return ".".join(parts[:4])


def find_iscc(explicit: pathlib.Path | None) -> pathlib.Path:
    if explicit is not None:
        if not explicit.is_file():
            raise FileNotFoundError(f"ISCC executable not found: {explicit}")
        return explicit

    for cmd_name in ("iscc", "ISCC"):
        resolved = shutil.which(cmd_name)
        if resolved:
            return pathlib.Path(resolved)

    candidates: list[pathlib.Path] = []
    local_app_data = os.environ.get("LOCALAPPDATA")
    if local_app_data:
        candidates.append(pathlib.Path(local_app_data) / "Programs" / "Inno Setup 6" / "ISCC.exe")
    for env_var, fallback in (
        ("ProgramFiles(x86)", r"C:\Program Files (x86)"),
        ("ProgramFiles", r"C:\Program Files"),
    ):
        root = os.environ.get(env_var, fallback)
        if root:
            candidates.append(pathlib.Path(root) / "Inno Setup 6" / "ISCC.exe")

    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise FileNotFoundError("ISCC.exe not found; install Inno Setup 6 or pass --iscc")


def ensure_non_overlapping(src: pathlib.Path, dst: pathlib.Path) -> None:
    src_resolved = src.resolve()
    dst_resolved = dst.resolve()
    if src_resolved == dst_resolved:
        raise ValueError(f"--src and --dst must be different directories: {src_resolved}")
    if dst_resolved.is_relative_to(src_resolved) or src_resolved.is_relative_to(dst_resolved):
        raise ValueError(f"--src ({src_resolved}) and --dst ({dst_resolved}) must not overlap")


def stage_dist(src: pathlib.Path, dst: pathlib.Path) -> dict[str, tuple[str, dict[str, str]]]:
    if not src.is_dir():
        raise FileNotFoundError(
            f"Windows distributable directory not found: {src}. "
            "Run '.\\gradlew.bat :desktop:createDistributable --no-daemon' first."
        )
    if not (src / "app").is_dir():
        raise FileNotFoundError(f"Expected jpackage 'app' directory under {src}")

    ensure_non_overlapping(src, dst)
    rmtree_force(dst)
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(src, dst, copy_function=shutil.copy2)

    app_dir = dst / "app"
    counts = {"repacked": 0, "signed": 0, "already_stored": 0}
    total_before = 0
    total_after = 0

    for jar in sorted(app_dir.glob("*.jar")):
        status, before_sz, after_sz = repack_jar_stored(jar)
        counts[status] += 1
        total_before += before_sz
        total_after += after_sz

    verified_count, found_props = verify_staged_jars(app_dir)

    print(f"Staged Windows dist: {dst}")
    print(
        f"JARs processed: {verified_count} "
        f"(repacked={counts['repacked']}, signed_skipped={counts['signed']}, "
        f"already_stored={counts['already_stored']})"
    )
    print(
        f"JAR bytes: {total_before / (1024 * 1024):.1f} MiB -> "
        f"{total_after / (1024 * 1024):.1f} MiB (ZIP_STORED for solid LZMA2)"
    )
    print(f"CRC testzip() verified: {verified_count}/{verified_count} JARs OK")
    for prop_name in REQUIRED_PROPERTIES:
        jar_name, props = found_props[prop_name]
        print(f"Verified {prop_name} in {jar_name} ({len(props)} entries)")

    return found_props


def run_iscc(
    iscc_exe: pathlib.Path,
    dst: pathlib.Path,
    version: str,
    numeric_version: str,
    output_dir: pathlib.Path | None,
) -> None:
    if not ISS_SCRIPT.is_file():
        raise FileNotFoundError(f"Inno Setup script not found: {ISS_SCRIPT}")

    cmd = [
        str(iscc_exe),
        f"/DMyAppVersion={version}",
        f"/DMyAppNumericVersion={numeric_version}",
        f"/DDistDir={dst.resolve()}",
    ]
    if output_dir is not None:
        output_dir.mkdir(parents=True, exist_ok=True)
        cmd.append(f"/O{output_dir.resolve()}")
    cmd.append(str(ISS_SCRIPT))

    print(f"Running Inno Setup: {' '.join(cmd)}")
    subprocess.run(cmd, check=True)


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Stage Windows Revera distributable with ZIP_STORED JARs for Inno Setup"
    )
    parser.add_argument(
        "--src",
        type=pathlib.Path,
        default=DEFAULT_SRC,
        help="Source jpackage Windows distributable directory",
    )
    parser.add_argument(
        "--dst",
        type=pathlib.Path,
        default=DEFAULT_DST,
        help="Destination staged directory (replaced if it already exists)",
    )
    parser.add_argument(
        "--run-iscc",
        action="store_true",
        help="Compile revera-setup.iss against the staged directory using ISCC.exe",
    )
    parser.add_argument(
        "--version",
        default=None,
        help="Installer version string (MyAppVersion); defaults to revera-version.properties",
    )
    parser.add_argument(
        "--numeric-version",
        default=None,
        help="4-part Windows numeric version (MyAppNumericVersion); derived from --version if omitted",
    )
    parser.add_argument(
        "--iscc",
        type=pathlib.Path,
        default=None,
        help="Explicit path to ISCC.exe",
    )
    parser.add_argument(
        "--output-dir",
        type=pathlib.Path,
        default=None,
        help="Optional Inno Setup output directory override (/O<dir>)",
    )
    args = parser.parse_args()

    found_props = stage_dist(args.src, args.dst)

    if args.run_iscc:
        version_props = found_props["revera-version.properties"][1]
        version = args.version or version_props.get("version") or "1.1.0"
        numeric_version = args.numeric_version or derive_numeric_version(version)
        iscc_exe = find_iscc(args.iscc)
        run_iscc(iscc_exe, args.dst, version, numeric_version, args.output_dir)

    return 0


if __name__ == "__main__":
    sys.exit(main())
