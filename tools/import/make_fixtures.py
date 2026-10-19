#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Makes the import corpus (M1 plan 1.12): one small file per format the importer claims to read.

Every picture is the same composition on purpose - a red block top-left, a green block top-right, a blue block bottom-left and
white elsewhere - so a test can tell not just that a file decoded, but that it decoded the right way up and the right way
round (an orientation that was applied twice, or not at all, moves the red block).

The files are written by Pillow (and pillow-heif), which are not the app's decoders; the decoders are the platform's and
MuPDF's, so the corpus is made by something else than what it tests.

usage: python tools/import/make_fixtures.py
Writes engine/imaging/codec/src/androidTest/assets/import/, engine/pdf/mupdf/src/androidTest/assets/import/ and
app/src/androidTest/assets/import/.
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageSequence
import pillow_heif

pillow_heif.register_heif_opener()

ROOT = Path(__file__).resolve().parent.parent.parent
RASTER = ROOT / "engine/imaging/codec/src/androidTest/assets/import"
DOCUMENTS = ROOT / "engine/pdf/mupdf/src/androidTest/assets/import"
EVERYTHING = ROOT / "app/src/androidTest/assets/import"

RED, GREEN, BLUE, WHITE = (220, 30, 30), (30, 200, 60), (30, 60, 220), (255, 255, 255)


def composition(width, height, mode="RGB", background=WHITE):
    image = Image.new(mode, (width, height), background)
    draw = ImageDraw.Draw(image)
    w2, h2 = width // 2, height // 2
    draw.rectangle([0, 0, w2 - 1, h2 - 1], fill=RED)
    draw.rectangle([w2, 0, width - 1, h2 - 1], fill=GREEN)
    draw.rectangle([0, h2, w2 - 1, height - 1], fill=BLUE)
    return image


def main():
    RASTER.mkdir(parents=True, exist_ok=True)
    DOCUMENTS.mkdir(parents=True, exist_ok=True)

    upright = composition(80, 60)
    upright.save(RASTER / "photo.jpg", quality=92)
    upright.save(RASTER / "photo.png")
    upright.save(RASTER / "photo.webp", quality=95)
    upright.save(RASTER / "photo.bmp")
    upright.save(RASTER / "photo.heic", quality=90)
    upright.save(RASTER / "photo.avif", quality=90)

    # A GIF with two frames: the first is the composition, the second is all black. Only the first may come out.
    black = Image.new("RGB", (80, 60), (0, 0, 0))
    upright.convert("P").save(RASTER / "photo.gif", save_all=True, append_images=[black.convert("P")], duration=100, loop=0)

    # A picture with transparency: the composition's blocks on a transparent ground.
    composition(80, 60, "RGBA", (0, 0, 0, 0)).save(RASTER / "alpha.png")

    # What a camera writes for a phone held on its side: the pixels are stored 60 x 80 (rotated), with the EXIF orientation
    # that turns them upright to 80 x 60. Orientation 6 means "rotate 90 degrees clockwise to display".
    stored = upright.rotate(90, expand=True)  # counter-clockwise, so that 6 (clockwise) restores the composition
    exif = Image.Exif()
    exif[0x0112] = 6
    stored.save(RASTER / "rotated.jpg", quality=92, exif=exif)

    # Larger than any cap a test asks for.
    composition(1600, 1200).save(RASTER / "large.jpg", quality=80)

    # Not a picture at all.
    (RASTER / "broken.jpg").write_bytes(b"\xff\xd8\xff\xe0 this is not a jpeg")

    # Documents: a multi-page TIFF with three pages of different sizes, and a two-page PDF written by Pillow.
    pages = [composition(120, 90), composition(60, 90), composition(90, 120)]
    pages[0].save(DOCUMENTS / "three-pages.tiff", save_all=True, append_images=pages[1:], compression="tiff_lzw")
    Image.new("RGB", (10, 10)).save(DOCUMENTS / "unused.tmp.png")
    (DOCUMENTS / "unused.tmp.png").unlink()
    two = [composition(300, 400), composition(400, 300)]
    two[0].save(DOCUMENTS / "two-pages.pdf", save_all=True, append_images=two[1:], resolution=100.0)
    composition(80, 60).save(DOCUMENTS / "single.png")
    (DOCUMENTS / "broken.pdf").write_bytes(b"%PDF-1.4\nthis is not a pdf")
    # The app's own end-to-end test imports the lot through the real stack.
    EVERYTHING.mkdir(parents=True, exist_ok=True)
    for source in [RASTER / "photo.jpg", RASTER / "photo.png", RASTER / "rotated.jpg", DOCUMENTS / "three-pages.tiff",
                   DOCUMENTS / "two-pages.pdf"]:
        (EVERYTHING / source.name).write_bytes(source.read_bytes())
    for path in sorted(list(RASTER.iterdir()) + list(DOCUMENTS.iterdir())):
        print(f"{path.relative_to(ROOT)}  {path.stat().st_size} bytes")


if __name__ == "__main__":
    main()
