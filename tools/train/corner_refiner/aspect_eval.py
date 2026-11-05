"""Approach 3: which aspect estimate gives the page its true shape. python aspect_eval.py results/X.json VARIANT
Estimators: side average; Zhang-He unclamped; Zhang-He clamped +-8 % (shipped); Zhang-He with the camera's focal length
(what CameraCharacteristics gives: here the per-camera focal recovered in calib.py); each with and without snapping to a
known paper shape within a tolerance. Truth: SmartDoc = A4; Mendeley = its labelled corners with the camera's focal.
Only pages whose final corners are within 2 % (of the page diagonal) are scored as well, to see the estimator, not the miss."""
import os, sys, json
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib

PAPERS = [210 / 297, 8.5 / 11, 8.5 / 14, 148 / 210, 53.98 / 85.6, 176 / 250, 1.0]


def snap(a, tol):
    r = min(a, 1 / a)
    best = min(PAPERS, key=lambda p: abs(r / p - 1))
    if abs(r / best - 1) <= tol:
        return best if a < 1 else 1 / best
    return a


def main():
    res = json.load(open(sys.argv[1]))["rows"]
    v = sys.argv[2]
    focal = json.load(open(os.path.join(s1lib.CACHE, "focal.json")))
    truth = json.load(open(os.path.join(s1lib.CACHE, "truth_aspect.json")))
    by = {s["id"]: s for s in s1lib.samples()}
    base = np.load(os.path.join(s1lib.CACHE, "base.npz"))
    size = {i: (int(base["fw"][k]), int(base["fh"][k])) for k, i in enumerate(base["ids"])}
    for st in "ms":
        errs = {}
        good = []
        for r in res:
            if r["set"] != st or v not in r or r["id"] not in truth:
                continue
            s = by[r["id"]]
            fw, fh = size[r["id"]]
            key = f"{st}:{max(fw, fh)}x{min(fw, fh)}"
            if key not in focal:
                continue
            q = np.array(r[v]["q"])
            G = s["gt"] * [fw, fh]
            Q = q * [fw, fh]
            shift = min(range(4), key=lambda k: np.linalg.norm(np.roll(G, -k, axis=0) - Q, axis=1).sum())
            t = truth[r["id"]] if shift % 2 == 0 else 1 / truth[r["id"]]
            zh, _, simple = s1lib.zhang_he(q, fw, fh)
            zf, _, _ = s1lib.zhang_he(q, fw, fh, f=focal[key] * max(fw, fh))
            est = {"side average": simple, "Zhang-He": zh, "Zhang-He +-8% (shipped)": float(np.clip(zh, simple / 1.08, simple * 1.08)),
                   "focal known": zf}
            for tol in (0.03, 0.05):
                est[f"shipped + snap {int(tol*100)}%"] = snap(est["Zhang-He +-8% (shipped)"], tol)
                est[f"focal known + snap {int(tol*100)}%"] = snap(zf, tol)
            for k, a in est.items():
                errs.setdefault(k, []).append(abs(a / t - 1) * 100)
            good.append(r[v]["corner"] < 2)
        good = np.array(good)
        print(f"== {st} ({v}) n={len(good)}, corners within 2 %: {good.sum()}")
        for k, e in errs.items():
            e = np.array(e)
            print(f"  {k:>26}: all p50 {np.median(e):5.2f} p90 {np.percentile(e, 90):6.2f} >3% {np.mean(e > 3) * 100:5.1f}% "
                  f"| good corners p50 {np.median(e[good]):5.2f} p90 {np.percentile(e[good], 90):6.2f} >3% {np.mean(e[good] > 3) * 100:5.1f}%")


if __name__ == "__main__":
    main()
