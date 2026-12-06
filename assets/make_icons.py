#!/usr/bin/env python3
"""Build BDDM icons from the user's dark-theme artwork.

Crops tightly to the rounded square, makes the outside corners transparent,
and writes:
  - assets/icon.png              master icon, shield and symbols only (1024)
  - sized PNGs under assets/generated/
  - android/.../mipmap-*/ic_launcher.png
  - installer/BDDM.ico           multi-size Windows icon
  - ui/icon.png, ui/icon-32.png  app window / header
  - extension/icons/icon{16,32,48,128}.png
  - icon-preview-*.png           at the repo root (for review; not shipped)
"""

from __future__ import annotations

import io
import struct
import sys
from collections import deque
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[1]
SRC = Path(
    "/cursor/stores/user/grok-bot/agents/49934f04-7389-4e36-aa5b-b72244398341/assets/"
    "2189378ad2c06dc7cec4c8ad91694d2e27e4c4aa07aa35b8ee571f43c94c46a6.jpg"
)
# Tight box around the rounded square in the 1024×1024 source, plus a few
# pixels of the grey background so flood-fill can start outside the icon.
CROP = (244, 221, 782, 790)
BG_TOL = 16.0
FEATHER = 2.0


def flood_alpha(rgb: np.ndarray, tol: float, feather: float) -> np.ndarray:
    h, w, _ = rgb.shape
    # Background is the mid-grey canvas around the rounded square.
    border = np.concatenate(
        [
            rgb[0:6].reshape(-1, 3),
            rgb[-6:].reshape(-1, 3),
            rgb[:, 0:6].reshape(-1, 3),
            rgb[:, -6:].reshape(-1, 3),
        ]
    )
    bg = np.median(border, axis=0).astype(np.float32)
    dist = np.linalg.norm(rgb.astype(np.float32) - bg, axis=2)
    vis = np.zeros((h, w), dtype=bool)
    q: deque[tuple[int, int]] = deque()

    def push(y: int, x: int) -> None:
        if 0 <= y < h and 0 <= x < w and not vis[y, x] and dist[y, x] <= tol:
            vis[y, x] = True
            q.append((y, x))

    for x in range(w):
        push(0, x)
        push(h - 1, x)
    for y in range(h):
        push(y, 0)
        push(y, w - 1)
    while q:
        y, x = q.popleft()
        for dy, dx in ((-1, 0), (1, 0), (0, -1), (0, 1)):
            push(y + dy, x + dx)

    alpha = np.full((h, w), 255, dtype=np.uint8)
    alpha[vis] = 0
    # Soften the anti-aliased rim so leftover grey does not halo.
    if feather > 0:
        ring = np.zeros((h, w), dtype=bool)
        ring[1:, :] |= vis[:-1, :]
        ring[:-1, :] |= vis[1:, :]
        ring[:, 1:] |= vis[:, :-1]
        ring[:, :-1] |= vis[:, 1:]
        ring &= ~vis
        for y, x in zip(*np.where(ring)):
            # Map colour distance just above the flood threshold to 0–255.
            t = (dist[y, x] - tol) / max(feather, 0.5)
            t = 0.0 if t < 0 else 1.0 if t > 1 else t
            alpha[y, x] = int(round(t * 255))
    return alpha


def to_square(im: Image.Image, margin: int = 2) -> Image.Image:
    a = np.array(im)
    opaque = a[:, :, 3] > 8
    ys, xs = np.where(opaque)
    if len(xs) == 0:
        return im
    x0, x1 = int(xs.min()), int(xs.max()) + 1
    y0, y1 = int(ys.min()), int(ys.max()) + 1
    cropped = im.crop((x0, y0, x1, y1))
    cw, ch = cropped.size
    side = max(cw, ch) + margin * 2
    out = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    out.paste(cropped, ((side - cw) // 2, (side - ch) // 2), cropped)
    return out


def resize(im: Image.Image, size: int) -> Image.Image:
    if im.size == (size, size):
        return im.copy()
    return im.resize((size, size), Image.Resampling.LANCZOS)


def make_full(src: Image.Image) -> Image.Image:
    crop = src.crop(CROP).convert("RGB")
    rgb = np.array(crop)
    alpha = flood_alpha(rgb, BG_TOL, FEATHER)
    rgba = np.dstack([rgb, alpha])
    return to_square(Image.fromarray(rgba, "RGBA"))


def text_top(full: Image.Image) -> int:
    """First row of the 'BDDM' wordmark, in the square full-icon image."""
    a = np.array(full)
    rgb, alpha = a[:, :, :3], a[:, :, 3]
    br = rgb.mean(axis=2)
    chroma = rgb.max(axis=2).astype(int) - rgb.min(axis=2).astype(int)
    white = (br > 180) & (chroma < 50) & (alpha > 128)
    # The wordmark is the wide white band in the lower half.
    h = full.size[1]
    counts = white.sum(axis=1)
    rows = np.where((counts > 40) & (np.arange(h) > h * 0.55))[0]
    if len(rows) == 0:
        raise SystemExit("could not find the BDDM wordmark in the icon")
    return int(rows[0])


def body_color(full: Image.Image, text_y: int) -> tuple[int, int, int]:
    a = np.array(full)
    h, w, _ = a.shape
    # A quiet band between the shield point and the wordmark.
    y0 = max(0, text_y - 40)
    y1 = max(y0 + 4, text_y - 8)
    band = a[y0:y1, w // 3 : 2 * w // 3]
    keep = band[:, :, 3] > 200
    # Prefer the dark fill, not any leftover glow.
    dark = keep & (band[:, :, :3].mean(axis=2) < 50)
    sample = band[:, :, :3][dark] if dark.any() else band[:, :, :3][keep]
    med = np.median(sample, axis=0)
    return tuple(int(x) for x in med)


def bg_gradient(full: Image.Image) -> tuple[float, float, np.ndarray]:
    """Fit the icon's quiet background (a slight vertical gradient) per channel."""
    a = np.array(full).astype(np.float32)
    h = a.shape[0]
    ys = np.arange(80, h - 80)
    strip = np.median(a[80 : h - 80, 100:130, :3], axis=1)  # left margin, no shield
    coef = np.stack([np.polyfit(ys, strip[:, c], 1) for c in range(3)])
    return coef  # type: ignore[return-value]


def grad_at(coef: np.ndarray, y: np.ndarray) -> np.ndarray:
    return np.stack([coef[c, 0] * y + coef[c, 1] for c in range(3)], axis=-1)


# Region of the full icon that holds the shield and its glow (above the wordmark).
SHIELD_BOX = (120, 30, 905, 782)
SYMBOL_FILL = 0.86  # shield height as a share of the icon height


def make_symbol(full: Image.Image) -> Image.Image:
    """Rounded square with only the shield and symbols, enlarged to fill it.

    The artwork comes from the shield area of the original icon, so the
    wordmark is never part of the result. The original background is a faint
    vertical gradient; it is subtracted from the crop and re-added on a fresh
    gradient so no rectangle edge shows after the shield is moved and scaled.
    """
    w, h = full.size
    coef = bg_gradient(full)
    x0, y0, x1, y1 = SHIELD_BOX
    src = np.array(full).astype(np.float32)
    crop = src[y0:y1, x0:x1, :3]
    cy = np.arange(y0, y1, dtype=np.float32)
    resid = crop - grad_at(coef, cy)[:, None, :]
    # Fade the last rows so any glow of the wordmark below can never leak in.
    fade = np.ones(y1 - y0, dtype=np.float32)
    n = 30
    fade[-n:] = np.linspace(1, 0, n)
    resid *= fade[:, None, None]

    # Shield outline bounds (bright blue edge) inside the crop to size it.
    blue = (crop[:, :, 2] > 140) & (crop[:, :, 2] > crop[:, :, 0] + 40)
    ys, xs = np.where(blue)
    sx0, sx1, sy0, sy1 = xs.min(), xs.max() + 1, ys.min(), ys.max() + 1
    scale = SYMBOL_FILL * h / (sy1 - sy0)
    cw, ch = x1 - x0, y1 - y0
    nw, nh = int(round(cw * scale)), int(round(ch * scale))
    # Scale each channel residual (signed) with LANCZOS via 16-bit-ish float images.
    chans = []
    for c in range(3):
        im = Image.fromarray(np.ascontiguousarray(resid[:, :, c], dtype=np.float32))
        chans.append(np.array(im.resize((nw, nh), Image.Resampling.LANCZOS)))
    scaled = np.stack(chans, axis=-1)

    # Place so the shield outline is centred horizontally, and vertically.
    cx_src = (sx0 + sx1) / 2 * scale
    cy_src = (sy0 + sy1) / 2 * scale
    px = int(round(w / 2 - cx_src))
    py = int(round(h / 2 - cy_src))
    canvas = np.zeros((h, w, 3), dtype=np.float32)
    # Paste (clipped to the canvas).
    dx0, dy0 = max(px, 0), max(py, 0)
    dx1, dy1 = min(px + nw, w), min(py + nh, h)
    canvas[dy0:dy1, dx0:dx1] = scaled[dy0 - py : dy1 - py, dx0 - px : dx1 - px]
    base = grad_at(coef, np.arange(h, dtype=np.float32))[:, None, :]
    rgb = np.clip(base + canvas, 0, 255).astype(np.uint8)
    alpha = np.array(full)[:, :, 3]
    return Image.fromarray(np.dstack([rgb, alpha]), "RGBA")


def save_ico(path: Path, images: list[Image.Image]) -> None:
    images = list(images)
    n = len(images)
    payloads = []
    for im in images:
        buf = io.BytesIO()
        im.save(buf, format="PNG")
        payloads.append(buf.getvalue())
    offset = 6 + 16 * n
    header = struct.pack("<HHH", 0, 1, n)
    entries = b""
    for im, data in zip(images, payloads):
        w, h = im.size
        entries += struct.pack(
            "<BBBBHHII",
            0 if w >= 256 else w,
            0 if h >= 256 else h,
            0,
            0,
            1,
            32,
            len(data),
            offset,
        )
        offset += len(data)
    path.write_bytes(header + entries + b"".join(payloads))


def contact_sheet(pairs: list[tuple[str, Image.Image]], dest: Path, bg: tuple[int, int, int]) -> None:
    pad, label_h, cell = 24, 28, 280
    cols = 4
    rows = (len(pairs) + cols - 1) // cols
    sheet = Image.new("RGB", (pad + cols * (cell + pad), pad + rows * (cell + label_h + pad)), bg)
    draw = ImageDraw.Draw(sheet)
    try:
        font = ImageFont.truetype("DejaVuSans.ttf", 16)
    except OSError:
        font = ImageFont.load_default()
    fill = (20, 20, 20) if bg[0] > 128 else (230, 230, 230)
    for i, (name, im) in enumerate(pairs):
        r, c = divmod(i, cols)
        x = pad + c * (cell + pad)
        y = pad + r * (cell + label_h + pad)
        # Checkerboard so transparency is visible, then the icon centered.
        tile = 8
        for yy in range(y, y + cell, tile):
            for xx in range(x, x + cell, tile):
                shade = 200 if bg[0] > 128 else 50
                alt = 230 if bg[0] > 128 else 70
                color = (shade, shade, shade) if ((xx // tile) + (yy // tile)) % 2 == 0 else (alt, alt, alt)
                draw.rectangle([xx, yy, min(xx + tile, x + cell) - 1, min(yy + tile, y + cell) - 1], fill=color)
        shown = im if im.size[0] <= cell else resize(im, cell)
        px = x + (cell - shown.size[0]) // 2
        py = y + (cell - shown.size[1]) // 2
        sheet.paste(shown, (px, py), shown)
        draw.text((x, y + cell + 4), name, fill=fill, font=font)
    sheet.save(dest)


def main() -> int:
    if not SRC.is_file():
        print("missing source artwork:", SRC, file=sys.stderr)
        return 1
    src = Image.open(SRC).convert("RGB")
    # The original artwork (with the wordmark) is only used to cut out the
    # shield. Every shipped icon is the symbol-only design.
    master = make_symbol(resize(make_full(src), 1024))
    (ROOT / "assets").mkdir(exist_ok=True)
    master.save(ROOT / "assets" / "icon.png", format="PNG")

    sizes = (256, 128, 96, 64, 48, 32, 24, 16)
    sized = {n: resize(master, n) for n in sizes}
    gen = ROOT / "assets" / "generated"
    gen.mkdir(exist_ok=True)
    for n in sizes:
        sized[n].save(gen / f"icon-{n}.png")

    save_ico(ROOT / "installer" / "BDDM.ico", [sized[n] for n in sizes])

    (ROOT / "ui").mkdir(exist_ok=True)
    sized[128].save(ROOT / "ui" / "icon.png")
    sized[32].save(ROOT / "ui" / "icon-32.png")

    ext = ROOT / "extension" / "icons"
    ext.mkdir(parents=True, exist_ok=True)
    for n in (16, 32, 48, 128):
        sized[n].save(ext / f"icon{n}.png")

    # Android launcher icons (legacy mipmaps, same rounded-square artwork).
    res = ROOT / "android" / "app" / "src" / "main" / "res"
    for d, n in (("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        resize(master, n).save(res / f"mipmap-{d}" / "ic_launcher.png")

    # Previews at the repo root for review (not committed).
    pairs = [(f"{n}", sized[n]) for n in sizes]
    for name, im in pairs:
        canvas = Image.new("RGBA", (im.size[0] + 16, im.size[1] + 16), (160, 160, 165, 255))
        canvas.paste(im, (8, 8), im)
        canvas.save(ROOT / f"icon-preview-{name}.png")
    contact_sheet(pairs, ROOT / "icon-preview-sheet-light.png", (245, 245, 247))
    contact_sheet(pairs, ROOT / "icon-preview-sheet-dark.png", (32, 33, 36))
    print("wrote icons and previews")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
