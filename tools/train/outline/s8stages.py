"""S8: corner error (% of page diagonal) at each step of the still chain (first look, re-detect, corner model, line fit, EdgeSnap),
from a harness run with S8_FEATURES set. python -I s8stages.py <harness.jsonl>"""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from s8first import err
gt = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
sizes = json.load(open("D:/OpenScannerData/r4_S8/sets/sizes.json"))
recs = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
q = lambda v: None if v is None else np.array(v).reshape(4, 2)
for st in "ms":
    E = {k: [] for k in ("first", "found", "placed", "fitted", "final")}
    for r in recs:
        g = gt.get(r["id"])
        if not g or g["set"] != st or not r.get("final"):
            continue
        w, h = sizes[r["id"]][:2]
        for k in E:
            e = err(q(r.get(k)), g["gt"], w, h) if r.get(k) is not None else None
            E[k].append(99 if e is None else e)
    print(st, " | ".join(f"{k}: p50 {np.median(v):.2f} >2% {np.mean(np.array(v) > 2) * 100:.1f} >8% {np.mean(np.array(v) > 8) * 100:.1f}" for k, v in E.items()))
