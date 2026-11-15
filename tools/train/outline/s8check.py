"""S8: how well a flag finds the wrong outlines: the shipped check alone, and with the first outline's disagreement (the largest
corner distance between the judged outline and the other candidates: page-mask fit, its corner head, page_corners_v3)."""
import json, sys
import numpy as np
rows = json.load(open(sys.argv[1]))           # s8score rows of the chain
first = json.load(open(sys.argv[2]))          # s8first output for the same photos
def d(a, b): return None if a is None or b is None else float(np.max(np.linalg.norm(np.array(a) - np.array(b), axis=1)))
def dis(v):
    if not v["pick"]: return 1.0
    p = v[v["pick"]]
    ds = [d(p, v[c]) for c in ("fit", "head", "reg") if c != v["pick"] and v[c] is not None]
    return max(ds) if ds else 0.0
for st in "ms":
    K = [k for k, r in rows.items() if r["set"] == st]
    y = np.array([rows[k]["wrong"] for k in K]); old = np.array([rows[k]["doubtful"] for k in K])
    x = np.array([dis(first[k]) for k in K])
    print(st, "n", len(K), "wrong", y.sum(), "| shipped: recall %.2f false %.2f" % (old[y].mean(), old[~y].mean()))
    for t in (0.01, 0.015, 0.02, 0.03, 0.05):
        f = old | (x > t)
        print("   dis>%.3f: recall %.2f, flags good %.2f, all flagged %.2f" % (t, f[y].mean(), f[~y].mean(), f.mean()))
