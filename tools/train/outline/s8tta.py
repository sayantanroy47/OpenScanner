"""S8: first-look experiments on held-out stills (Python reference of MlStillJudge with the fast box shrink): a page-mask model,
optionally with its mirror image averaged in (flip), judged against page_corners_v3 as the app does.
python -I s8tta.py <mask.onnx> <out.json> [--flip]"""
import json, os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE); sys.path.insert(0, os.path.join(HERE, "..", "page_mask"))
import numpy as np
import onnxruntime as ort
import maskquad
from fastshrink import kshrink
from s8first import app_grey, kbox, err, ASSETS
FLOOR = 0.35


def sess(p):
    o = ort.SessionOptions(); o.intra_op_num_threads = 2
    return ort.InferenceSession(p, o, providers=["CPUExecutionProvider"])


def convex_area_ok(q):
    s = 0
    for i in range(4):
        a, b, c = q[i], q[(i + 1) % 4], q[(i + 2) % 4]
        cr = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if abs(cr) < 1e-9: return False
        sg = 1 if cr > 0 else -1
        if s == 0: s = sg
        elif sg != s: return False
    x, y = q[:, 0], q[:, 1]
    return abs(np.dot(x, np.roll(y, -1)) - np.dot(y, np.roll(x, -1))) / 2 >= 0.02


def main():
    mpath, out = sys.argv[1], sys.argv[2]
    flip = "--flip" in sys.argv
    seg, v3 = sess(mpath), sess(os.path.join(ASSETS, "page_corners_v3.onnx"))
    gt = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
    res = {}
    for line in open("D:/OpenScannerData/r4_S8/sets/heldout.tsv"):
        if not line.strip(): continue
        k, p = line.rstrip("\n").split("\t")
        img = kbox(app_grey(p), 640); H, W = img.shape
        x = kshrink(img, 256)[None, None]
        c, pr, m = seg.run(["coords", "presence", "mask"], {"luma": x})
        L = m[0, 0].astype(np.float64); head = np.clip(c.reshape(4, 2).astype(np.float64), 0, 1)
        pp = float(1 / (1 + np.exp(-pr.ravel()[0])))
        if flip:
            c2, pr2, m2 = seg.run(["coords", "presence", "mask"], {"luma": x[..., ::-1].copy()})
            L = (L + m2[0, 0, :, ::-1].astype(np.float64)) / 2
            pp = (pp + float(1 / (1 + np.exp(-pr2.ravel()[0])))) / 2
        q = maskquad.quad(L, W, H)
        fit = np.clip(q, 0, 1) if q is not None else None
        cands = {}
        if fit is not None and pp >= FLOOR and convex_area_ok(fit): cands["fit"] = fit
        if pp >= FLOOR and convex_area_ok(head): cands["head"] = head
        rc, rp = v3.run(["coords", "presence"], {"luma": kshrink(img, 192)[None, None]})
        rq = np.clip(rc.reshape(4, 2).astype(np.float64), 0, 1); rp = float(1 / (1 + np.exp(-rp.ravel()[0])))
        if rp >= FLOOR and convex_area_ok(rq): cands["reg"] = rq
        P = 1 / (1 + np.exp(-L)); n = L.shape[0]
        dice = {kk: maskquad.dice(P, maskquad.soft_quad(v * n, n)) for kk, v in cands.items()}
        pick = max(dice, key=lambda kk: dice[kk]) if dice else None
        spread = max([float(np.max(np.linalg.norm(cands[pick] - v, axis=1))) for kk, v in cands.items() if kk != pick], default=0.0) if pick else 1.0
        g = gt[k]["gt"]
        res[k] = dict(pick=pick, spread=spread, p=pp, e_pick=err(cands[pick], g, W, H) if pick else None,
                      **{"e_" + kk: err(v, g, W, H) for kk, v in cands.items()}, quads={kk: v.tolist() for kk, v in cands.items()})
    json.dump(res, open(out, "w"))
    for st in "ms":
        R = [v for kk, v in res.items() if gt[kk]["set"] == st]
        f = lambda key: "%.1f/%.1f" % (np.mean([v.get(key) is None or v.get(key) > 8 for v in R]) * 100, np.mean([v.get(key) is None or v.get(key) > 2 for v in R]) * 100)
        print(os.path.basename(mpath), "flip" if flip else "", st, len(R), "fit", f("e_fit"), "head", f("e_head"), "picked", f("e_pick"))


if __name__ == "__main__":
    main()
