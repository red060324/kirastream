#!/usr/bin/env python3
"""
KiraStream Single-Source Multi-Platform Brand Icon Synchronizer.

Generates the canonical SVG masters under `packages/brand/` (Palette 6: Frost-White stage +
Kira Sky dual-tone Play-Star emblem) and deterministically syncs icons across:
  - Android: VectorDrawable Adaptive Icon (background, foreground, monochrome) + legacy mipmap PNGs
  - Desktop (Electron): public/favicon.svg, resources/icon.png, resources/icon.icns (macOS), resources/icon.ico (Windows)
  - Admin (Web): public/favicon.svg
  - iOS & Web reserved exports: packages/brand/exports/{ios,web}/

Zero third-party dependencies (uses Python stdlib + macOS qlmanage/sips/iconutil when available,
or rsvg-convert / resvg / inkscape on Linux).
"""
from __future__ import annotations

import argparse
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
BRAND_DIR = ROOT / "packages" / "brand"
EXPORTS_DIR = BRAND_DIR / "exports"
ANDROID_RES = ROOT / "apps" / "android" / "app" / "src" / "main" / "res"
DESKTOP_DIR = ROOT / "apps" / "desktop"
ADMIN_DIR = ROOT / "apps" / "admin"

# =============================================================================
# Canonical Geometry (256x256 adaptive coordinate space; 72/108 aperture = [42.667, 213.333])
# Outer Play path wound CLOCKWISE; inner 4-point Kira Star wound COUNTER-CLOCKWISE
# so BOTH `nonzero` (Android VectorDrawable <clip-path>) and `evenodd` carve the exact hole.
# =============================================================================
PLAY_OUTER_256 = (
    "M 84 85 "
    "C 84 71 92 66.5 104 72.5 "
    "L 184 113.5 "
    "C 199 121 199 135 184 142.5 "
    "L 104 183.5 "
    "C 92 189.5 84 185 84 171 Z"
)

# Counter-clockwise 4-point Kira Star (Top -> Left -> Bottom -> Right -> Top)
STAR_CCW_256 = (
    "M 122 101 "
    "C 117.75 123.41 117.75 123.41 97 128 "
    "C 117.75 132.59 117.75 132.59 122 155 "
    "C 126.25 132.59 126.25 132.59 147 128 "
    "C 126.25 123.41 126.25 123.41 122 101 Z"
)

LOWER_WAVE_256 = (
    "M 76 145 "
    "C 110 144 134 114 202 126 "
    "L 202 198 L 76 198 Z"
)

# Palette 6: Frost-White Stage + Kira Signature Cobalt-to-Azure Sky Emblem
COLOR_BG_START = "#FFFFFF"
COLOR_BG_END = "#EAF2FF"
COLOR_TOP_START = "#124BC4"
COLOR_TOP_END = "#1D75E6"
COLOR_LOW_START = "#2894F2"
COLOR_LOW_END = "#43BEF8"


def transform_path(path_d: str, scale: float, tx: float = 0.0, ty: float = 0.0) -> str:
    """Apply uniform scale + translation to an absolute M/L/C/Z SVG path."""
    tokens = path_d.split()
    out: list[str] = []
    i = 0
    cmd = ""
    while i < len(tokens):
        tok = tokens[i]
        if tok in ("M", "L", "C", "Z"):
            cmd = tok
            out.append(cmd)
            i += 1
            continue
        if cmd in ("M", "L", "C"):
            x = float(tok) * scale + tx
            y = float(tokens[i + 1]) * scale + ty
            out.append(f"{x:.2f}")
            out.append(f"{y:.2f}")
            i += 2
        else:
            raise ValueError(f"Unsupported SVG command {cmd!r}")
    return " ".join(out)


# =============================================================================
# 1. Canonical SVG Masters
# =============================================================================
def build_master_square_svg(size: int = 1024, rounded_radius: float = 0.0) -> str:
    """
    Full-bleed square icon master mapped from the 72/108 visible aperture
    [42.667 .. 213.333] -> [0 .. 1024] so visual proportions match Android Adaptive Icons 1:1.
    """
    aperture = 256.0 * (72.0 / 108.0)  # 170.6667
    offset = (256.0 - aperture) / 2.0  # 42.6667
    s = 1024.0 / aperture
    tx = -offset * s
    ty = -offset * s

    play_1024 = transform_path(PLAY_OUTER_256, s, tx, ty)
    star_1024 = transform_path(STAR_CCW_256, s, tx, ty)
    wave_1024 = transform_path(LOWER_WAVE_256, s, tx, ty)

    bg_rect = (
        f'<rect width="1024" height="1024" rx="{rounded_radius:.1f}" fill="url(#kira-bg)"/>'
        if rounded_radius > 0
        else '<rect width="1024" height="1024" fill="url(#kira-bg)"/>'
    )

    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" width="{size}" height="{size}" role="img" aria-labelledby="kira-icon-title">
  <title id="kira-icon-title">KiraStream App Icon</title>
  <defs>
    <linearGradient id="kira-bg" x1="64" y1="40" x2="960" y2="984" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_BG_START}"/>
      <stop offset="100%" stop-color="{COLOR_BG_END}"/>
    </linearGradient>
    <linearGradient id="kira-top" x1="248" y1="164" x2="920" y2="584" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_TOP_START}"/>
      <stop offset="100%" stop-color="{COLOR_TOP_END}"/>
    </linearGradient>
    <linearGradient id="kira-low" x1="248" y1="500" x2="920" y2="872" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_LOW_START}"/>
      <stop offset="100%" stop-color="{COLOR_LOW_END}"/>
    </linearGradient>
    <clipPath id="kira-mark-clip">
      <path clip-rule="evenodd" d="{play_1024} {star_1024}"/>
    </clipPath>
  </defs>
  {bg_rect}
  <g clip-path="url(#kira-mark-clip)">
    <rect x="160" y="100" width="760" height="824" fill="url(#kira-top)"/>
    <path d="{wave_1024}" fill="url(#kira-low)"/>
  </g>
</svg>
'''


def build_macos_dock_svg(size: int = 1024) -> str:
    """
    macOS Big Sur+ / Sequoia Dock icon master:
    824x824 continuous-style rounded squircle centered on 1024x1024 transparent canvas
    with subtle elevation shadow matching native Apple apps.
    """
    inner = build_master_square_svg(size=1024, rounded_radius=0.0)
    # Transform coordinates from 0..1024 into 100..924 (scale 824/1024 = 0.8046875)
    aperture = 256.0 * (72.0 / 108.0)
    offset = (256.0 - aperture) / 2.0
    s = 824.0 / aperture
    tx = 100.0 - offset * s
    ty = 100.0 - offset * s

    play_m = transform_path(PLAY_OUTER_256, s, tx, ty)
    star_m = transform_path(STAR_CCW_256, s, tx, ty)
    wave_m = transform_path(LOWER_WAVE_256, s, tx, ty)

    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" width="{size}" height="{size}">
  <defs>
    <filter id="mac-shadow" x="-10%" y="-10%" width="120%" height="125%">
      <feDropShadow dx="0" dy="18" stdDeviation="20" flood-color="#0A1A3A" flood-opacity="0.24"/>
    </filter>
    <linearGradient id="mac-bg" x1="150" y1="120" x2="880" y2="900" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_BG_START}"/>
      <stop offset="100%" stop-color="{COLOR_BG_END}"/>
    </linearGradient>
    <linearGradient id="mac-top" x1="300" y1="230" x2="840" y2="570" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_TOP_START}"/>
      <stop offset="100%" stop-color="{COLOR_TOP_END}"/>
    </linearGradient>
    <linearGradient id="mac-low" x1="300" y1="500" x2="840" y2="800" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_LOW_START}"/>
      <stop offset="100%" stop-color="{COLOR_LOW_END}"/>
    </linearGradient>
    <clipPath id="mac-mark-clip">
      <path clip-rule="evenodd" d="{play_m} {star_m}"/>
    </clipPath>
  </defs>
  <rect x="100" y="100" width="824" height="824" rx="185" fill="url(#mac-bg)" filter="url(#mac-shadow)"/>
  <rect x="100.5" y="100.5" width="823" height="823" rx="184.5" fill="none" stroke="#D5E3F8" stroke-width="2" opacity="0.8"/>
  <g clip-path="url(#mac-mark-clip)">
    <rect x="200" y="160" width="660" height="700" fill="url(#mac-top)"/>
    <path d="{wave_m}" fill="url(#mac-low)"/>
  </g>
</svg>
'''


def build_adaptive_foreground_svg() -> str:
    """108x108 transparent foreground SVG strictly inside the 66x66 safe circle."""
    s = 108.0 / 256.0
    play_108 = transform_path(PLAY_OUTER_256, s)
    star_108 = transform_path(STAR_CCW_256, s)
    wave_108 = transform_path(LOWER_WAVE_256, s)

    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="108" height="108" role="img" aria-labelledby="kira-fg-title">
  <title id="kira-fg-title">KiraStream Adaptive Icon Foreground</title>
  <defs>
    <linearGradient id="fg-top" x1="35.44" y1="29.53" x2="82.69" y2="59.06" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_TOP_START}"/>
      <stop offset="100%" stop-color="{COLOR_TOP_END}"/>
    </linearGradient>
    <linearGradient id="fg-low" x1="35.44" y1="53.16" x2="82.69" y2="79.31" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_LOW_START}"/>
      <stop offset="100%" stop-color="{COLOR_LOW_END}"/>
    </linearGradient>
    <clipPath id="fg-clip">
      <path clip-rule="evenodd" d="{play_108} {star_108}"/>
    </clipPath>
  </defs>
  <g clip-path="url(#fg-clip)">
    <rect x="29.53" y="25.31" width="59.06" height="59.06" fill="url(#fg-top)"/>
    <path d="{wave_108}" fill="url(#fg-low)"/>
  </g>
</svg>
'''


def build_monochrome_svg() -> str:
    """108x108 single-color monochrome SVG for Android 13+ Material You & template icons."""
    s = 108.0 / 256.0
    play_108 = transform_path(PLAY_OUTER_256, s)
    star_108 = transform_path(STAR_CCW_256, s)

    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="108" height="108" role="img" aria-labelledby="kira-mono-title">
  <title id="kira-mono-title">KiraStream Monochrome Icon</title>
  <path fill="#000000" fill-rule="evenodd" d="{play_108} {star_108}"/>
</svg>
'''


def build_round_svg(size: int = 1024) -> str:
    """Circular clipped icon for Android legacy ic_launcher_round.png."""
    aperture = 256.0 * (72.0 / 108.0)
    offset = (256.0 - aperture) / 2.0
    s = 1024.0 / aperture
    tx = -offset * s
    ty = -offset * s

    play_1024 = transform_path(PLAY_OUTER_256, s, tx, ty)
    star_1024 = transform_path(STAR_CCW_256, s, tx, ty)
    wave_1024 = transform_path(LOWER_WAVE_256, s, tx, ty)

    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" width="{size}" height="{size}">
  <defs>
    <linearGradient id="rnd-bg" x1="64" y1="40" x2="960" y2="984" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_BG_START}"/>
      <stop offset="100%" stop-color="{COLOR_BG_END}"/>
    </linearGradient>
    <linearGradient id="rnd-top" x1="248" y1="164" x2="920" y2="584" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_TOP_START}"/>
      <stop offset="100%" stop-color="{COLOR_TOP_END}"/>
    </linearGradient>
    <linearGradient id="rnd-low" x1="248" y1="500" x2="920" y2="872" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="{COLOR_LOW_START}"/>
      <stop offset="100%" stop-color="{COLOR_LOW_END}"/>
    </linearGradient>
    <clipPath id="rnd-mark-clip">
      <path clip-rule="evenodd" d="{play_1024} {star_1024}"/>
    </clipPath>
  </defs>
  <circle cx="512" cy="512" r="512" fill="url(#rnd-bg)"/>
  <g clip-path="url(#rnd-mark-clip)">
    <rect x="160" y="100" width="760" height="824" fill="url(#rnd-top)"/>
    <path d="{wave_1024}" fill="url(#rnd-low)"/>
  </g>
</svg>
'''


# =============================================================================
# 2. Android VectorDrawable XML Generators
# =============================================================================
def build_android_background_xml() -> str:
    return f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:startX="6.75"
                android:startY="4.22"
                android:endX="101.25"
                android:endY="103.78"
                android:type="linear">
                <item android:color="{COLOR_BG_START}" android:offset="0.0" />
                <item android:color="{COLOR_BG_END}" android:offset="1.0" />
            </gradient>
        </aapt:attr>
    </path>
</vector>
'''


def build_android_foreground_xml() -> str:
    """
    Pure VectorDrawable foreground using opposite-winding outer+star <clip-path>
    (outer clockwise + inner counter-clockwise => works identically under nonZero & evenOdd
    across every Android OEM on API 26+).
    """
    s = 108.0 / 256.0
    play_108 = transform_path(PLAY_OUTER_256, s)
    star_108 = transform_path(STAR_CCW_256, s)
    wave_108 = transform_path(LOWER_WAVE_256, s)

    return f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group>
        <clip-path android:pathData="{play_108} {star_108}" />
        <path android:pathData="M29.53,25.31h59.06v59.06h-59.06z">
            <aapt:attr name="android:fillColor">
                <gradient
                    android:startX="35.44"
                    android:startY="29.53"
                    android:endX="82.69"
                    android:endY="59.06"
                    android:type="linear">
                    <item android:color="{COLOR_TOP_START}" android:offset="0.0" />
                    <item android:color="{COLOR_TOP_END}" android:offset="1.0" />
                </gradient>
            </aapt:attr>
        </path>
        <path android:pathData="{wave_108}">
            <aapt:attr name="android:fillColor">
                <gradient
                    android:startX="35.44"
                    android:startY="53.16"
                    android:endX="82.69"
                    android:endY="79.31"
                    android:type="linear">
                    <item android:color="{COLOR_LOW_START}" android:offset="0.0" />
                    <item android:color="{COLOR_LOW_END}" android:offset="1.0" />
                </gradient>
            </aapt:attr>
        </path>
    </group>
</vector>
'''


def build_android_monochrome_xml() -> str:
    s = 108.0 / 256.0
    play_108 = transform_path(PLAY_OUTER_256, s)
    star_108 = transform_path(STAR_CCW_256, s)

    return f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:fillColor="#FFFFFFFF"
        android:fillType="evenOdd"
        android:pathData="{play_108} {star_108}" />
</vector>
'''


def build_android_adaptive_icon_xml() -> str:
    return '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
'''


# =============================================================================
# 3. Rasterization & Multi-Platform Packaging Helpers (macOS native + fallback)
# =============================================================================
def rasterize_svg(svg_path: Path, png_out: Path, size: int) -> None:
    """Render an SVG file (whose width/height should match `size`) to a PNG."""
    png_out.parent.mkdir(parents=True, exist_ok=True)
    if shutil.which("rsvg-convert"):
        subprocess.run(
            ["rsvg-convert", "-w", str(size), "-h", str(size), str(svg_path), "-o", str(png_out)],
            check=True,
        )
        return
    if shutil.which("resvg"):
        subprocess.run(
            ["resvg", "-w", str(size), "-h", str(size), str(svg_path), str(png_out)],
            check=True,
        )
        return
    if shutil.which("qlmanage"):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            tmp_svg = tmp_dir / "render.svg"
            raw = svg_path.read_text(encoding="utf-8")
            # Ensure width/height match requested pixel size so qlmanage renders edge-to-edge
            raw = raw.replace('width="1024" height="1024"', f'width="{size}" height="{size}"')
            tmp_svg.write_text(raw, encoding="utf-8")
            subprocess.run(
                ["qlmanage", "-t", "-s", str(size), "-o", str(tmp_dir), str(tmp_svg)],
                check=True,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            rendered = tmp_dir / "render.svg.png"
            if not rendered.exists():
                raise RuntimeError(f"qlmanage did not produce {rendered}")
            shutil.copy2(rendered, png_out)
            return
    raise RuntimeError("No SVG rasterizer found (need qlmanage on macOS, or rsvg-convert / resvg).")


def resize_png(src_png: Path, dst_png: Path, size: int) -> None:
    dst_png.parent.mkdir(parents=True, exist_ok=True)
    if shutil.which("sips"):
        subprocess.run(
            ["sips", "-z", str(size), str(size), str(src_png), "--out", str(dst_png)],
            check=True,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return
    raise RuntimeError("sips is required to resize PNGs when rsvg-convert/resvg is unavailable.")


def strip_png_alpha_to_rgb(src_png: Path, dst_png: Path) -> None:
    """
    Convert an RGBA PNG to opaque 8-bit RGB PNG (required for Apple iOS App Store 1024x1024 icons).
    Pure Python stdlib PNG decoder/encoder for RGBA/RGB 8-bit non-interlaced PNGs.
    """
    data = src_png.read_bytes()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"{src_png} is not a valid PNG")

    pos = 8
    width = height = bit_depth = color_type = 0
    idat_chunks: list[bytes] = []
    while pos < len(data):
        length = struct.unpack(">I", data[pos : pos + 4])[0]
        ctype = data[pos + 4 : pos + 8]
        chunk = data[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type = struct.unpack(">IIBB", chunk[:10])
        elif ctype == b"IDAT":
            idat_chunks.append(chunk)
        elif ctype == b"IEND":
            break

    if color_type == 2 and bit_depth == 8:
        dst_png.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src_png, dst_png)
        return
    if color_type != 6 or bit_depth != 8:
        raise RuntimeError(f"Unsupported PNG format (color_type={color_type}, bit_depth={bit_depth})")

    raw = zlib.decompress(b"".join(idat_chunks))
    bpp = 4
    stride = width * bpp
    recon = bytearray(height * stride)

    def paeth(a: int, b: int, c: int) -> int:
        p = a + b - c
        pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
        if pa <= pb and pa <= pc:
            return a
        return b if pb <= pc else c

    for y in range(height):
        ftype = raw[y * (stride + 1)]
        row_in = raw[y * (stride + 1) + 1 : (y + 1) * (stride + 1)]
        row_out = y * stride
        prev_out = (y - 1) * stride
        for x in range(stride):
            val = row_in[x]
            left = recon[row_out + x - bpp] if x >= bpp else 0
            up = recon[prev_out + x] if y > 0 else 0
            up_left = recon[prev_out + x - bpp] if (y > 0 and x >= bpp) else 0
            if ftype == 0:
                recon[row_out + x] = val
            elif ftype == 1:
                recon[row_out + x] = (val + left) & 0xFF
            elif ftype == 2:
                recon[row_out + x] = (val + up) & 0xFF
            elif ftype == 3:
                recon[row_out + x] = (val + ((left + up) >> 1)) & 0xFF
            elif ftype == 4:
                recon[row_out + x] = (val + paeth(left, up, up_left)) & 0xFF
            else:
                raise RuntimeError(f"Unsupported PNG filter {ftype}")

    rgb_raw = bytearray()
    for y in range(height):
        rgb_raw.append(0)  # filter None
        base = y * stride
        for x in range(0, stride, 4):
            r, g, b, a = recon[base + x : base + x + 4]
            if a < 255:
                # Composite over white
                r = (r * a + 255 * (255 - a)) // 255
                g = (g * a + 255 * (255 - a)) // 255
                b = (b * a + 255 * (255 - a)) // 255
            rgb_raw.extend((r, g, b))

    def png_chunk(ctype: bytes, payload: bytes) -> bytes:
        crc = zlib.crc32(ctype + payload) & 0xFFFFFFFF
        return struct.pack(">I", len(payload)) + ctype + payload + struct.pack(">I", crc)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    out = b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", ihdr) + png_chunk(b"IDAT", zlib.compress(bytes(rgb_raw), 9)) + png_chunk(b"IEND", b"")
    dst_png.parent.mkdir(parents=True, exist_ok=True)
    dst_png.write_bytes(out)


def build_ico(png_by_size: dict[int, Path], ico_out: Path) -> None:
    """Pack multi-resolution PNG-compressed Windows .ico file (stdlib only)."""
    sizes = sorted(png_by_size.keys())
    images = [(sz, png_by_size[sz].read_bytes()) for sz in sizes]
    header = struct.pack("<HHH", 0, 1, len(images))
    offset = 6 + 16 * len(images)
    entries = bytearray()
    payload = bytearray()
    for sz, blob in images:
        dim = 0 if sz >= 256 else sz
        entries.extend(struct.pack("<BBBBHHII", dim, dim, 0, 0, 1, 32, len(blob), offset))
        payload.extend(blob)
        offset += len(blob)
    ico_out.parent.mkdir(parents=True, exist_ok=True)
    ico_out.write_bytes(header + bytes(entries) + bytes(payload))


def build_icns(master_macos_png: Path, icns_out: Path) -> None:
    """Build multi-resolution macOS .icns using Apple's official iconutil."""
    if not shutil.which("iconutil"):
        print("WARN: iconutil not found; skipping .icns generation", file=sys.stderr)
        return
    specs = [
        ("icon_16x16.png", 16),
        ("icon_16x16@2x.png", 32),
        ("icon_32x32.png", 32),
        ("icon_32x32@2x.png", 64),
        ("icon_128x128.png", 128),
        ("icon_128x128@2x.png", 256),
        ("icon_256x256.png", 256),
        ("icon_256x256@2x.png", 512),
        ("icon_512x512.png", 512),
        ("icon_512x512@2x.png", 1024),
    ]
    with tempfile.TemporaryDirectory() as tmp:
        iconset = Path(tmp) / "KiraStream.iconset"
        iconset.mkdir()
        for fname, px in specs:
            dst = iconset / fname
            if px == 1024:
                shutil.copy2(master_macos_png, dst)
            else:
                resize_png(master_macos_png, dst, px)
        icns_out.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(["iconutil", "-c", "icns", str(iconset), "-o", str(icns_out)], check=True)


def write_text(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="Sync KiraStream brand icons across all platforms.")
    parser.parse_args()

    # 1. Write Single-Source-of-Truth SVG masters under assets/brand/
    square_svg_path = BRAND_DIR / "kira-icon.svg"
    fg_svg_path = BRAND_DIR / "kira-icon-foreground.svg"
    mono_svg_path = BRAND_DIR / "kira-icon-monochrome.svg"
    favicon_svg = build_master_square_svg(size=512, rounded_radius=220.0)

    write_text(square_svg_path, build_master_square_svg(size=1024, rounded_radius=0.0))
    write_text(fg_svg_path, build_adaptive_foreground_svg())
    write_text(mono_svg_path, build_monochrome_svg())

    # 2. Android VectorDrawable Adaptive Icons (API 26+ including Android 13+ Monochrome)
    write_text(ANDROID_RES / "drawable" / "ic_launcher_background.xml", build_android_background_xml())
    write_text(ANDROID_RES / "drawable" / "ic_launcher_foreground.xml", build_android_foreground_xml())
    write_text(ANDROID_RES / "drawable" / "ic_launcher_monochrome.xml", build_android_monochrome_xml())
    write_text(ANDROID_RES / "mipmap-anydpi-v26" / "ic_launcher.xml", build_android_adaptive_icon_xml())
    write_text(ANDROID_RES / "mipmap-anydpi-v26" / "ic_launcher_round.xml", build_android_adaptive_icon_xml())

    # Remove legacy buggy inset & opaque raster foreground PNGs
    obsolete_inset = ANDROID_RES / "drawable" / "kira_icon_inset.xml"
    if obsolete_inset.exists():
        obsolete_inset.unlink()
    for density in ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"):
        old_fg = ANDROID_RES / f"mipmap-{density}" / "ic_launcher_foreground.png"
        if old_fg.exists():
            old_fg.unlink()

    # 3. Rasterize canonical 1024px masters into temporary working files & fan out
    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        square_1024_png = tmp_dir / "square-1024.png"
        rounded_1024_svg = tmp_dir / "rounded-1024.svg"
        rounded_1024_png = tmp_dir / "rounded-1024.png"
        round_1024_svg = tmp_dir / "round-1024.svg"
        round_1024_png = tmp_dir / "round-1024.png"
        macos_1024_svg = tmp_dir / "macos-1024.svg"
        macos_1024_png = tmp_dir / "macos-1024.png"

        rounded_1024_svg.write_text(build_master_square_svg(size=1024, rounded_radius=225.0), encoding="utf-8")
        round_1024_svg.write_text(build_round_svg(size=1024), encoding="utf-8")
        macos_1024_svg.write_text(build_macos_dock_svg(size=1024), encoding="utf-8")

        rasterize_svg(square_svg_path, square_1024_png, 1024)
        rasterize_svg(rounded_1024_svg, rounded_1024_png, 1024)
        rasterize_svg(round_1024_svg, round_1024_png, 1024)
        rasterize_svg(macos_1024_svg, macos_1024_png, 1024)

        # 3a. Android legacy mipmap fallback PNGs (rounded squircle + circular roundIcon)
        android_densities = {
            "mdpi": 48,
            "hdpi": 72,
            "xhdpi": 96,
            "xxhdpi": 144,
            "xxxhdpi": 192,
        }
        for density, px in android_densities.items():
            resize_png(rounded_1024_png, ANDROID_RES / f"mipmap-{density}" / "ic_launcher.png", px)
            resize_png(round_1024_png, ANDROID_RES / f"mipmap-{density}" / "ic_launcher_round.png", px)

        # 3b. Desktop (Electron): favicon.svg + resources/{icon.png, icon.icns, icon.ico}
        write_text(DESKTOP_DIR / "public" / "favicon.svg", favicon_svg)
        desktop_resources = DESKTOP_DIR / "resources"
        desktop_resources.mkdir(parents=True, exist_ok=True)
        shutil.copy2(macos_1024_png, desktop_resources / "icon.png")
        build_icns(macos_1024_png, desktop_resources / "icon.icns")

        ico_pngs: dict[int, Path] = {}
        for sz in (16, 24, 32, 48, 64, 128, 256):
            p = tmp_dir / f"win-{sz}.png"
            resize_png(rounded_1024_png, p, sz)
            ico_pngs[sz] = p
        build_ico(ico_pngs, desktop_resources / "icon.ico")

        # 3c. Admin (Web): favicon.svg
        write_text(ADMIN_DIR / "public" / "favicon.svg", favicon_svg)

        # 3d. iOS & Web reserved multi-platform exports under assets/brand/exports/
        strip_png_alpha_to_rgb(square_1024_png, EXPORTS_DIR / "ios" / "AppIcon-1024.png")
        write_text(EXPORTS_DIR / "web" / "favicon.svg", favicon_svg)
        resize_png(square_1024_png, EXPORTS_DIR / "web" / "apple-touch-icon.png", 180)
        resize_png(rounded_1024_png, EXPORTS_DIR / "web" / "icon-192.png", 192)
        resize_png(rounded_1024_png, EXPORTS_DIR / "web" / "icon-512.png", 512)

    print("Synced KiraStream brand icons across Android, Desktop, Admin, iOS, and Web.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
