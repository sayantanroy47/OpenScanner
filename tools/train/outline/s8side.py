"""S8: where the final outline's sides sit against the label, in the true page's frame (share of the page; > 0 is inside)."""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from s8score import H, apply
gt = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
sizes = json.load(open("D:/OpenScannerData/r4_S8/sets/sizes.json"))
recs = {json.loads(l)["id"]: json.loads(l) for l in open(sys.argv[1])}
key = sys.argv[2] if len(sys.argv) > 2 else "final"
for st in "ms":
    offs = []
    for k, g in gt.items():
        if g["set"] != st or not recs[k].get(key): continue
        w, h = sizes[k][:2]
        G = np.array(g["gt"]).reshape(4, 2) * [w, h]; Q = np.array(recs[k][key]).reshape(4, 2) * [w, h]
        s = min(range(4), key=lambda s: np.linalg.norm(np.roll(G, -s, 0) - Q, axis=1).sum()); G = np.roll(G, -s, 0)
        q = apply(H(G, [[0, 0], [1, 0], [1, 1], [0, 1]]), Q)
        offs.append([(q[0, 1] + q[1, 1]) / 2, 1 - (q[1, 0] + q[2, 0]) / 2, 1 - (q[2, 1] + q[3, 1]) / 2, (q[0, 0] + q[3, 0]) / 2])
    O = np.array(offs) * 100
    print(st, key, "inward offset %: p10/p25/p50/p75/p90", np.percentile(O, [10, 25, 50, 75, 90]).round(2),
          "sides >1% in", (O > 1).mean().round(3), ">1% out", (O < -1).mean().round(3))
