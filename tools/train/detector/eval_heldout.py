# SPDX-License-Identifier: AGPL-3.0-or-later
"""Measures exported detectors on the held-out split of the prepared sets (real.held_out), per source family.

Unlike eval_doccorner.py, these photos share no project with any scoreboard photo, so this is the cross-check when
training data and scoreboard come from the same publishers. Whole photos, no augmentation, the app's preprocessing
(eval_doccorner.app_shrink) and its gate.

Usage: python eval_heldout.py <model.onnx> [<model.onnx> ...]
"""
import json
import sys
from pathlib import Path

import cv2
import numpy as np
import onnxruntime as ort

from eval_doccorner import FLOOR, app_shrink, iou, plausible
from real import DEFAULT_ROOT, NEGATIVE_SETS, family_of, held_out, page_sets


def rows(root):
    out = []
    for s in page_sets(root) + NEGATIVE_SETS:
        for line in (Path(root) / "sets" / s / "labels.jsonl").read_text(encoding="utf-8").splitlines():
            r = json.loads(line)
            if held_out(r):
                r["path"] = str(Path(root) / "sets" / s / r["file"])
                out.append(r)
    return out


def main():
    models = sys.argv[1:]
    sessions = [ort.InferenceSession(m, providers=["CPUExecutionProvider"]) for m in models]
    data = rows(DEFAULT_ROOT)
    res = {m: {} for m in models}
    for r in data:
        g = cv2.imread(r["path"], cv2.IMREAD_GRAYSCALE)
        h, w = g.shape
        x = app_shrink(g)[None, None]
        fam = "negatives" if not r["present"] else (family_of(r["source"]) or r["source"]).rstrip("_")
        for m, s in zip(models, sessions):
            c, p = s.run(None, {"luma": x})
            q = c[0].astype(np.float32)
            conf = float(1 / (1 + np.exp(-p[0, 0])))
            found = conf >= FLOOR and plausible(q)
            e = {"found": found}
            if r["present"]:
                gt = np.array(r["corners"], np.float32)
                scale = np.array([w, h] * 4, np.float32)
                e["worst"] = float(np.linalg.norm(((q - gt) * scale).reshape(4, 2), axis=1).max() / max(w, h))
                e["iou"] = iou(q * scale, gt * scale)
            res[m].setdefault(fam, []).append(e)
    for m in models:
        print(f"\n== {m}")
        for fam, es in sorted(res[m].items()):
            if fam == "negatives":
                print(f"  {fam:16s} n={len(es):5d}  false page {100 * np.mean([e['found'] for e in es]):5.1f}%")
            else:
                ok = np.mean([e["found"] and e["iou"] >= 0.9 for e in es]) * 100
                w2 = np.mean([e["worst"] <= 0.02 for e in es]) * 100
                fd = np.mean([e["found"] for e in es]) * 100
                print(f"  {fam:16s} n={len(es):5d}  IoU>=0.9 and found {ok:5.1f}%  within 2% {w2:5.1f}%  found {fd:5.1f}%")


if __name__ == "__main__":
    main()
