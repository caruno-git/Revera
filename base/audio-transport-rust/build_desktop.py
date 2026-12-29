# SPDX-License-Identifier: GPL-3.0-only
import os
from pathlib import Path
import platform
import shutil
import subprocess


def resolve_platform_spec() -> tuple[str, str]:
    system = platform.system()
    machine = platform.machine().lower()
    is_arm64 = machine in ("arm64", "aarch64")
    if system == "Windows":
        arch = "arm64" if is_arm64 else "x64"
        return (f"windows-{arch}", "orpheon_audio.dll")
    if system == "Linux":
        arch = "arm64" if is_arm64 else "x64"
        return (f"linux-{arch}", "liborpheon_audio.so")
    if system == "Darwin":
        arch = "arm64" if is_arm64 else "x64"
        return (f"macos-{arch}", "liborpheon_audio.dylib")
    raise SystemExit(f"Unsupported desktop host platform: {system} ({machine})")


def main() -> None:
    base = Path(__file__).resolve().parent.parent
    manifest = base / "audio-transport-rust/Cargo.toml"
    env = os.environ.copy()
    platform_dir, lib_name = resolve_platform_spec()

    subprocess.run(
        ["cargo", "test", "--locked", "--manifest-path", str(manifest)],
        env=env,
        check=True,
        timeout=600,
    )
    subprocess.run(
        ["cargo", "build", "--locked", "--release", "--manifest-path", str(manifest)],
        env=env,
        check=True,
        timeout=600,
    )

    target_dir = Path(env.get("CARGO_TARGET_DIR", manifest.parent / "target"))
    built = target_dir / "release" / lib_name
    if not built.is_file():
        raise SystemExit(f"Expected built desktop library not found: {built}")

    out = base / "desktop/resources" / platform_dir / lib_name
    out.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(built, out)
    print(out)


if __name__ == "__main__":
    main()
