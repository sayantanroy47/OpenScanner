# SPDX-License-Identifier: AGPL-3.0-or-later
"""Dizaj, "A New Image Dataset for Document Corner Localization" (Mendeley Data, v3), CC BY 4.0.

1,111 smartphone photographs, each with a CSV of its four corners in pixels and the phone model.
Files are checked against the SHA-256 the Mendeley API publishes. Cite MVIP 2020, DOI 10.1109/MVIP49855.2020.9116896.
"""
from concurrent.futures import ThreadPoolExecutor

import cv2
import numpy as np

from common import Writer, download, get_json, inside, raw_dir

API = "https://data.mendeley.com/public-api/datasets/x3nm4cxr83"
LICENCE = "CC-BY-4.0"
ATTRIBUTION = "S. Dizaj, A New Image Dataset for Document Corner Localization, Mendeley Data v3, doi:10.17632/x3nm4cxr83.3"


def main():
    meta = get_json(API)
    assert meta["version"] == 3, meta["version"]
    assert meta["data_licence"]["short_name"] == "CC BY 4.0", meta["data_licence"]
    files = {f["filename"]: f for f in meta["files"]}
    raw = raw_dir("mendeley_corners")
    out = Writer("mendeley_corners")
    kept = skipped = 0
    pairs = []
    for name, f in sorted(files.items()):
        if not name.lower().endswith(".jpg"):
            continue
        stem = name[:-4]
        csv = files.get(stem + ".csv")
        key = "mendeley_" + stem.strip("()").replace(" ", "_")
        if csv is None:
            skipped += 1
        elif out.has(key):
            kept += 1
        else:
            pairs.append((key, name, stem, f, csv))

    def fetch(p):
        key, name, stem, f, csv = p
        jpg = download(f["content_details"]["download_url"], raw / name, f["content_details"]["sha256_hash"])
        txt = download(csv["content_details"]["download_url"], raw / (stem + ".csv"), csv["content_details"]["sha256_hash"])
        return p, jpg, txt

    with ThreadPoolExecutor(6) as pool:
        results = list(pool.map(fetch, pairs))
    for (key, name, stem, f, csv), jpg_path, csv_path in results:
        fields = csv_path.read_text(encoding="utf-8", errors="replace").strip().split(",")
        pts = np.array([float(v) for v in fields[:8]], np.float32).reshape(4, 2)
        img = cv2.imread(str(jpg_path), cv2.IMREAD_COLOR)
        if img is None:
            skipped += 1
            continue
        h, w = img.shape[:2]
        if not inside(pts, w, h):
            skipped += 1
            continue
        out.add(key, img, pts, LICENCE, ATTRIBUTION, f["content_details"]["view_url"])
        kept += 1
    out.close()
    print(f"mendeley_corners: kept {kept}, skipped {skipped}")


if __name__ == "__main__":
    main()
