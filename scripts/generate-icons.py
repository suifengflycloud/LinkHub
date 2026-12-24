#!/usr/bin/env python3
"""
Generates high-resolution cross-platform Tauri 2 desktop icons (.png, .ico, .icns)
for LinkHub using 4x supersampled anti-aliased rendering.
"""
import io
import math
import os
import struct
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
ICONS_DIR = ROOT / "desktop" / "src-tauri" / "icons"
ICONS_DIR.mkdir(parents=True, exist_ok=True)


def render_master_icon(size: int = 1024) -> Image.Image:
    # Supersample at 2x for razor-sharp edges
    s = size * 2
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))

    # 1. Obsidian vertical gradient background inside macOS-style squircle
    pad = int(s * 0.065)
    radius = int(s * 0.225)
    bg = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    px = bg.load()
    top_rgb = (24, 32, 46)
    bot_rgb = (10, 13, 20)
    for y in range(s):
        t = y / (s - 1)
        r = int(top_rgb[0] + (bot_rgb[0] - top_rgb[0]) * t)
        g = int(top_rgb[1] + (bot_rgb[1] - top_rgb[1]) * t)
        b = int(top_rgb[2] + (bot_rgb[2] - top_rgb[2]) * t)
        for x in range(s):
            px[x, y] = (r, g, b, 255)

    # Subtle radial ice-blue ambient glow near top-center
    glow = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    gdraw = ImageDraw.Draw(glow)
    gdraw.ellipse(
        [int(s * 0.15), int(-s * 0.12), int(s * 0.85), int(s * 0.58)],
        fill=(56, 189, 248, 38),
    )
    glow = glow.filter(ImageFilter.GaussianBlur(radius=int(s * 0.12)))
    bg = Image.alpha_composite(bg, glow)

    # Squircle mask
    mask = Image.new("L", (s, s), 0)
    mdraw = ImageDraw.Draw(mask)
    mdraw.rounded_rectangle([pad, pad, s - pad, s - pad], radius=radius, fill=255)

    img.paste(bg, (0, 0), mask)

    # Crisp specular rim stroke
    rim = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    rdraw = ImageDraw.Draw(rim)
    stroke_w = max(4, int(s * 0.008))
    rdraw.rounded_rectangle(
        [pad + stroke_w // 2, pad + stroke_w // 2, s - pad - stroke_w // 2, s - pad - stroke_w // 2],
        radius=radius,
        outline=(148, 185, 225, 58),
        width=stroke_w,
    )
    img = Image.alpha_composite(img, rim)

    # 2. Geometric Interlocking Link Emblem (rotated 45 deg, machined dual capsule links)
    emblem_layer = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    edraw = ImageDraw.Draw(emblem_layer)

    def draw_capsule_outline(draw_obj, cx, cy, half_len, half_h, thickness, color):
        box = [cx - half_len, cy - half_h, cx + half_len, cy + half_h]
        draw_obj.rounded_rectangle(box, radius=half_h, outline=color, width=thickness)

    cx, cy = s // 2, s // 2
    shift = int(s * 0.095)
    half_len = int(s * 0.185)
    half_h = int(s * 0.105)
    thick = int(s * 0.044)

    # Upper-right link (cerulean -> ice)
    link_canvas = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    ldraw = ImageDraw.Draw(link_canvas)
    draw_capsule_outline(ldraw, cx - shift, cy, half_len, half_h, thick, (56, 189, 248, 255))
    draw_capsule_outline(ldraw, cx + shift, cy, half_len, half_h, thick, (224, 242, 254, 255))

    # Hub node accents at link centers
    dot_r = int(s * 0.026)
    ldraw.ellipse([cx - shift - dot_r, cy - dot_r, cx - shift + dot_r, cy + dot_r], fill=(125, 211, 252, 255))
    ldraw.ellipse([cx + shift - dot_r, cy - dot_r, cx + shift + dot_r, cy + dot_r], fill=(2, 132, 199, 255))

    # Rotate -42 degrees for crisp dynamic link mark
    rotated = link_canvas.rotate(-42, resample=Image.Resampling.BICUBIC, expand=False)

    # Soft shadow under emblem
    shadow_alpha = rotated.split()[3]
    shadow = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    shadow_fill = Image.new("RGBA", (s, s), (0, 0, 0, 145))
    shadow.paste(shadow_fill, (0, int(s * 0.018)), shadow_alpha)
    shadow = shadow.filter(ImageFilter.GaussianBlur(radius=int(s * 0.02)))

    img = Image.alpha_composite(img, shadow)
    img = Image.alpha_composite(img, rotated)

    return img.resize((size, size), Image.Resampling.LANCZOS)


def write_icns(master: Image.Image, target_path: Path) -> None:
    # Apple ICNS format with embedded PNG chunks (supported macOS 10.7+ and Tauri bundler)
    chunks = [
        (b"ic07", 128),
        (b"ic08", 256),
        (b"ic09", 512),
        (b"ic10", 1024),
    ]
    payload = bytearray()
    for tag, px_size in chunks:
        buf = io.BytesIO()
        master.resize((px_size, px_size), Image.Resampling.LANCZOS).save(buf, format="PNG")
        png_bytes = buf.getvalue()
        payload.extend(tag)
        payload.extend(struct.pack(">I", 8 + len(png_bytes)))
        payload.extend(png_bytes)

    total_len = 8 + len(payload)
    with open(target_path, "wb") as f:
        f.write(b"icns")
        f.write(struct.pack(">I", total_len))
        f.write(payload)


def main() -> None:
    master = render_master_icon(1024)

    png_targets = {
        "32x32.png": 32,
        "128x128.png": 128,
        "128x128@2x.png": 256,
        "icon.png": 512,
    }
    for filename, sz in png_targets.items():
        master.resize((sz, sz), Image.Resampling.LANCZOS).save(ICONS_DIR / filename, format="PNG")

    master.save(
        ICONS_DIR / "icon.ico",
        format="ICO",
        sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)],
    )
    write_icns(master, ICONS_DIR / "icon.icns")

    print("Generated Tauri icons in", ICONS_DIR)
    for p in sorted(ICONS_DIR.iterdir()):
        print(f"  - {p.name} ({p.stat().st_size:,} bytes)")


if __name__ == "__main__":
    main()
