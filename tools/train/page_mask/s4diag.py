"""S4: first-stage diagnosis on held-out photographs: corner error (% diag, max corner) of the first outline from
(a) the regressor, (b) the mask model's corner head, (c) the mask fit, (d) the mask's IoU with the label's page.
python -I diag.py <seg onnx name> [regressor v3|s2]"""
import os, sys, pickle
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import numpy as np, cv2
import s4chain as C, maskquad
from s3lib import s1lib


def err(q, gt):
    if q is None:
        return 100.0
    shift = min(range(4), key=lambda k: np.linalg.norm(np.roll(gt, -k, 0) - q, axis=1).sum())
    G = np.roll(gt, -shift, 0)
    d = (np.linalg.norm(G[2] - G[0]) + np.linalg.norm(G[3] - G[1])) / 2
    return float(np.max(np.linalg.norm(q - G, axis=1)) / d * 100)


def main():
    seg = C.SegDet(os.path.join(HERE, "runs", sys.argv[1]))
    reg = C.Det(sys.argv[2] if len(sys.argv) > 2 else "s2")
    data = [s for s in s1lib.samples() if s1lib.holdout(s)]
    rows = {}
    for s in data:
        st, fw, fh = s1lib.still(s)
        img, coords, p, mask = seg.run(st)
        H, W = img.shape
        gtpx = s["gt"] * [W, H]
        qm = maskquad.quad(mask.astype(np.float64), W, H)
        qr, pr, okr = reg(st)
        n = mask.shape[0]
        tgt = np.zeros((n, n), np.uint8)
        cv2.fillPoly(tgt, [np.int32(np.round(s["gt"] * n * 8))], 1, shift=3)
        pm = mask > 0
        iou = (pm & (tgt > 0)).sum() / max(1, (pm | (tgt > 0)).sum())
        rows[s["id"]] = dict(set=s["set"], reg=err(qr * [W, H], gtpx) if okr else 100.0, head=err(coords * [W, H], gtpx),
                             fit=err(None if qm is None else qm * [W, H], gtpx), iou=float(iou), p=p)
    pickle.dump(rows, open(os.path.join(HERE, "results", "diag_" + sys.argv[1] + ".pkl"), "wb"))
    for st in "ms":
        R = [r for r in rows.values() if r["set"] == st]
        for k in ("reg", "head", "fit"):
            v = np.array([r[k] for r in R])
            print(st, k, "p50 %.2f p90 %.2f >8%% %.1f%% >4%% %.1f%%" % (np.median(v), np.percentile(v, 90), np.mean(v > 8) * 100, np.mean(v > 4) * 100))
        i = np.array([r["iou"] for r in R])
        print(st, "mask IoU p50 %.3f <0.9 %.1f%% <0.8 %.1f%%" % (np.median(i), np.mean(i < .9) * 100, np.mean(i < .8) * 100))


if __name__ == "__main__":
    main()
