# SPDX-License-Identifier: AGPL-3.0-or-later
"""Measures exported detectors on real photographs: the DocCornerDataset test split (mapo80, Hugging Face).

EVALUATION ONLY. Parts of that dataset (MIDV) are research-use-only, so it is never trained on; its
SmartDoc rows are reported apart because SmartDoc is in the training sets. See docs/models.md.

Usage: python eval_doccorner.py <dir with test-data-*.parquet> <model.onnx> [<model.onnx> ...]

Each model sees what the app gives it: the camera's luma plane, box-filtered to 192 x 192 exactly as
MlDocumentDetector.shrinkInto does, then (y / 255 - 0.5) / 0.5. "Found" is the app's gate: presence
probability >= 0.35 and a convex quad of at least 2 % of the frame (MlDocumentDetector.interpret).
"""
import glob
import sys

import cv2
import numpy as np
import onnxruntime as ort
import pyarrow.parquet as pq
from shapely.geometry import Polygon

S = 192
FLOOR = 0.35


def app_shrink(g):
    h, w = g.shape
    y0 = np.arange(S) * h // S
    y1 = np.maximum(y0 + 1, (np.arange(S) + 1) * h // S)
    x0 = np.arange(S) * w // S
    x1 = np.maximum(x0 + 1, (np.arange(S) + 1) * w // S)
    if h < S or w < S:
        out = np.empty((S, S), np.float32)
        for a in range(S):
            for b in range(S):
                out[a, b] = g[y0[a]:y1[a], x0[b]:x1[b]].astype(np.float32).mean()
        return (out / 255 - 0.5) / 0.5
    sums = np.add.reduceat(np.add.reduceat(g.astype(np.int64), y0, axis=0), x0, axis=1)
    mean = sums.astype(np.float32) / ((y1 - y0)[:, None] * (x1 - x0)[None, :]).astype(np.float32)
    return (mean / 255 - 0.5) / 0.5


def group_of(fn):
    if fn.startswith("negative"):
        return "negative"
    if fn.startswith("smartdoc"):
        return "smartdoc"
    if fn.startswith(("midv", "idcard", "id_detections", "ktp", "card")):
        return "id_card"
    if fn.startswith("receipt"):
        return "receipt"
    return "other_docs"


def plausible(q):
    p = np.clip(q.reshape(4, 2), 0, 1)
    signs = set()
    for i in range(4):
        a, b, c = p[i], p[(i + 1) % 4], p[(i + 2) % 4]
        cr = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if abs(cr) < 1e-9:
            return False
        signs.add(cr > 0)
    area = abs(sum(p[i, 0] * p[(i + 1) % 4, 1] - p[(i + 1) % 4, 0] * p[i, 1] for i in range(4))) / 2
    return len(signs) == 1 and area >= 0.02


def iou(a, b):
    pa, pb = Polygon(a.reshape(4, 2)).buffer(0), Polygon(b.reshape(4, 2)).buffer(0)
    u = pa.union(pb).area
    return pa.intersection(pb).area / u if u > 0 else 0.0


def main():
    data_dir, models = sys.argv[1], sys.argv[2:]
    sessions = [ort.InferenceSession(m, providers=["CPUExecutionProvider"]) for m in models]
    res = {m: [] for m in models}
    for f in sorted(glob.glob(data_dir + "/test-data-*.parquet")):
        for r in pq.read_table(f).to_pylist():
            bgr = cv2.imdecode(np.frombuffer(r["image"]["bytes"], np.uint8), cv2.IMREAD_COLOR)
            gray = cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)
            H, W = gray.shape
            x = app_shrink(gray)[None, None]
            neg = bool(r["is_negative"])
            gt = None if neg else np.array([r[f"corner_{c}_{a}"] for c in ("tl", "tr", "br", "bl") for a in ("x", "y")], np.float32)
            for m, s in zip(models, sessions):
                c, p = s.run(None, {"luma": x})
                q = c[0].astype(np.float32)
                conf = float(1 / (1 + np.exp(-p[0, 0])))
                score = conf if plausible(q) else 0.0  # what the app's gate compares with its floor
                row = {"group": group_of(r["filename"]), "neg": neg, "found": score >= FLOOR, "score": score}
                if not neg:
                    scale = np.array([W, H] * 4, np.float32)
                    err = np.linalg.norm(((q - gt) * scale).reshape(4, 2), axis=1).max() / max(W, H)
                    row.update(worst=float(err), iou=iou(q * scale, gt * scale))
                res[m].append(row)
        print("done", f.replace("\\", "/").split("/")[-1], flush=True)

    def summary(rows):
        pos = [r for r in rows if not r["neg"]]
        neg = [r for r in rows if r["neg"]]
        out = {}
        if pos:
            out["n"] = len(pos)
            out["iou90_found"] = 100 * np.mean([r["found"] and r["iou"] >= 0.9 for r in pos])
            out["iou90_any"] = 100 * np.mean([r["iou"] >= 0.9 for r in pos])
            out["within2pct"] = 100 * np.mean([r["worst"] <= 0.02 for r in pos])
            out["found"] = 100 * np.mean([r["found"] for r in pos])
            out["median_iou"] = float(np.median([r["iou"] for r in pos]))
        if neg:
            out["false_page"] = 100 * np.mean([r["found"] for r in neg])
        return out

    for m in models:
        rows = res[m]
        print(f"\n== {m}")
        not_sd = [r for r in rows if r["group"] != "smartdoc"]
        print("  all but smartdoc:", {k: round(v, 3) for k, v in summary(not_sd).items()})
        for g in ("other_docs", "id_card", "receipt", "smartdoc", "negative"):
            print(f"  {g}:", {k: round(v, 3) for k, v in summary([r for r in rows if r["group"] == g]).items()})
        negs = np.sort([r["score"] for r in rows if r["neg"]])
        pos = [r for r in not_sd if not r["neg"]]
        for fp in (0.2, 0.1, 0.05):
            t = float(np.quantile(negs, 1 - fp)) + 1e-9
            ok = np.mean([r["score"] >= t and r["iou"] >= 0.9 for r in pos]) * 100
            print(f"  at {fp * 100:.0f}% false pages (floor {t:.3f}): IoU>=0.9 and found {ok:.1f}%")


if __name__ == "__main__":
    main()
