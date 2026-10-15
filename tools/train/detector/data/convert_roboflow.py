# SPDX-License-Identifier: AGPL-3.0-or-later
"""Roboflow Universe exports (COCO, downloaded through the Universe page) -> training sets.

Inputs: raw/roboflow/zips/<workspace>__<project>__v<N>.zip, as downloaded on 2026-10-15 (licences read on each
project's page: CC BY 4.0, Public Domain or MIT only; see docs/research/research_notes/detector-training-data.md),
and the DocCornerDataset test parquet files, which are only used to recognise and drop photos that are also in
the scoreboard.

Kept: photos with exactly one page of an allowed class, whose outline reduces to four corners that still cover
it (IoU >= 0.92), with no corner on the photo's edge (a page cut by the frame has no visible corner there).
Dropped: Roboflow's augmented copies (one copy per original file), near-duplicates across projects, and anything that
is a copy of a DocCornerDataset test photo. A copy is a 64-bit dHash within 10 bits AND a 32x32 thumbnail correlation
of at least 0.97: calibrated on 2026-10-15, true copies (stretched, re-encoded, brightened) scored >= 0.995 and were
<= 7 bits apart, while different photos of pages 10 bits apart from each other had a median correlation of 0.56.
The hash alone was not enough: 2.8 % of distinct page photos had another within 6 bits.

Usage: python convert_roboflow.py <DocCornerDataset dir with test-data-*.parquet>
"""
import glob
import json
import re
import shutil
import sys
import zipfile
from pathlib import Path

import cv2
import numpy as np
import pyarrow.parquet as pq

from common import ROOT, Writer

ZIPS = ROOT / "raw" / "roboflow" / "zips"
# Which categories are a page, per project; None = every category. Licence as read on the project page.
PROJECTS = {
    "brilliantflux__document-corners__v3": ("CC-BY-4.0", None),
    "c-nguyn-s-workspace-s22b7__receipt-segmentation-yrfug__v1": ("CC-BY-4.0", {"Receipt"}),
    "cloudstar08-yandex-ru__document-segmentation-33gd3__v8": ("CC-BY-4.0", {"document"}),
    "freddiews__document-segmentation-tzzh7__v1": ("CC-BY-4.0", {"document"}),
    "freddiews__filtered-document-segmentation__v1": ("CC-BY-4.0", {"document"}),
    "indra-dt1vq__is-test1-w504r-2kpgu__v1": ("PD", {"a4_paper", "receipt", "paper", "poster", "document"}),
    "jasonlin-2wq8t__document-y3nmn__v1": ("CC-BY-4.0", {"document"}),
    "jd-nbphc__document-segmentation-d355j__v10": ("CC-BY-4.0", {"document"}),
    "john-smith-qvuef__receipt-detection-vuxg1__v1": ("CC-BY-4.0", {"receipt"}),
    "karthikeyan-b7jxu__receipt-k3btl__v1": ("CC-BY-4.0", {"receipt"}),
    "lung-x8el1__document-segmentation-v2-gt86h__v2": ("CC-BY-4.0", {"document"}),
    "myworkspace-cvgyw__segrec__v3": ("PD", {"receipt"}),
    "occam__receipt-segmentation-z4vqo__v1": ("MIT", None),
    "oliver-verity-ky3zx__receipt-739sw__v1": ("CC-BY-4.0", None),
    "greendata__document-segmentation-v2__v8": ("CC-BY-4.0", {"Documents"}),
    "greendata__documents-segmentation__v13": ("MIT", {"Documents"}),
    "public-gbyxq__document-clip__v2": ("CC-BY-4.0", {"document"}),
    "receipt-segmentation__receipt-detection-ynudn__v1": ("CC-BY-4.0", {"receipt"}),
    "receipt-segmentation__receipt-segmentation-jzoro__v1": ("CC-BY-4.0", {"receipt"}),
    "receipts-nvxn4__receipt-segmentation-xdr0e__v1": ("CC-BY-4.0", {"receipt"}),
    "receiptsegmentation__receipt-instance-segmentation__v2": ("CC-BY-4.0", {"Receipt"}),
    "s-workspace-rpnb2__document-detector-jrbug__v1": ("CC-BY-4.0", {"document"}),
    "test-hdicn__document-segmentation-h7g6p__v6": ("CC-BY-4.0", {"document"}),
    "text-detection-i5yiz__full-page-segmentation__v12": ("CC-BY-4.0", {"largepage"}),
    "text-detection-i5yiz__page-segmentation__v1": ("CC-BY-4.0", {"page"}),
    "thirumal-chikka__document-crop__v5": ("CC-BY-4.0", {"Document"}),
    "tirs-workspace__document-segmentation-ys3ma__v6": ("CC-BY-4.0", {"document"}),
    "vision-3xicc__document-detector-bnnbs__v3": ("MIT", {"document"}),
    "yeni-chqwj__receipt-3-segmente__v1": ("CC-BY-4.0", {"Receipt"}),
    "yolo-qhd9p__page-ukxrn__v3": ("PD", {"page"}),
    "yolov8-paper__paper-corner-detection-axcjx__v2": ("PD", {"corners"}),
    # Found in a second sweep (2026-10-15)
    "dty-opi9m__blank-sheet-segmentation-rvorv__v1": ("CC-BY-4.0", {"paper"}),
    "yihengs-workspace-ettog__a4-paper-eji08__v3": ("CC-BY-4.0", {"a4-paper"}),
    "askes__documents-p1pbb__v6": ("CC-BY-4.0", {"documents", "receipts"}),  # not its album covers
}
# Listed in PROJECTS for the record; downloaded but not used: real people's identity documents (Russian SNILS, passports, INN certificates, per the
# projects' own version names), which the owner chose not to train on (2026-10-15), like the ID-card projects.
EXCLUDED = {
    "greendata__document-segmentation-v2__v8": "personal identity documents",
    "greendata__documents-segmentation__v13": "personal identity documents",
}
SPLIT_ORDER = {"valid": 0, "test": 1, "train": 2}  # Roboflow augments only train, so prefer the others' copy
HASH_NEAR = 10  # bits of 64: a candidate copy
CORR_SAME = 0.97  # thumbnail correlation that confirms it


def dhash(gray):
    small = cv2.resize(gray, (9, 8), interpolation=cv2.INTER_AREA).astype(np.int16)
    bits = (small[:, 1:] > small[:, :-1]).flatten()
    return int("".join("1" if b else "0" for b in bits), 2)


def thumb(gray):
    t = cv2.resize(gray, (32, 32), interpolation=cv2.INTER_AREA).astype(np.float32).ravel()
    t -= t.mean()
    n = np.linalg.norm(t)
    return t / n if n > 0 else t


class HashIndex:
    """Copy search: every stored hash within HASH_NEAR bits is a candidate, confirmed by thumbnail correlation."""

    def __init__(self):
        self.hashes = np.zeros(0, np.uint64)
        self.thumbs = np.zeros((0, 1024), np.float32)
        self.tags = []
        self._pending = []

    def add(self, h, tag, t):
        self._pending.append((h, t))
        self.tags.append(tag)

    def _flush(self):
        if self._pending:
            self.hashes = np.concatenate([self.hashes, np.array([h for h, _ in self._pending], np.uint64)])
            self.thumbs = np.concatenate([self.thumbs, np.stack([t for _, t in self._pending])])
            self._pending = []

    def near(self, h, t):
        self._flush()
        if not len(self.hashes):
            return None
        x = np.bitwise_xor(self.hashes, np.uint64(h))
        bits = np.unpackbits(x.view(np.uint8).reshape(-1, 8), axis=1).sum(1)
        for i in np.nonzero(bits <= HASH_NEAR)[0]:
            if float(self.thumbs[i] @ t) >= CORR_SAME:
                return self.tags[i]
        return None


def polygon_iou(a, b, w, h):
    ma = np.zeros((h, w), np.uint8)
    mb = np.zeros((h, w), np.uint8)
    cv2.fillPoly(ma, [np.round(a).astype(np.int32)], 1)
    cv2.fillPoly(mb, [np.round(b).astype(np.int32)], 1)
    u = (ma | mb).sum()
    return float((ma & mb).sum() / u) if u else 0.0


def quad_from_polygon(poly, w, h):
    """Four corners for an outline, or None when four corners do not describe it."""
    pts = np.asarray(poly, np.float32).reshape(-1, 2)
    if len(pts) >= 2 and np.allclose(pts[0], pts[-1]):
        pts = pts[:-1]
    if len(pts) < 4:
        return None
    hull = cv2.convexHull(pts)
    peri = cv2.arcLength(hull, True)
    quad = None
    for eps in np.linspace(0.005, 0.08, 30):
        approx = cv2.approxPolyDP(hull, eps * peri, True)
        if len(approx) == 4:
            quad = approx.reshape(4, 2).astype(np.float32)
            break
        if len(approx) < 4:
            break
    if quad is None:
        return None
    if polygon_iou(quad, pts, w, h) < 0.92:
        return None
    return quad


def on_edge(pts, w, h, tol=1.5):
    p = np.asarray(pts, np.float32).reshape(-1, 2)
    return bool((p[:, 0] <= tol).any() or (p[:, 1] <= tol).any() or (p[:, 0] >= w - 1 - tol).any() or (p[:, 1] >= h - 1 - tol).any())


def box_label(quad):
    """True for an outline that is exactly an upright rectangle: a bounding box drawn around the page, not its
    corners. Contact sheets showed these loose around tilted pages and receipts in every set that has them."""
    xs, ys = np.sort(quad[:, 0]), np.sort(quad[:, 1])
    return bool(xs[1] - xs[0] < 1.5 and xs[3] - xs[2] < 1.5 and ys[1] - ys[0] < 1.5 and ys[3] - ys[2] < 1.5)


# Photos whose label was found wrong by eye on contact sheets: "<project> <original file name>" per line.
BAD_LABELS = Path(__file__).with_name("roboflow_bad_labels.txt")


def original_name(file_name):
    return re.sub(r"\.rf\.[0-9a-f]+\.\w+$", "", file_name)


def main():
    test_dir = sys.argv[1]
    held = HashIndex()
    n_test = 0
    for f in sorted(glob.glob(test_dir + "/test-data-*.parquet")):
        for r in pq.read_table(f, columns=["image", "filename"]).to_pylist():
            g = cv2.imdecode(np.frombuffer(r["image"]["bytes"], np.uint8), cv2.IMREAD_GRAYSCALE)
            held.add(dhash(g), "doccorner-test:" + r["filename"], thumb(g))
            n_test += 1
    print(f"scoreboard photos hashed: {n_test}", flush=True)

    bad_labels = {tuple(line.split(" ", 1)) for line in BAD_LABELS.read_text(encoding="utf-8").splitlines()
                  if line.strip() and not line.startswith("#")}
    kept_index = HashIndex()
    report = {}
    for stem, (licence, allowed) in PROJECTS.items():
        if stem in EXCLUDED:
            continue
        zpath = ZIPS / f"{stem}.zip"
        workspace, project, version = stem.split("__")
        url = f"https://universe.roboflow.com/{workspace}/{project}/dataset/{version[1:]}"
        out = Writer("roboflow__" + workspace + "__" + project)
        why = {"kept": 0, "augmented copy": 0, "not one page": 0, "not four corners": 0, "box label": 0,
               "wrong label": 0, "on edge": 0,
               "in scoreboard": 0, "duplicate": 0, "unreadable": 0}
        with zipfile.ZipFile(zpath) as z:
            # one copy per original photo: valid/test first (not augmented), then train
            entries = []
            for j in sorted((n for n in z.namelist() if n.endswith("_annotations.coco.json")),
                            key=lambda n: SPLIT_ORDER.get(n.split("/")[0], 3)):
                d = json.loads(z.read(j))
                cats = {c["id"]: c["name"] for c in d["categories"]}
                anns = {}
                for a in d["annotations"]:
                    if allowed is None or cats[a["category_id"]] in allowed:
                        anns.setdefault(a["image_id"], []).append(a)
                base = j.rsplit("/", 1)[0]
                for im in d["images"]:
                    entries.append((base + "/" + im["file_name"], im, anns.get(im["id"], [])))
            seen = set()
            for path, im, anns in entries:
                orig = original_name(im["file_name"])
                if orig in seen:
                    why["augmented copy"] += 1
                    continue
                seen.add(orig)
                if len(anns) != 1:
                    why["not one page"] += 1
                    continue
                w, h = im["width"], im["height"]
                a = anns[0]
                if a.get("keypoints"):
                    k = np.asarray(a["keypoints"], np.float32).reshape(-1, 3)
                    quad = k[:, :2] if len(k) == 4 and (k[:, 2] > 0).all() else None
                    outline = quad
                else:
                    seg = a.get("segmentation") or []
                    outline = np.asarray(seg[0], np.float32) if seg and len(seg) == 1 else None
                    quad = quad_from_polygon(outline, w, h) if outline is not None else None
                if quad is None:
                    why["not four corners"] += 1
                    continue
                if box_label(quad):
                    why["box label"] += 1
                    continue
                if (stem, orig) in bad_labels:
                    why["wrong label"] += 1
                    continue
                if on_edge(outline, w, h):
                    why["on edge"] += 1
                    continue
                bgr = cv2.imdecode(np.frombuffer(z.read(path), np.uint8), cv2.IMREAD_COLOR)
                if bgr is None or bgr.shape[:2] != (h, w):
                    why["unreadable"] += 1
                    continue
                gray = cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)
                hsh, tmb = dhash(gray), thumb(gray)
                if held.near(hsh, tmb):
                    why["in scoreboard"] += 1
                    continue
                if kept_index.near(hsh, tmb):
                    why["duplicate"] += 1
                    continue
                key = f"rf_{workspace}_{project}_{len(seen):05d}"
                if out.has(key):
                    kept_index.add(hsh, key, tmb)
                    why["kept"] += 1
                    continue
                out.add(key, bgr, quad, licence, f"{project} by {workspace} (Roboflow Universe, {url}), {licence}",
                        url, stretched=(w == h == 640), dhash=f"{hsh:016x}", original=orig)
                kept_index.add(hsh, key, tmb)
                why["kept"] += 1
        out.close()
        if why["kept"] == 0:  # nothing usable (e.g. every label a box): leave no empty set behind for training to find
            shutil.rmtree(out.dir)
        report[stem] = why
        print(f"{stem}: {why}", flush=True)
    (ROOT / "raw" / "roboflow" / "convert_report.json").write_text(json.dumps(report, indent=1))
    total = {k: sum(r[k] for r in report.values()) for k in next(iter(report.values()))}
    print("TOTAL", total)


if __name__ == "__main__":
    main()
