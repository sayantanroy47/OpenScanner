# SPDX-License-Identifier: AGPL-3.0-or-later
"""SmartDoc 2015 Challenge 1 (frames version, jchazalon/smartdoc15-ch1-dataset v2.0.0), CC BY 4.0.

150 videos of 30 pages on 5 backgrounds, about 25,000 frames with the page outline in each. Consecutive
frames are near-duplicates, so every --step-th frame is kept. Cite Burie et al., ICDAR 2015 SmartDoc.
"""
import argparse
import csv
import gzip
import io
import tarfile

import cv2
import numpy as np

from common import Writer, download, inside, raw_dir

BASE = "https://github.com/jchazalon/smartdoc15-ch1-dataset/releases/download/v2.0.0/"
LICENCE = "CC-BY-4.0"
ATTRIBUTION = ("Burie, Chazalon, Coustaty et al., ICDAR2015 Competition on Smartphone Document Capture and OCR "
               "(SmartDoc), Challenge 1, CC BY 4.0")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--step", type=int, default=4)
    args = ap.parse_args()
    raw = raw_dir("smartdoc15_ch1")
    sums = download(BASE + "sha256.chksum", raw / "sha256.chksum").read_text().split()
    expected = {sums[i + 1].lstrip("*"): sums[i] for i in range(0, len(sums) - 1, 2)}
    archive = download(BASE + "frames.tar.gz", raw / "frames.tar.gz", expected.get("frames.tar.gz"))
    out = Writer("smartdoc15_ch1")
    kept = 0
    # The labels come last in the archive, so read them in a first pass and the frames in a second.
    with tarfile.open(archive, "r:gz") as tar:
        member = next(m for m in tar if m.name.lstrip("./") == "metadata.csv.gz")
        rows = list(csv.DictReader(io.StringIO(gzip.decompress(tar.extractfile(member).read()).decode())))
    wanted = {r["image_path"]: r for r in rows if (int(r["frame_index"]) - 1) % args.step == 0}
    with tarfile.open(archive, "r:gz") as tar:
        for member in tar:
            name = member.name.lstrip("./")
            if not member.isfile() or not name.endswith(".jpeg"):
                continue
            r = wanted.get(name)
            if r is None:
                continue
            key = "smartdoc_" + name[:-5].replace("/", "_")
            if out.has(key):
                kept += 1
                continue
            img = cv2.imdecode(np.frombuffer(tar.extractfile(member).read(), np.uint8), cv2.IMREAD_COLOR)
            h, w = img.shape[:2]
            pts = np.array([[float(r[f"{c}_x"]), float(r[f"{c}_y"])] for c in ("tl", "tr", "br", "bl")], np.float32)
            if not inside(pts, w, h):
                continue
            out.add(key, img, pts, LICENCE, ATTRIBUTION, BASE + "frames.tar.gz#" + name)
            kept += 1
    out.close()
    print(f"smartdoc15_ch1: kept {kept}")


if __name__ == "__main__":
    main()
