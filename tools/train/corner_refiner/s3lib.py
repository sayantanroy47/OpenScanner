"""S3 shared code on top of S1's harness: the chain as cached arrays, colour stills, paired statistics."""
import os, sys, json, time
import numpy as np
import cv2
HERE = os.path.dirname(os.path.abspath(__file__))
S1 = os.path.join(os.path.dirname(HERE), "S1-work")
S2 = os.path.join(os.path.dirname(HERE), "S2-work")
sys.path.insert(0, S1)
import s1lib, cnnref, quadrefiner
cv2.setNumThreads(2)
CACHE = "D:/OpenScannerData/s1_cache/s3"
os.makedirs(CACHE, exist_ok=True)
QR = "dist_pen=0.5,profile=1,polarity=region,cands=5,band=0.03"
QR_WIDE = "dist_pen=0.5,profile=1,polarity=region,cands=5"
TRUTH = json.load(open(os.path.join(s1lib.CACHE, "truth_aspect.json")))
MODELS = {"v3": s1lib.MODEL, "s2": os.path.join(S2, "runs", "s2_192.onnx")}


class Det(s1lib.Detector):
    def __init__(self, model="v3"):
        import onnxruntime as ort
        o = ort.SessionOptions()
        o.intra_op_num_threads = 1
        o.inter_op_num_threads = 1
        self.sess = ort.InferenceSession(MODELS[model], o, providers=["CPUExecutionProvider"])


def colour640(s):
    """BGR still at 640 on its long edge; cached as high-quality JPEG."""
    p = os.path.join(CACHE, "bgr640", s["id"] + ".jpg")
    if os.path.exists(p):
        return cv2.imread(p, cv2.IMREAD_COLOR)
    im = cv2.imread(s["path"], cv2.IMREAD_REDUCED_COLOR_2 if s["set"] == "m" else cv2.IMREAD_COLOR)
    im = s1lib.shrink(im, 640)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    cv2.imwrite(p, im, [cv2.IMWRITE_JPEG_QUALITY, 96])
    return im


def redetect(det, st, q, g=0.15):
    H, W = st.shape
    P = q * [W, H]
    x0, y0 = P.min(0); x1, y1 = P.max(0)
    bw, bh = x1 - x0, y1 - y0
    x0 = int(max(0, x0 - g * bw)); y0 = int(max(0, y0 - g * bh))
    x1 = int(min(W, x1 + g * bw)); y1 = int(min(H, y1 + g * bh))
    if x1 - x0 > 32 and y1 - y0 > 32:
        q2, p2, ok2 = det(st[y0:y1, x0:x1])
        if ok2:
            return (q2 * [x1 - x0, y1 - y0] + [x0, y0]) / [W, H]
    return q


def finish(det, st, small, q, redet=True):
    """The S1 chain after the first outline: re-detect, corner CNN, narrow fit. Returns (found, placed, fitted)."""
    found = redetect(det, st, q) if redet else q
    q2, _ = cnnref.refine_k(small, found)
    placed = q2 if s1lib.convex(q2) else None
    if placed is not None:
        fitted = quadrefiner.run(QR, st, placed.astype(np.float32).copy()).astype(np.float64)
    else:
        fitted = quadrefiner.run(QR_WIDE, st, found.astype(np.float32).copy()).astype(np.float64)
    return found, (placed if placed is not None else found), fitted


def score_row(q, s, fw, fh):
    asp = s1lib.app_aspect(q, fw, fh, 1.25)
    return s1lib.metrics(q, s["gt"], fw, fh, asp, TRUTH.get(s["id"]))


def stats(rows, label):
    """rows: list of metric dicts (None for no page). S1's convention: no-page pages are left out of the tilt numbers."""
    n = len(rows)
    ok = [r for r in rows if r is not None]
    t = np.array([r["tilt"] for r in ok]); c = np.array([r["corner"] for r in ok])
    return dict(label=label, n=n, nopage=100 * (n - len(ok)) / max(1, n), corner50=float(np.median(c)), corner90=float(np.percentile(c, 90)),
                t2=float(np.mean(t > 2) * 100), t4=float(np.mean(t > 4) * 100), wrong=float(np.mean(c > 8) * 100),
                t2all=float((np.sum(t > 2) + n - len(ok)) / n * 100), wrongall=float((np.sum(c > 8) + n - len(ok)) / n * 100))


def fmt(d):
    return (f"{d['label']:>28} n={d['n']:4d} nopage {d['nopage']:.1f} corner {d['corner50']:.2f}/{d['corner90']:.2f} "
            f">2 {d['t2']:.1f} >4 {d['t4']:.1f} wrong {d['wrong']:.1f} | counting no-page as failed >2 {d['t2all']:.1f} wrong {d['wrongall']:.1f}")


def paired(a, b, key="tilt", thr=2.0, B=4000, seed=0):
    """a, b: metric dict lists, same pages. 95 % bootstrap CI of the difference (b-a) in percentage points of pages over thr.
    A no-page row counts as over the threshold in both arms' comparison."""
    A = np.array([1.0 if r is None else float(r[key] > thr) for r in a])
    Bm = np.array([1.0 if r is None else float(r[key] > thr) for r in b])
    rng = np.random.default_rng(seed)
    idx = rng.integers(0, len(A), (B, len(A)))
    d = (Bm[idx] - A[idx]).mean(1) * 100
    return float(A.mean() * 100), float(Bm.mean() * 100), float(np.percentile(d, 2.5)), float(np.percentile(d, 97.5)), int(((Bm == 0) & (A == 1)).sum()), int(((Bm == 1) & (A == 0)).sum())
