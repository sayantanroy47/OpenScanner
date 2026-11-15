"""S8: the end-to-end metrics (wrong, corner > 2 %, tilt > 2) as if the chain stopped after each step. <harness.jsonl with S8_FEATURES>"""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from s8score import estimate_aspect, page_metrics
gt = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
sizes = json.load(open("D:/OpenScannerData/r4_S8/sets/sizes.json"))
recs = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
for st in "ms":
    out = []
    for key in ("found", "placed", "fitted", "final"):
        W, C, T = [], [], []
        for r in recs:
            g = gt.get(r["id"])
            if not g or g["set"] != st: continue
            if not r.get(key):
                W.append(True); continue
            w, h = sizes[r["id"]][:2]
            q = np.array(r[key]).reshape(4, 2)
            m = page_metrics(q, np.array(g["gt"]).reshape(4, 2), w, h, estimate_aspect(q, w, h), g.get("aspect"))
            W.append(m["wrong"]); C.append(m["corner"] > 2); T.append(m["tilt"] > 2)
        out.append(f"{key}: wrong {np.mean(W)*100:.1f} c>2 {np.mean(C)*100:.1f} t>2 {np.mean(T)*100:.1f}")
    print(st, " | ".join(out))
