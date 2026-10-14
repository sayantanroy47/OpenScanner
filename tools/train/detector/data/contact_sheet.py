# SPDX-License-Identifier: AGPL-3.0-or-later
"""Draws random rows of one prepared set with their labels, to look at before training on it.

Usage: python contact_sheet.py <source> <out.png> [n]
Red outline = labelled page, green dot = first corner (synth.py's order). No outline = a no-page photo.
"""
import json
import random
import sys

import cv2
import numpy as np

from common import ROOT


def main():
    source, out = sys.argv[1], sys.argv[2]
    n = int(sys.argv[3]) if len(sys.argv) > 3 else 12
    d = ROOT / "sets" / source
    rows = [json.loads(l) for l in (d / "labels.jsonl").read_text(encoding="utf-8").splitlines()]
    tiles = []
    for r in random.Random(1).sample(rows, min(n, len(rows))):
        img = cv2.imread(str(d / r["file"]))
        h, w = img.shape[:2]
        if r["present"]:
            q = (np.array(r["corners"]).reshape(4, 2) * [w, h]).astype(np.int32)
            cv2.polylines(img, [q], True, (0, 0, 255), max(2, w // 200))
            cv2.circle(img, tuple(int(v) for v in q[0]), max(4, w // 70), (0, 255, 0), -1)
        s = 240 / max(w, h)
        img = cv2.resize(img, (int(w * s), int(h * s)))
        t = np.zeros((240, 240, 3), np.uint8)
        t[: img.shape[0], : img.shape[1]] = img
        tiles.append(t)
    while len(tiles) % 4:
        tiles.append(np.zeros((240, 240, 3), np.uint8))
    cv2.imwrite(out, np.vstack([np.hstack(tiles[i:i + 4]) for i in range(0, len(tiles), 4)]))
    print(f"{source}: {len(rows)} rows, {sum(r['present'] for r in rows)} with a page")


if __name__ == "__main__":
    main()
