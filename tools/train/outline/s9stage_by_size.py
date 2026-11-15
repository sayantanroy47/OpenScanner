"""S9: per-step end-to-end metrics split by the page's share of the frame (label area). <harness.jsonl with S8_FEATURES>"""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from s8score import estimate_aspect, page_metrics
gt = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
sizes = json.load(open("D:/OpenScannerData/r4_S8/sets/sizes.json"))
recs = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
def area(q):
    q = np.array(q).reshape(4, 2); x, y = q[:, 0], q[:, 1]
    return 0.5 * abs(np.dot(x, np.roll(y, 1)) - np.dot(y, np.roll(x, 1)))
for st in "ms":
    for lo, hi in ((0, 0.15), (0.15, 0.25), (0.25, 0.4), (0.4, 1.01)):
        R = [r for r in recs if r["id"] in gt and gt[r["id"]]["set"] == st and lo <= area(gt[r["id"]]["gt"]) < hi]
        out = []
        for key in ("first", "found", "placed", "fitted", "final"):
            W = []
            for r in R:
                if not r.get(key): W.append(True); continue
                w, h = sizes[r["id"]][:2]; q = np.array(r[key]).reshape(4, 2); g = gt[r["id"]]
                m = page_metrics(q, np.array(g["gt"]).reshape(4, 2), w, h, estimate_aspect(q, w, h), g.get("aspect"))
                W.append(m["wrong"])
            out.append(f"{key} {np.mean(W)*100:.0f}")
        print(st, f"area {lo:.2f}-{hi:.2f} n={len(R)}", " | ".join(out))
