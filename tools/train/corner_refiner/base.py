"""Runs the shipped chain on every sample and caches it: detector at 640->192 on the 1280 still, then QuadRefiner.
Output: D:/OpenScannerData/s1_cache/base.npz (ids, det, pres, usable, qr, fw, fh, t_qr)."""
import os, sys, time
from multiprocessing import Pool
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib, quadrefiner

VARIANT = "dist_pen=0.5,profile=1,polarity=region,cands=5"   # the shipped QuadRefiner settings
_det = None


def work(s):
    global _det
    if _det is None:
        _det = s1lib.Detector()
    st, fw, fh = s1lib.still(s)
    q, p, ok = _det(st)
    t0 = time.perf_counter()
    qr = quadrefiner.run(VARIANT, st, q.astype(np.float32).copy()).astype(np.float64)
    return s["id"], q, p, ok, qr, fw, fh, time.perf_counter() - t0


def main():
    data = s1lib.samples()
    with Pool(6) as pool:
        res = pool.map(work, data, chunksize=8)
    ids = [r[0] for r in res]
    np.savez(os.path.join(s1lib.CACHE, "base.npz"), ids=np.array(ids), det=np.array([r[1] for r in res]),
             pres=np.array([r[2] for r in res]), usable=np.array([r[3] for r in res]), qr=np.array([r[4] for r in res]),
             fw=np.array([r[5] for r in res]), fh=np.array([r[6] for r in res]), t_qr=np.array([r[7] for r in res]))
    print("done", len(ids))


if __name__ == "__main__":
    main()
