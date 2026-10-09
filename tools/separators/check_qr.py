#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Reads the QR symbols OpenScanner's own encoder makes with a different reader (M1 plan 1.16-03).

`QrEncoder` (core/domain) writes the codes of a separator sheet and of an ASN label, because the zxing-cpp built into the app
has its writers left out. An encoder checked only by the reader it was written beside could agree with that reader's quirks,
so this script decodes the same symbols with the published zxing-cpp wheel.

usage:
    OS_QR_DUMP=/some/folder ./gradlew :core:domain:testDebugUnitTest --tests '*QrEncoderTest*'
    python tools/separators/check_qr.py /some/folder

Needs: pip install zxing-cpp pillow numpy. Exits non-zero if any symbol does not decode to the text it was made from.
"""
import glob
import os
import sys

import numpy as np
import zxingcpp
from PIL import Image

SCALE = 8
QUIET = 4


def main(folder):
    failures = 0
    files = sorted(glob.glob(os.path.join(folder, "*.txt")))
    if not files:
        print("no symbols in", folder)
        return 1
    for path in files:
        lines = open(path, encoding="utf-8").read().split("\n")
        text, rows = lines[0], [line for line in lines[1:] if line]
        n = len(rows)
        image = np.full(((n + 2 * QUIET) * SCALE,) * 2, 255, np.uint8)
        for y, row in enumerate(rows):
            for x, cell in enumerate(row):
                if cell == "1":
                    image[(y + QUIET) * SCALE:(y + QUIET + 1) * SCALE, (x + QUIET) * SCALE:(x + QUIET + 1) * SCALE] = 0
        found = zxingcpp.read_barcodes(Image.fromarray(image))
        got = found[0].text if found else None
        ok = got == text
        failures += 0 if ok else 1
        print(("ok   " if ok else "FAIL ") + os.path.basename(path), f"{n}x{n}", repr(text), "" if ok else repr(got))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1] if len(sys.argv) > 1 else "."))
