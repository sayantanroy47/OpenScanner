# SPDX-License-Identifier: AGPL-3.0-or-later
"""Packs every prepared set into one file of grayscale JPEGs for real.py to read during training.

Why: the sets live on a spinning disk (D:), and a training run reads its ~20,000 photographs in random order
over and over. With little free memory the OS cannot cache them, every read is a seek, and the run waits on
the disk. One ~1 GB file on an SSD, read by offset, is shared by the loader workers through the OS cache.

Usage: python pack.py [--out B:/OpenScannerData/detector-cache]
Writes <out>/real.bin (JPEG bytes back to back) and <out>/real.jsonl (each set's label row plus
"offset" and "length"). Images are stored at real.WORK px on the long edge, grayscale, quality 95.
"""
import argparse
import json
import sys
from pathlib import Path

import cv2

from common import ROOT

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from real import NEGATIVE_SETS, WORK, page_sets  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="B:/OpenScannerData/detector-cache")
    a = ap.parse_args()
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    n = 0
    with open(out / "real.bin.part", "wb") as data, open(out / "real.jsonl.part", "w", encoding="utf-8") as index:
        for s in page_sets(ROOT) + NEGATIVE_SETS:
            for line in (ROOT / "sets" / s / "labels.jsonl").read_text(encoding="utf-8").splitlines():
                row = json.loads(line)
                g = cv2.imread(str(ROOT / "sets" / s / row["file"]), cv2.IMREAD_GRAYSCALE)
                h, w = g.shape
                k = WORK / max(h, w)
                if k < 1:
                    g = cv2.resize(g, (round(w * k), round(h * k)), interpolation=cv2.INTER_AREA)
                ok, buf = cv2.imencode(".jpg", g, [cv2.IMWRITE_JPEG_QUALITY, 95])
                assert ok
                row["offset"] = data.tell()
                row["length"] = len(buf)
                data.write(buf.tobytes())
                index.write(json.dumps(row, ensure_ascii=False) + "\n")
                n += 1
            print(f"packed {s}: total {n}", flush=True)
    (out / "real.bin.part").replace(out / "real.bin")
    (out / "real.jsonl.part").replace(out / "real.jsonl")
    print(f"{n} images, {(out / 'real.bin').stat().st_size / 2**20:.0f} MB in {out}")


if __name__ == "__main__":
    main()
