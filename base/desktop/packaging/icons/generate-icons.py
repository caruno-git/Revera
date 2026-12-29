#!/usr/bin/env python3
"""Generate crisp native Revera Desktop application icons (.png, .ico, and macOS iconset prep)
from the official Revera SVG monogram (base/desktop/src/main/resources/icons/revera_logo.svg).
"""

from __future__ import annotations

import pathlib
import re
import sys
from PIL import Image, ImageDraw, ImageFilter

REPO_DESKTOP_DIR = pathlib.Path(__file__).resolve().parents[2]
SVG_PATH = REPO_DESKTOP_DIR / "src" / "main" / "resources" / "icons" / "revera_logo.svg"
OUT_DIR = pathlib.Path(__file__).resolve().parent
ICO_SIZES = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)]


def parse_svg_subpaths(svg_text: str) -> list[list[tuple[float, float]]]:
    match = re.search(r'd="([^"]+)"', svg_text)
    if not match:
        raise ValueError(f"Could not find path data in {SVG_PATH}")
    d = match.group(1)
    subpaths: list[list[tuple[float, float]]] = []
    current: list[tuple[float, float]] = []
    for token in re.findall(r"[MLZ]|-?\d+(?:\.\d+)?", d):
        if token == "M":
            if current:
                subpaths.append(current)
            current = []
        elif token == "L":
            continue
        elif token == "Z":
            if current:
                subpaths.append(current)
                current = []
        else:
            current.append(float(token))  # type: ignore[arg-type]
    if current:
        subpaths.append(current)

    polygons: list[list[tuple[float, float]]] = []
    for raw in subpaths:
        coords: list[tuple[float, float]] = []
        nums = raw  # type: ignore[assignment]
        for idx in range(0, len(nums) - 1, 2):
            coords.append((float(nums[idx]), float(nums[idx + 1])))
        if len(coords) >= 3:
            polygons.append(coords)
    return polygons


def render_master_icon(size: int = 1024) -> Image.Image:
    svg_text = SVG_PATH.read_text(encoding="utf-8")
    subpaths = parse_svg_subpaths(svg_text)
    if not subpaths:
        raise ValueError("No polygon subpaths found in revera_logo.svg")

    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    margin = int(size * 0.045)
    radius = int(size * 0.225)
    box = [margin, margin, size - margin, size - margin]

    # Rounded obsidian squircle mask
    mask = Image.new("L", (size, size), 0)
    mask_draw = ImageDraw.Draw(mask)
    mask_draw.rounded_rectangle(box, radius=radius, fill=255)

    # Layered obsidian-to-emerald ambient background
    bg = Image.new("RGBA", (size, size), (12, 13, 18, 255))
    glow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    glow_draw = ImageDraw.Draw(glow)
    glow_draw.ellipse(
        [int(size * -0.10), int(size * -0.15), int(size * 0.88), int(size * 0.80)],
        fill=(29, 185, 84, 72),
    )
    glow_draw.ellipse(
        [int(size * 0.30), int(size * 0.35), int(size * 1.15), int(size * 1.15)],
        fill=(18, 86, 56, 56),
    )
    glow = glow.filter(ImageFilter.GaussianBlur(radius=int(size * 0.14)))
    bg = Image.alpha_composite(bg, glow)
    img.paste(bg, (0, 0), mask)

    # Subtle metallic inner border ring
    ring = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    ring_draw = ImageDraw.Draw(ring)
    ring_draw.rounded_rectangle(
        [margin + 3, margin + 3, size - margin - 3, size - margin - 3],
        radius=radius - 3,
        outline=(255, 255, 255, 34),
        width=max(2, size // 180),
    )
    img = Image.alpha_composite(img, ring)

    # Rasterize SVG even-odd monogram (viewBox="26 26 56 56")
    glyph_mask = Image.new("L", (size, size), 0)
    glyph_draw = ImageDraw.Draw(glyph_mask)
    pad = size * 0.165
    scale = (size - 2.0 * pad) / 56.0

    def map_pt(pt: tuple[float, float]) -> tuple[float, float]:
        return ((pt[0] - 26.0) * scale + pad, (pt[1] - 26.0) * scale + pad)

    # First subpath is outer silhouette; subsequent subpaths are even-odd cutouts.
    glyph_draw.polygon([map_pt(p) for p in subpaths[0]], fill=255)
    for cutout in subpaths[1:]:
        glyph_draw.polygon([map_pt(p) for p in cutout], fill=0)

    # Soft drop shadow behind monogram
    shadow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    shadow_alpha = glyph_mask.filter(ImageFilter.GaussianBlur(radius=int(size * 0.025)))
    shadow_layer = Image.new("RGBA", (size, size), (0, 0, 0, 130))
    shadow.paste(shadow_layer, (0, int(size * 0.016)), shadow_alpha)
    img = Image.alpha_composite(img, shadow)

    # Crisp Revera green-to-mint vertical gradient fill for the monogram
    gradient = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    grad_draw = ImageDraw.Draw(gradient)
    top_col = (118, 247, 166)
    bot_col = (29, 185, 84)
    for y in range(size):
        t = max(0.0, min(1.0, (y - size * 0.16) / (size * 0.68)))
        r = int(top_col[0] * (1.0 - t) + bot_col[0] * t)
        g = int(top_col[1] * (1.0 - t) + bot_col[1] * t)
        b = int(top_col[2] * (1.0 - t) + bot_col[2] * t)
        grad_draw.line([(0, y), (size, y)], fill=(r, g, b, 255))

    monogram = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    monogram.paste(gradient, (0, 0), glyph_mask)
    img = Image.alpha_composite(img, monogram)
    return img


def main() -> int:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    master = render_master_icon(1024)

    png_512 = master.resize((512, 512), Image.Resampling.LANCZOS)
    png_path = OUT_DIR / "revera.png"
    png_512.save(png_path, format="PNG", optimize=True)

    ico_path = OUT_DIR / "revera.ico"
    master.save(ico_path, format="ICO", sizes=ICO_SIZES)

    # Also save 128px PNG into classpath resources so the live Compose window icon matches packaging.
    res_icon_dir = REPO_DESKTOP_DIR / "src" / "main" / "resources" / "icons"
    res_icon_dir.mkdir(parents=True, exist_ok=True)
    master.resize((128, 128), Image.Resampling.LANCZOS).save(
        res_icon_dir / "revera_app_128.png",
        format="PNG",
        optimize=True,
    )

    print(f"Generated {png_path}, {ico_path}, and {res_icon_dir / 'revera_app_128.png'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
