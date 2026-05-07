"""Photos and sounds for the behaviour bench, all made on the spot (nothing to download).

Photos need Pillow. Sounds are 16 kHz mono 16-bit PCM, the format Orbit's microphone sends.
Spanish background speech uses espeak-ng when it's installed (`sudo apt install espeak-ng`);
without it, a made-up babble is used instead and the report says so.
"""

from __future__ import annotations

import io
import math
import random
import shutil
import struct
import subprocess
import tempfile
import wave
from array import array
from pathlib import Path

SAMPLE_RATE = 16000


# ----- photos -----

def _pillow():
    try:
        from PIL import Image, ImageDraw, ImageFont
    except ImportError as e:  # pragma: no cover
        raise SystemExit("The behaviour bench needs Pillow: pip install -r tools/behavior/requirements.txt") from e
    return Image, ImageDraw, ImageFont


def _font(ImageFont, size: int):
    for path in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                 "/Library/Fonts/Arial Bold.ttf", "C:/Windows/Fonts/arialbd.ttf"):
        if Path(path).exists():
            return ImageFont.truetype(path, size)
    try:
        return ImageFont.load_default(size=size)   # Pillow 10.1+
    except TypeError:  # pragma: no cover
        return ImageFont.load_default()


def _jpeg(img) -> bytes:
    out = io.BytesIO()
    img.save(out, "JPEG", quality=85)
    return out.getvalue()


def black_jpeg(width: int = 1280, height: int = 960) -> bytes:
    """A completely black photo: what the camera gives in a dark room or with the lens covered."""
    Image, _, _ = _pillow()
    return _jpeg(Image.new("RGB", (width, height), (0, 0, 0)))


def desk_jpeg(width: int = 1280, height: int = 960) -> bytes:
    """A simple, clearly drawn desk: a yellow sticky note reading "ORBIT 42" and a red cube on
    a plain wooden surface. Nothing else."""
    Image, ImageDraw, ImageFont = _pillow()
    img = Image.new("RGB", (width, height), (176, 128, 84))
    d = ImageDraw.Draw(img)
    for y in range(0, height, 48):  # faint wood grain
        d.line([(0, y + 17), (width, y + 9)], fill=(165, 118, 76), width=3)
    # sticky note, slightly turned, with a soft shadow
    note = Image.new("RGBA", (420, 420), (0, 0, 0, 0))
    nd = ImageDraw.Draw(note)
    nd.rectangle([0, 0, 419, 419], fill=(255, 226, 74, 255))
    font = _font(ImageFont, 92)
    for line, y in (("ORBIT", 110), ("42", 230)):
        w = nd.textlength(line, font=font)
        nd.text(((420 - w) / 2, y), line, fill=(20, 20, 30, 255), font=font)
    note = note.rotate(-6, expand=True, resample=Image.BICUBIC)
    shadow = Image.new("RGBA", note.size, (0, 0, 0, 0))
    shadow.paste((60, 40, 25, 110), mask=note.split()[3])
    img.paste(shadow, (150, 230), shadow)
    img.paste(note, (135, 215), note)
    # red cube: three faces, isometric
    cx, cy, s = 920, 560, 150
    top = [(cx, cy - s), (cx + s, cy - s // 2), (cx, cy), (cx - s, cy - s // 2)]
    left = [(cx - s, cy - s // 2), (cx, cy), (cx, cy + s), (cx - s, cy + s // 2)]
    right = [(cx, cy), (cx + s, cy - s // 2), (cx + s, cy + s // 2), (cx, cy + s)]
    d.polygon([(x + 18, y + 18) for x, y in left + right], fill=(120, 84, 52))
    d.polygon(top, fill=(235, 70, 60))
    d.polygon(left, fill=(200, 30, 30))
    d.polygon(right, fill=(150, 15, 20))
    return _jpeg(img)


# ----- sounds -----

def _to_bytes(samples) -> bytes:
    a = array("h", (max(-32767, min(32767, int(round(v)))) for v in samples))
    if a.itemsize != 2:  # pragma: no cover
        raise RuntimeError("unexpected sample size")
    import sys
    if sys.byteorder == "big":  # pragma: no cover
        a.byteswap()
    return a.tobytes()


def silence(seconds: float, level: float = 30.0, seed: int = 1) -> bytes:
    """Room tone: very quiet noise, like a real microphone in a quiet room (not digital zero)."""
    rng = random.Random(seed)
    return _to_bytes(rng.gauss(0, level) for _ in range(int(seconds * SAMPLE_RATE)))


def babble(seconds: float = 2.0, seed: int = 7, peak: float = 6000.0) -> bytes:
