"""S4: the whole still chain with a choice of first stage, on S1's held-out photographs (or any list of samples).

python -I s4chain.py <name> <first-stage> [--procs 4] [--all] [--norescue] [--noredet]
first-stage:  v3 | s2 (page_corners regressors, as shipped / fair)  |  "seg|<onnx>[|coords]"  (S4 mask model; ':coords' uses its
              corner head instead of the mask fit)
The chain after the first outline is exactly S3's s3chain (and the Kotlin): re-detect on the crop grown 15 % with the same first
stage, corner CNN, narrow fit with the band tied to the outline, then the rescue when a side shows no edge (colour evidence).
Writes results/<name>.pkl: {id: dict(set, m=metrics or None, q=final quad, first=first quad, sw=rescued)}.
"""
import os, sys, pickle, json, time
HERE = os.path.dirname(os.path.abspath(__file__))
OLD = r"C:/Users/Sayantan/AppData/Local/Temp/claude/B--Github-Projects-OpenScanner-OpenScanner/5515221f-7c5c-49ef-ac53-66d1267a299c/scratchpad/audit"
S3W = os.path.join(OLD, "S3-work")
sys.path.insert(0, S3W)
sys.path.insert(0, HERE)
import numpy as np
import cv2
from s3lib import s1lib, cnnref, quadrefiner, Det, colour640, score_row, redetect, QR_WIDE
import s3chain as SC
import maskquad

cv2.setNumThreads(1)
SEL = json.load(open(os.path.join(S3W, "sel_final_c.json")))
FLOOR = 0.35


class SegDet:
    """The S4 mask model as a first stage, with the regressor's call contract: still -> (quad, presence, usable)."""

    def __init__(self, path, use_coords=False, size=256, refit=True, mode="fit", fallback=None, judge=None):
        import onnxruntime as ort
        o = ort.SessionOptions()
        o.intra_op_num_threads = 1
        o.inter_op_num_threads = 1
        self.sess = ort.InferenceSession(path, o, providers=["CPUExecutionProvider"])
        self.size, self.use_coords, self.refit = int(self.sess.get_inputs()[0].shape[2]), use_coords, refit
        self.last = None
        self.mode = mode
        self.fallback = Det(fallback) if fallback else None
        self.judge = Det(judge) if judge else None

    def run(self, still_img):
        img = s1lib.shrink(still_img, 640)
        if getattr(self, "kbox", False):  # Kotlin's box shrink (MlDocumentDetector.shrinkInto), as the app runs it
            from judge_ref import kshrink
            x = kshrink(img, self.size)
        else:
            x = cv2.resize(img, (self.size, self.size), interpolation=cv2.INTER_AREA).astype(np.float32)
            x = (x / 255 - 0.5) / 0.5
        coords, presence, mask = self.sess.run(["coords", "presence", "mask"], {"luma": x[None, None]})
        return img, coords.reshape(4, 2).astype(np.float64), float(1 / (1 + np.exp(-presence.ravel()[0]))), mask[0, 0]

    def __call__(self, still_img):
        img, coords, p, mask = self.run(still_img)
        self.last = mask
        H, W = img.shape
        if self.use_coords:
            q = np.clip(coords, 0, 1)
        elif self.mode == "cover":
            q = maskquad.quad_cover(mask.astype(np.float64), W, H, head=coords)
        elif self.mode == "coverh":
            q = maskquad.quad_cover(mask.astype(np.float64), W, H)
        else:
            q = maskquad.quad(mask.astype(np.float64), W, H, refit=self.refit)
        if q is None:
            usable = False
            q = np.clip(coords, 0, 1)
        else:
            q = np.clip(q, 0, 1)
            usable = p >= FLOOR and s1lib.convex(q) and s1lib.area(q) >= 0.02
        if self.judge is not None:  # the mask picks between its own outline, its corner head's and the regressor's
            n = mask.shape[0]
            P = 1 / (1 + np.exp(-mask.astype(np.float64)))
            cands = [(q, usable)] if usable else []
            hq = np.clip(coords, 0, 1)
            if s1lib.convex(hq) and s1lib.area(hq) >= 0.02 and p >= FLOOR:
                cands.append((hq, True))
            rq, rp, rok = self.judge(still_img)
            if rok:
                cands.append((rq, True))
            if cands:
                best = max(cands, key=lambda c: maskquad.dice(P, maskquad.soft_quad(c[0] * n, n)))
                return best[0], max(p, rp if rok else 0), True
        if not usable and self.fallback is not None:
            return self.fallback(still_img)
        return q, p, usable


class KDet:
    """A regressor fed by Kotlin's box shrink, for the judge's parity run."""

    def __init__(self, model):
        self.d = Det(model)

    def __call__(self, still_img):
        from judge_ref import kshrink
        x = kshrink(s1lib.shrink(still_img, 640), 192)
        coords, presence = self.d.sess.run(["coords", "presence"], {"luma": x[None, None]})
        q = np.clip(coords.reshape(4, 2), 0, 1).astype(np.float64)
        p = float(1 / (1 + np.exp(-presence.ravel()[0])))
        return q, p, p >= FLOOR and s1lib.convex(q) and s1lib.area(q) >= 0.02


def make_det(spec):
    if spec in ("v3", "s2"):
        return Det(spec)
    parts = spec.split("|")  # seg|<onnx>[|coords][|norefit]; a bare name is looked up in runs/
    path = parts[1] if os.path.isabs(parts[1]) else os.path.join(HERE, "runs", parts[1])
    opts = parts[2:]
    mode = "cover" if "cover" in opts else "coverh" if "coverh" in opts else "fit"
    fb = next((o.split("=")[1] for o in opts if o.startswith("fallback=")), None)
    jd = next((o.split("=")[1] for o in opts if o.startswith("judge=")), None)
    d = SegDet(path, use_coords="coords" in opts, refit="norefit" not in opts, mode=mode, fallback=fb, judge=jd)
    if "kbox" in opts:
        d.kbox = True
        d.judge = KDet(jd)
    if "firstonly" in opts:
        d.rest = d.judge
    return d


def chain_one(det, s, redet=True, rescue=True):
    st, fw, fh = s1lib.still(s)
    small = s1lib.shrink(st, 640)
    q, p, ok = det(st)
    if not ok:
        return dict(set=s["set"], m=None, q=None, first=None, sw=False)
    rest = getattr(det, "rest", None) or det   # firstonly: the mask judges the first outline only
    found = redetect(rest, st, q) if redet else q
    q2, _ = cnnref.refine_k(small, found)
    placed = q2 if s1lib.convex(q2) else None
    if placed is None:
        fitted = quadrefiner.run(QR_WIDE, st, found.astype(np.float32).copy()).astype(np.float64)
        return dict(set=s["set"], m=score_row(fitted, s, fw, fh), q=fitted, first=q, sw=False)
    fitted = SC.fit(st, placed)
    sw = False
    if rescue:
        bgr = colour640(s)
        if bgr.shape[:2] != small.shape:
            bgr = cv2.resize(bgr, (small.shape[1], small.shape[0]), interpolation=cv2.INTER_AREA)
        fitted, sw, _ = SC.rescue(rest, st, small, fitted, np.array(SEL["w"]), np.array(SEL["sd"]), SEL["margin"], bgr)
    return dict(set=s["set"], m=score_row(fitted, s, fw, fh), q=fitted, first=q, sw=sw)


_det = None


def _work(job):
    global _det
    spec, s, redet, rescue = job
    if _det is None:
        _det = make_det(spec)
    t0 = time.perf_counter()
    r = chain_one(_det, s, redet, rescue)
    r["sec"] = time.perf_counter() - t0
    return s["id"], r


def run(spec, data, redet=True, rescue=True, procs=4):
    from multiprocessing import get_context
    jobs = [(spec, s, redet, rescue) for s in data]
    out = {}
    if procs <= 1:
        for j in jobs:
            k, r = _work(j)
            out[k] = r
        return out
    with get_context("spawn").Pool(procs) as pool:
        for k, r in pool.imap_unordered(_work, jobs, chunksize=4):
            out[k] = r
    return out


def main():
    name, spec = sys.argv[1], sys.argv[2]
    procs = int(sys.argv[sys.argv.index("--procs") + 1]) if "--procs" in sys.argv else 4
    data = [s for s in s1lib.samples() if s1lib.holdout(s) or "--all" in sys.argv]
    t0 = time.time()
    rows = run(spec, data, "--noredet" not in sys.argv, "--norescue" not in sys.argv, procs)
    os.makedirs(os.path.join(HERE, "results"), exist_ok=True)
    pickle.dump(rows, open(os.path.join(HERE, "results", name + ".pkl"), "wb"))
    from s3lib import stats, fmt
    for st in "ms":
        R = [r for r in rows.values() if r["set"] == st]
        print(name, fmt(stats([r["m"] for r in R], st)), "rescued", sum(r["sw"] for r in R))
    print("seconds", round(time.time() - t0))


if __name__ == "__main__":
    main()
