# SPDX-License-Identifier: AGPL-3.0-or-later
"""CORD v2 (Clova AI), CC BY 4.0: about 1,000 receipt photographs with the receipt's outline ("roi").

Only receipts whose four corners are in the frame are kept: a clipped corner is not the page's corner.
Cite Park et al., "CORD: A Consolidated Receipt Dataset for Post-OCR Parsing", 2019.
"""
import json

import cv2
import numpy as np
import pyarrow.parquet as pq

from common import Writer, download, get_json, inside, raw_dir

REPO = "naver-clova-ix/cord-v2"
LICENCE = "CC-BY-4.0"
ATTRIBUTION = "Park et al., CORD: A Consolidated Receipt Dataset for Post-OCR Parsing (NAVER Clova), CC BY 4.0"


def main():
    tree = get_json(f"https://huggingface.co/api/datasets/{REPO}/tree/main/data")
    raw = raw_dir("cord")
    out = Writer("cord")
    kept = skipped = 0
    for entry in tree:
        path = entry["path"]
        dest = raw / path.split("/")[-1]
        download(f"https://huggingface.co/datasets/{REPO}/resolve/main/{path}", dest, entry.get("lfs", {}).get("oid"))
        split = dest.name.split("-")[0]
        for i, row in enumerate(pq.read_table(dest).to_pylist()):
            gt = json.loads(row["ground_truth"])
            roi = gt.get("roi")
            key = f"cord_{split}_{gt['meta']['image_id']:04d}_{i}"
            if out.has(key):
                kept += 1
                continue
            if not roi or any(k not in roi for k in ("x1", "y1", "x2", "y2", "x3", "y3", "x4", "y4")):
                skipped += 1
                continue
            img = cv2.imdecode(np.frombuffer(row["image"]["bytes"], np.uint8), cv2.IMREAD_COLOR)
            h, w = img.shape[:2]
            pts = np.array([[roi[f"x{k}"], roi[f"y{k}"]] for k in (1, 2, 3, 4)], np.float32)
            if not inside(pts, w, h):
                skipped += 1
                continue
            out.add(key, img, pts, LICENCE, ATTRIBUTION, f"https://huggingface.co/datasets/{REPO} ({split})")
            kept += 1
    out.close()
    print(f"cord: kept {kept}, skipped {skipped}")


if __name__ == "__main__":
    main()
