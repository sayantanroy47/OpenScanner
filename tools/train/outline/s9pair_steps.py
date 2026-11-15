"""S9: pages where one chain step is right and another wrong, per set (<harness.jsonl with S8_FEATURES> stepA stepB [set])."""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from s8score import estimate_aspect, page_metrics
gt = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
sizes = json.load(open("D:/OpenScannerData/r4_S8/sets/sizes.json"))
recs = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
a, b = sys.argv[2], sys.argv[3]; st = sys.argv[4] if len(sys.argv) > 4 else "s"
def m(r, key):
    g = gt[r["id"]]; w, h = sizes[r["id"]][:2]; q = np.array(r[key]).reshape(4, 2)
    return page_metrics(q, np.array(g["gt"]).reshape(4, 2), w, h, estimate_aspect(q, w, h), g.get("aspect"))
ab = ba = 0
for r in recs:
    if r["id"] not in gt or gt[r["id"]]["set"] != st or not r.get(a) or not r.get(b): continue
    ma, mb = m(r, a), m(r, b)
    if not ma["wrong"] and mb["wrong"]: ab += 1; print(f"{r['id']} {a} ok ({ma['corner']:.2f}%/{ma['tilt']:.1f}) {b} wrong ({mb['corner']:.2f}%/{mb['tilt']:.1f})")
    if ma["wrong"] and not mb["wrong"]: ba += 1; print(f"{r['id']} {a} wrong ({ma['corner']:.2f}%/{ma['tilt']:.1f}) {b} ok ({mb['corner']:.2f}%/{mb['tilt']:.1f})")
print(f"{a} ok & {b} wrong: {ab}; {a} wrong & {b} ok: {ba}")
