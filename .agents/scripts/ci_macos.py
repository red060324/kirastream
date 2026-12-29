"""Verify the actual unsigned arm64 DMG on the macOS CI runner."""
from contextlib import contextmanager
from pathlib import Path
import platform
import signal
import subprocess
import tempfile

MODULE = Path("apps/android/desktop-macos")
LICENSES = ("LGPL-2.1.txt", "LGPL-3.0.txt", "THIRD_PARTY_NOTICES.txt")
BRIDGE = {"libkira_swift_core.dylib", "libkira_jni_bridge.dylib"}


def one_file(directory, pattern):
    files = list(directory.rglob(pattern))
    if (len(files) != 1 or not files[0].is_file() or not files[0].stat().st_size
            or files[0].is_symlink() or directory.resolve() not in files[0].resolve().parents):
        raise ValueError("expected one nonempty packaged " + pattern)
    return files[0]


@contextmanager
def mounted(image):
    # Do not use recursive temporary-directory cleanup on a mounted volume.
    point = Path(tempfile.mkdtemp(prefix="kira-dmg-"))
    try:
        subprocess.run(["hdiutil", "attach", "-readonly", "-nobrowse", "-noautoopen", "-mountpoint",
                        str(point), str(image)], check=True, timeout=90)
        yield point
    finally:
        if point.is_mount():
            result = subprocess.run(["hdiutil", "detach", str(point)], timeout=30)
            if result.returncode:
                subprocess.run(["hdiutil", "detach", "-force", str(point)], check=True, timeout=30)
        point.rmdir()


def validate_app(app, license_dir):
    if app.is_symlink() or not app.is_dir():
        raise ValueError("KiraStream.app missing")
    exe = one_file(app / "Contents/MacOS", "KiraStream")
    bridge = one_file(app, "libkira_jni_bridge.dylib").parent
    libraries = one_file(app, "libmpv.dylib").parent
    dylibs = list(libraries.glob("*.dylib"))
    if len(dylibs) != 18 or {p.name for p in bridge.glob("*.dylib")} != BRIDGE:
        raise ValueError("missing Swift/JNI bridge or expected 18 libmpv libraries")
    for binary in (exe, *dylibs, *(bridge / name for name in BRIDGE)):
        if (not binary.stat().st_size or binary.is_symlink() or app.resolve() not in binary.resolve().parents
                or subprocess.check_output(["lipo", "-archs", binary], text=True).split() != ["arm64"]):
            raise ValueError("expected an arm64 binary")
        links = subprocess.check_output(["otool", "-L", binary], text=True)
        if any(prefix in links for prefix in ("/nix/store/", "/opt/homebrew/", "/Users/")):
            raise ValueError("non-portable native link")
        if binary.name == "libkira_jni_bridge.dylib" and "@rpath/libkira_swift_core.dylib" not in links:
            raise ValueError("JNI bridge does not link the packaged Swift library")
    for name in LICENSES:
        if one_file(app, name).read_bytes() != (license_dir / name).read_bytes():
            raise ValueError("license content mismatch")


def interrupted(*_):
    raise SystemExit("DMG verification cancelled")


if __name__ == "__main__":
    if platform.system() != "Darwin" or platform.machine() != "arm64":
        raise SystemExit("macOS arm64 runner required")
    signal.signal(signal.SIGTERM, interrupted)
    image = one_file(MODULE / "build/compose/binaries", "*.dmg")
    with mounted(image) as volume:
        validate_app(volume / "KiraStream.app", MODULE / "licenses")
    print("Verified arm64 DMG, libmpv, Swift/JNI bridge and license files.")
