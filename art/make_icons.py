"""Draws the TV banner (320x180) and the launcher icons into ../res. Run: python3 -I art/make_icons.py"""
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

RES = Path(sys.argv[1] if len(sys.argv) > 1 else Path(__file__).resolve().parent.parent / "res")
FONT = "/System/Library/Fonts/Supplemental/Arial Bold.ttf"
TOP, BOTTOM = (59, 130, 246), (29, 64, 175)


def gradient(w, h):
    img = Image.new("RGB", (w, h))
    px = img.load()
    for y in range(h):
        for x in range(w):
            t = (x / w * 0.35 + y / h * 0.65)
            px[x, y] = tuple(round(a + (b - a) * t) for a, b in zip(TOP, BOTTOM))
    return img


def slide_glyph(draw, x, y, w, scale):
    """A presentation screen on a stand, with a play triangle."""
    h = round(w * 0.62)
    r = max(2, round(w * 0.08))
    line = max(2, round(w * 0.07))
    draw.rounded_rectangle((x, y, x + w, y + h), radius=r, outline="white", width=line)
    cx, cy, s = x + w / 2, y + h / 2, w * 0.17
    draw.polygon([(cx - s * 0.75, cy - s), (cx - s * 0.75, cy + s), (cx + s * 1.05, cy)], fill="white")
    stand = round(w * 0.16)
    draw.rectangle((x + w / 2 - line / 2, y + h, x + w / 2 + line / 2, y + h + stand), fill="white")
    draw.rectangle((x + w * 0.3, y + h + stand - line / 2, x + w * 0.7, y + h + stand + line / 2), fill="white")
    return h + stand


def banner():
    w, h = 320, 180
    img = gradient(w, h)
    d = ImageDraw.Draw(img)
    slide_glyph(d, 30, 52, 80, 1)
    font = ImageFont.truetype(FONT, 44)
    d.text((128, 90), "Present", font=font, fill="white", anchor="lm")
    out = RES / "drawable-xhdpi" / "banner.png"
    out.parent.mkdir(parents=True, exist_ok=True)
    img.save(out, optimize=True)


def icon(size, folder):
    big = size * 4
    img = gradient(big, big)
    d = ImageDraw.Draw(img)
    gw = round(big * 0.56)
    gh = round(gw * 0.62) + round(gw * 0.16)
    slide_glyph(d, (big - gw) // 2, (big - gh) // 2, gw, 1)
    img = img.resize((size, size), Image.LANCZOS)
    out = RES / folder / "ic_launcher.png"
    out.parent.mkdir(parents=True, exist_ok=True)
    img.save(out, optimize=True)


banner()
icon(96, "mipmap-xhdpi")
icon(144, "mipmap-xxhdpi")
icon(192, "mipmap-xxxhdpi")
print("icons written to", RES)
