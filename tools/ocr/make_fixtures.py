# SPDX-License-Identifier: AGPL-3.0-or-later
"""
Makes the OCR test pages for `engine/ocr/paddle` (M1 1.8-02, 1.8-11).

Each page is rendered from a known text with a font from the machine (Arial, Georgia, Calibri, Courier New), so the
reference text is exact by construction and no scanned corpus with a licence question is needed. The pages are then
made less ideal the way a phone makes them: a small turn, blur, noise and uneven light. The expected lines, in reading
order, are written beside each page in `manifest.json`; `OcrFixtureTest` measures character error rate against them.

Run from the repository root (needs `pip install pillow numpy`):

    python tools/ocr/make_fixtures.py
"""
import json
import pathlib
import textwrap

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

OUT = pathlib.Path("engine/ocr/paddle/src/test/resources/ocr")
FONTS = pathlib.Path("C:/Windows/Fonts")

PRIDE = (
    "It is a truth universally acknowledged, that a single man in possession of a good fortune, must be in want of a "
    "wife. However little known the feelings or views of such a man may be on his first entering a neighbourhood, this "
    "truth is so well fixed in the minds of the surrounding families, that he is considered the rightful property of "
    "some one or other of their daughters."
)
EUROPEAN = [
    "Rechnung Nr. 2026-1043 vom 8. Oktober 2026",
    "Café Müller, Königsallee 12, 40212 Düsseldorf",
    "Total: 1.284,50 € (inkl. 19 % MwSt.)",
    "Señor García — Calle de Alcalá 45, Madrid",
    "L'été dernier, nous avons visité Orléans et Besançon.",
    "Przykładowy tekst: żółć, gęślą jaźń, Łódź 90-001",
]
RECEIPT = [
    "SUPERMARKT MEIER",
    "Hauptstrasse 14, 80331 Muenchen",
    "Tel 089 1234567",
    "",
    "Milch 1,5% 1L            1,29",
    "Brot Vollkorn            2,49",
    "Aepfel 1kg               3,99",
    "Kaffee 500g              6,79",
    "",
    "SUMME EUR               14,56",
    "Bar                     20,00",
    "Rueckgeld                5,44",
]


def font(name, size):
    return ImageFont.truetype(str(FONTS / name), size)


def page(width=1654, height=2339):
    return Image.new("L", (width, height), 250)


def draw_paragraph(image, text, font_, x, y, width_px, line_gap=1.45):
    """Draws `text` wrapped to `width_px`; returns the lines drawn and the y after them."""
    draw = ImageDraw.Draw(image)
    average = draw.textlength("abcdefghijklmnopqrstuvwxyz", font=font_) / 26
    lines = textwrap.wrap(text, width=max(10, int(width_px / average)))
    # Wrapped by measuring, so no line is wider than the column.
    fixed = []
    for line in lines:
        while draw.textlength(line, font=font_) > width_px and " " in line:
            head, tail = line.rsplit(" ", 1)
            fixed.append(head)
            line = tail
        fixed.append(line)
    height = font_.size * line_gap
    for line in fixed:
        draw.text((x, y), line, fill=20, font=font_)
        y += height
    return fixed, y


def photo(image, angle=0.0, blur=0.0, noise=0.0, seed=1):
    rng = np.random.default_rng(seed)
    if angle:
        image = image.rotate(angle, resample=Image.BICUBIC, fillcolor=250)
    if blur:
        image = image.filter(ImageFilter.GaussianBlur(blur))
    pixels = np.array(image, dtype=np.float32)
    h, w = pixels.shape
    yy, xx = np.mgrid[0:h, 0:w]
    pixels *= 1.0 - 0.22 * (xx / w)  # darker to the right, as a lamp on one side does
    if noise:
        pixels += rng.normal(0, noise, pixels.shape)
    return Image.fromarray(np.clip(pixels, 0, 255).astype(np.uint8))


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for old in OUT.glob("*"):
        old.unlink()
    pages = []

    def save(name, image, lines, **extra):
        image.save(OUT / f"{name}.png", optimize=True)
        pages.append({"file": f"{name}.png", "lines": lines, **extra})

    # 1. a page of prose in a serif face
    img = page()
    lines, _ = draw_paragraph(img, PRIDE + " " + PRIDE, font("georgia.ttf", 38), 150, 200, 1350)
    save("prose_georgia", img, lines)

    # 2. the same text, as a phone sees it
    img = page()
    lines, _ = draw_paragraph(img, PRIDE + " " + PRIDE, font("arial.ttf", 36), 150, 200, 1350)
    save("prose_arial_photo", photo(img, angle=1.2, blur=0.9, noise=5.0), lines, difficulty="photo")

    # 3. accents, currency and punctuation the Latin dictionary has to carry
    img = page()
    draw = ImageDraw.Draw(img)
    f = font("calibri.ttf", 44)
    for i, line in enumerate(EUROPEAN):
        draw.text((150, 220 + i * 90), line, fill=20, font=f)
    save("european_calibri", img, EUROPEAN)

    # 4. a receipt, which is narrow and monospaced
    img = Image.new("L", (900, 1500), 248)
    draw = ImageDraw.Draw(img)
    f = font("cour.ttf", 40)
    shown = []
    for i, line in enumerate(RECEIPT):
        draw.text((60, 80 + i * 70), line, fill=15, font=f)
        if line.strip():
            shown.append(line)
    save("receipt_courier", photo(img, angle=0.6, blur=0.6, noise=4.0, seed=2), shown, difficulty="photo")

    # 5. two columns: reading order must finish the left one first
    img = page()
    left, _ = draw_paragraph(img, PRIDE, font("georgia.ttf", 34), 120, 300, 660)
    right, _ = draw_paragraph(img, PRIDE.replace("truth", "fact"), font("georgia.ttf", 34), 880, 300, 660)
    save("two_columns", img, left + right, columns=2)

    # 6. small print: 9 point on an A4 sheet at 200 dpi is about 25 px
    img = page()
    lines, _ = draw_paragraph(img, PRIDE + " " + PRIDE + " " + PRIDE, font("arial.ttf", 25), 150, 200, 1350)
    save("small_print", img, lines, difficulty="small")

    (OUT / "manifest.json").write_text(json.dumps(pages, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"{len(pages)} pages in {OUT}")


if __name__ == "__main__":
    main()
