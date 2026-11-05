"""Fits the final switch on the whole training split: luma evidence, six features, offers cut to three. Writes sel_final.json."""
import sys, os, json
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
_a = sys.argv
sys.argv = _a[:1]
import reduce as R
sys.argv = _a
from s3lib import *
import evidence as E

COL = len(sys.argv) > 1
for i, r in R.res.items():
    if not r["ok"] or COL:
        continue
    r["cur"]["fC"] = r["cur"]["fL"]
    for c in r["cands"]:
        c["fC"] = c["fL"]
idx = [0, 1, 8, 9, 10, 11]
tr = [i for i, r in R.res.items() if not r["held"]]
w, sd = R.fitw(tr, idx, 3)
print({E.NAMES[k]: round(float(v), 4) for k, v in zip(idx, w)})
print({E.NAMES[k]: round(float(v), 5) for k, v in zip(idx, sd)})
json.dump(dict(w=w.tolist(), sd=sd.tolist(), margin=3.0, names=[E.NAMES[k] for k in idx]), open(os.path.join(HERE, "sel_final_c.json" if COL else "sel_final.json"), "w"), indent=1)
