"""How wrong may the focal length be? Aspect error with the focal scaled, and with wider clamps when it is unknown."""
import os, sys, json
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib
res = json.load(open(sys.argv[1]))["rows"]; v = sys.argv[2]
focal = json.load(open(os.path.join(s1lib.CACHE, "focal.json")))
truth = json.load(open(os.path.join(s1lib.CACHE, "truth_aspect.json")))
by = {s["id"]: s for s in s1lib.samples()}
base = np.load(os.path.join(s1lib.CACHE, "base.npz"))
size = {i: (int(base["fw"][k]), int(base["fh"][k])) for k, i in enumerate(base["ids"])}
for st in "ms":
    E = {}
    for r in res:
        if r["set"] != st or v not in r or r["id"] not in truth or r[v]["corner"] >= float(os.environ.get("MAXC", "2")):
            continue
        fw, fh = size[r["id"]]; key = f"{st}:{max(fw, fh)}x{min(fw, fh)}"
        if key not in focal: continue
        q = np.array(r[v]["q"]); G = by[r["id"]]["gt"] * [fw, fh]; Q = q * [fw, fh]
        shift = min(range(4), key=lambda k: np.linalg.norm(np.roll(G, -k, axis=0) - Q, axis=1).sum())
        t = truth[r["id"]] if shift % 2 == 0 else 1 / truth[r["id"]]
        for fs in (0.7, 0.8, 0.9, 1.0, 1.1, 1.25, 1.5):
            a, _, _ = s1lib.zhang_he(q, fw, fh, f=focal[key] * max(fw, fh) * fs)
            E.setdefault(f"focal x{fs}", []).append(abs(a / t - 1) * 100)
        zh, _, simple = s1lib.zhang_he(q, fw, fh)
        for c in (1.08, 1.15, 1.25, 1.5):
            E.setdefault(f"unknown, clamp {c}", []).append(abs(np.clip(zh, simple / c, simple * c) / t - 1) * 100)
    print(f"== {st} good corners n={len(E['focal x1.0'])}")
    for k, e in E.items():
        e = np.array(e); print(f"  {k:>20}: p50 {np.median(e):5.2f} p90 {np.percentile(e, 90):6.2f} >3% {np.mean(e > 3) * 100:5.1f}%")
