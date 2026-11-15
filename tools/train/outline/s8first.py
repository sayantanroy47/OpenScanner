"""S8: the first outline of each held-out still, as the app reads it (MlStillJudge: page_mask fit / head / page_corners_v3, picked by
soft Dice), with each candidate's error against the label. Python reference of the Kotlin first stage (judge_ref.py), fed the
app's own grey (Rec. 601 integer luma) and its box shrink.

python -I s8first.py <out.json> [--mask path.onnx] [--corners path.onnx] [--list heldout.tsv]
"""
import json, os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "page_mask"))
import numpy as np, cv2
import maskquad
import judge_ref as J

ASSETS = "D:/OpenScannerData/wt-b13/engine/imaging/ml/src/main/assets/models/detector"


def app_grey(path):
    bgr = cv2.imread(path, cv2.IMREAD_COLOR).astype(np.int32)
    return ((bgr[..., 2] * 77 + bgr[..., 1] * 150 + bgr[..., 0] * 29) >> 8).astype(np.uint8)


def kbox(img, edge):
    """LumaImage.shrunkTo: integer box filter to the long edge."""
    h, w = img.shape
    if max(h, w) <= edge:
        return img
    ow, oh = max(1, w * edge // max(w, h)), max(1, h * edge // max(w, h))
    if w % ow == 0 and h % oh == 0 and w // ow == h // oh:
        k = w // ow
        return (img.reshape(oh, k, ow, k).astype(np.int32).sum(axis=(1, 3)) // (k * k)).astype(np.uint8)
    out = np.zeros((oh, ow), np.uint8)
    f = img.astype(np.int64)
    for oy in range(oh):
        y0 = oy * h // oh; y1 = max(y0 + 1, (oy + 1) * h // oh)
        for ox in range(ow):
            x0 = ox * w // ow; x1 = max(x0 + 1, (ox + 1) * w // ow)
            out[oy, ox] = f[y0:y1, x0:x1].sum() // ((y1 - y0) * (x1 - x0))
    return out


def err(q, gt, w, h):
    if q is None:
        return None
    Q, G = np.asarray(q) * [w, h], np.asarray(gt) * [w, h]
    shift = min(range(4), key=lambda k: np.linalg.norm(np.roll(G, -k, axis=0) - Q, axis=1).sum())
    G = np.roll(G, -shift, axis=0)
    diag = (np.linalg.norm(G[2] - G[0]) + np.linalg.norm(G[3] - G[1])) / 2
    return float(np.max(np.linalg.norm(Q - G, axis=1)) / diag * 100)


def main():
    out = sys.argv[1]
    a = sys.argv
    J.SEG = a[a.index("--mask") + 1] if "--mask" in a else os.path.join(ASSETS, "page_mask_v1.onnx")
    J.V3 = a[a.index("--corners") + 1] if "--corners" in a else os.path.join(ASSETS, "page_corners_v3.onnx")
    lst = a[a.index("--list") + 1] if "--list" in a else "D:/OpenScannerData/r4_S8/sets/heldout.tsv"
    gt = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
    judge = J.Judge()
    res = {}
    for line in open(lst):
        if not line.strip():
            continue
        k, p = line.rstrip("\n").split("\t")
        img = kbox(app_grey(p), 640)
        h, w = img.shape
        r = judge(img)
        g = gt.get(k, {}).get("gt")
        row = dict(p=r["p"], rp=r["rp"], pick=r["pick"], dice=r["dice"])
        for c in ("fit", "head", "reg"):
            row[c] = None if r[c] is None else r[c].tolist()
            if g:
                row["e_" + c] = err(r[c], g, w, h)
        res[k] = row
    json.dump(res, open(out, "w"))
    if gt:
        for st in "ms":
            R = [v for k, v in res.items() if k in gt and gt[k]["set"] == st]
            def rate(key):
                e = [v.get(key) for v in R]
                return np.mean([x is None or x > 8 for x in e]) * 100, np.mean([x is None or x > 2 for x in e]) * 100
            pick = [v["e_" + v["pick"]] if v["pick"] else None for v in R]
            best = [min([x for x in (v["e_fit"], v["e_head"], v["e_reg"]) if x is not None], default=None) for v in R]
            f = lambda e: (np.mean([x is None or x > 8 for x in e]) * 100, np.mean([x is None or x > 2 for x in e]) * 100)
            print(st, len(R), "  >8%% / >2%% off:  fit %.1f/%.1f  head %.1f/%.1f  reg %.1f/%.1f  picked %.1f/%.1f  oracle %.1f/%.1f" % (
                *rate("e_fit"), *rate("e_head"), *rate("e_reg"), *f(pick), *f(best)))


if __name__ == "__main__":
    main()
