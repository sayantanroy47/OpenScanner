"""S4: the shipped still judge, step for step as Kotlin runs it (MlStillJudge / MaskQuad), and the host-test fixtures.

judge(img640) -> dict: the mask model and page_corners_v3 both read img640 shrunk by the Kotlin box filter
(MlDocumentDetector.shrinkInto), then the mask picks, by soft Dice, between its fitted outline, its corner head and the regressor.
python -I judge_ref.py <out dir>   writes page_mask/<name>.png (640 grey) and labels.csv with golden numbers.
"""
import os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import numpy as np, cv2
import onnxruntime as ort
import maskquad
FLOOR = 0.35
SEG = os.path.join(HERE, "runs", "seg_a.onnx")
V3 = r"B:/Github Projects/OpenScanner/OpenScanner/engine/imaging/ml/src/main/assets/models/detector/page_corners_v3.onnx"


def kshrink(img, size):
    h, w = img.shape
    out = np.zeros((size, size), np.float32)
    f = img.astype(np.int64)
    for oy in range(size):
        y0 = oy * h // size
        y1 = max(y0 + 1, (oy + 1) * h // size)
        for ox in range(size):
            x0 = ox * w // size
            x1 = max(x0 + 1, (ox + 1) * w // size)
            mean = np.float32(f[y0:y1, x0:x1].sum()) / np.float32((y1 - y0) * (x1 - x0))
            out[oy, ox] = (mean / np.float32(255) - np.float32(0.5)) / np.float32(0.5)
    return out


def sess(p):
    o = ort.SessionOptions(); o.intra_op_num_threads = 1
    return ort.InferenceSession(p, o, providers=["CPUExecutionProvider"])


def convex(q):
    s = 0
    for i in range(4):
        a, b, c = q[i], q[(i + 1) % 4], q[(i + 2) % 4]
        cr = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if abs(cr) < 1e-9:
            return False
        sg = 1 if cr > 0 else -1
        if s == 0:
            s = sg
        elif sg != s:
            return False
    return True


def area(q):
    x, y = q[:, 0], q[:, 1]
    return abs(np.dot(x, np.roll(y, -1)) - np.dot(y, np.roll(x, -1))) / 2


class Judge:
    def __init__(self):
        self.seg, self.v3 = sess(SEG), sess(V3)

    def __call__(self, img):
        H, W = img.shape
        coords, pres, mask = self.seg.run(["coords", "presence", "mask"], {"luma": kshrink(img, 256)[None, None]})
        p = float(1 / (1 + np.exp(-pres.ravel()[0])))
        L = mask[0, 0].astype(np.float64)
        n = L.shape[0]
        out = dict(p=p, fit=None, head=None, reg=None)
        q = maskquad.quad(L, W, H)
        if q is not None:
            q = np.clip(q, 0, 1)
            if p >= FLOOR and convex(q) and area(q) >= 0.02:
                out["fit"] = q
        hq = np.clip(coords.reshape(4, 2).astype(np.float64), 0, 1)
        if convex(hq) and area(hq) >= 0.02 and p >= FLOOR:
            out["head"] = hq
        rc, rp = self.v3.run(["coords", "presence"], {"luma": kshrink(img, 192)[None, None]})
        rq = np.clip(rc.reshape(4, 2).astype(np.float64), 0, 1)
        rp = float(1 / (1 + np.exp(-rp.ravel()[0])))
        if rp >= FLOOR and convex(rq) and area(rq) >= 0.02:
            out["reg"] = rq
        out["rp"] = rp
        P = 1 / (1 + np.exp(-L))
        dice = {}
        for k in ("fit", "head", "reg"):
            if out[k] is not None:
                dice[k] = maskquad.dice(P, maskquad.soft_quad(out[k] * n, n))
        out["dice"] = dice
        out["pick"] = max(dice, key=lambda k: dice[k]) if dice else None   # first of equals in fit, head, reg order
        return out


def main():
    sys.path.insert(0, os.path.join(r"C:/Users/Sayantan/AppData/Local/Temp/claude/B--Github-Projects-OpenScanner-OpenScanner/5515221f-7c5c-49ef-ac53-66d1267a299c/scratchpad/audit", "S3-work"))
    from s3lib import s1lib
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    S = {s["id"]: s for s in s1lib.samples()}
    ids = [f"m_mendeley_{n}" for n in (25, 50, 77, 400, 600, 812)] + ["m_mendeley_303", "m_mendeley_1067", "s_background01_datasheet005_frame_0025", "s_background04_paper005_frame_0013"]
    ids = [i for i in ids if i in S]
    j = Judge()
    f8 = lambda q: ",".join("" if q is None else "%.6f" % v for v in (q.ravel() if q is not None else [None] * 8))
    rows = ["# Six D2 photographs and four held-out ones (Mendeley corners, S. Dizaj, CC BY 4.0; SmartDoc ch1, CC BY 4.0) at 640 px grey.",
            "# Golden numbers from audit3/S4-work/judge_ref.py. Columns: file, presence, fit quad (8), head quad (8), regressor quad (8), dice fit, dice head, dice reg, pick",
            "file,p,fit,,,,,,,,head,,,,,,,,reg,,,,,,,,dfit,dhead,dreg,pick"]
    for k, i in enumerate(ids):
        st, fw, fh = s1lib.still(S[i])
        img = s1lib.shrink(st, 640)
        name = f"still_{k}.png"
        cv2.imwrite(os.path.join(out, name), img)
        r = j(img)
        d = r["dice"]
        rows.append(",".join([name, "%.6f" % r["p"], f8(r["fit"]), f8(r["head"]), f8(r["reg"]),
                              "%.6f" % d["fit"] if "fit" in d else "", "%.6f" % d["head"] if "head" in d else "",
                              "%.6f" % d["reg"] if "reg" in d else "", r["pick"] or ""]))
        print(i, name, img.shape, r["pick"], {k2: round(v, 4) for k2, v in d.items()})
    open(os.path.join(out, "labels.csv"), "w", newline="\n").write("\n".join(rows) + "\n")


if __name__ == "__main__":
    main()
