# SPDX-License-Identifier: AGPL-3.0-or-later
"""
Makes the barcode test corpus for `engine/barcode/zxing` (M1 1.7-07).

Each symbology is encoded by a *different implementation* from the one under test (the `zxing-cpp` Python wheel's
writer, which is built on libzint), so the decoder is never checked against its own encoder. Every code is then made
less ideal in the ways a phone makes it: turned, put on a grey table, shrunk until a module is a few pixels, blurred,
given noise, and seen at an angle. The expected text of each file is written beside it in `manifest.json`.

Run from the repository root (needs `pip install zxing-cpp pillow numpy`):

    python tools/barcode/make_fixtures.py
"""
import json
import pathlib

import numpy as np
import zxingcpp
from PIL import Image, ImageFilter

OUT = pathlib.Path("engine/barcode/zxing/src/androidTest/assets/barcodes")

CODES = [
    ("qr_url", "QRCode", "https://example.org/openscanner?ref=qr&n=42"),
    ("qr_wifi", "QRCode", "WIFI:T:WPA;S:Cafe Network;P:correct horse;;"),
    ("qr_utf8", "QRCode", "Grüße, 世界"),
    ("datamatrix", "DataMatrix", "OPENSCANNER-DM-0042"),
    ("pdf417", "PDF417", "PDF417 sample: invoice 2026-10-08, total 128.50"),
    ("aztec", "Aztec", "Aztec ticket 7781-AB"),
    ("ean13", "EAN13", "5901234123457"),
    ("ean8", "EAN8", "96385074"),
    ("upca", "UPCA", "036000291452"),
    ("upce", "UPCE", "04252614"),
    ("code128", "Code128", "OpenScanner-128"),
    ("code39", "Code39", "OPENSCANNER39"),
    ("itf", "ITF", "123456789012"),
]


# What a reader reports when it is not the text that was encoded: UPC codes are reported in their EAN form.
EXPECT = {
    "upca": ["036000291452", "0036000291452"],
    "upce": ["04252614", "0042100005264"],
}


def render(fmt, text, scale):
    """The clean code as a grey image, scaled so a module is `scale` pixels."""
    linear = fmt not in ("QRCode", "DataMatrix", "Aztec", "PDF417")
    # A one-dimensional code is drawn as a tall bar pattern, as it is printed, not as a single row of pixels.
    bitmap = zxingcpp.write_barcode(
        getattr(zxingcpp.BarcodeFormat, fmt), text, height=40 if linear else 0, quiet_zone=10
    )
    image = Image.fromarray(np.array(bitmap, dtype=np.uint8))
    return image.resize((image.width * scale, image.height * scale), Image.NEAREST)


def on_table(code, canvas=(900, 700), angle=0.0, shrink=1.0, blur=0.0, noise=0.0, tilt=0.0, seed=1):
    """The code laid on a grey table, then turned, blurred, noisy and seen at an angle."""
    rng = np.random.default_rng(seed)
    table = Image.new("L", canvas, 118)
    code = code.resize((max(8, int(code.width * shrink)), max(8, int(code.height * shrink))), Image.BILINEAR)
    code = code.rotate(angle, expand=True, fillcolor=255, resample=Image.BICUBIC)
    table.paste(code, ((canvas[0] - code.width) // 2, (canvas[1] - code.height) // 2))
    if tilt:
        w, h = table.size
        k = tilt
        table = table.transform(
            table.size,
            Image.PERSPECTIVE,
            (1, k * 0.0004, 0, 0, 1, 0, k * 0.0006, 0, 1),
            Image.BICUBIC,
            fillcolor=118,
        )
    if blur:
        table = table.filter(ImageFilter.GaussianBlur(blur))
    pixels = np.array(table, dtype=np.float32)
    if noise:
        pixels += rng.normal(0, noise, pixels.shape)
    # A gentle vignette, because a phone lights a table unevenly.
    yy, xx = np.mgrid[0 : pixels.shape[0], 0 : pixels.shape[1]]
    pixels *= 1.0 - 0.18 * (((xx - pixels.shape[1] / 2) / pixels.shape[1]) ** 2 + ((yy - pixels.shape[0] / 2) / pixels.shape[0]) ** 2)
    return Image.fromarray(np.clip(pixels, 0, 255).astype(np.uint8))


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for old in OUT.glob("*.png"):
        old.unlink()
    manifest = []
    for name, fmt, text in CODES:
        # 1D codes are made taller than their default so a turned code has room.
        scale = 3
        variants = {
            "clean": dict(),
            "turned": dict(angle=90.0),
            "photo": dict(angle=7.0, blur=0.6, noise=4.0, tilt=1.0, seed=3),
        }
        if fmt in ("PDF417", "Code128", "Code39", "ITF"):
            # Bars a few pixels wide do not survive a seven-degree turn and a perspective warp at this size, with
            # the reference decoder either; the stress for these is a gentler lean, noise and a little blur.
            variants["photo"] = dict(angle=3.0, blur=0.4, noise=3.0, seed=3)
        for tag, kw in variants.items():
            file = f"{name}__{tag}.png"
            on_table(render(fmt, text, scale), **kw).save(OUT / file, optimize=True)
            manifest.append({"file": file, "format": fmt, "text": text, "variant": tag, "expect": EXPECT.get(name, [text])})
    (OUT / "manifest.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"{len(manifest)} fixtures in {OUT}")


if __name__ == "__main__":
    main()
