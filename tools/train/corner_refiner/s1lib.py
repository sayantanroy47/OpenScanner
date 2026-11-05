"""S1 shared harness: data, the app's chain (detector -> QuadRefiner -> Zhang-He warp), and the straightness metrics.

Data (full-resolution stills, the way the camera hands them over):
  m  Mendeley corners, 1,078 phone photos (4128x2322 / 4128x3096), labels on the paper's edge
  s  SmartDoc ch1, every 12th labelled frame (1920x1080), A4 pages, marker-derived labels
Caches live in D:/OpenScannerData/s1_cache (stills at 1280, detector output).
"""
import hashlib, json, os, sys
import numpy as np
import cv2

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
MODEL = r"B:/Github Projects/OpenScanner/OpenScanner/engine/imaging/ml/src/main/assets/models/detector/page_corners_v3.onnx"
MENDELEY = r"D:/OpenScannerData/detector/sets/mendeley_corners"
MENDELEY_RAW = r"D:/OpenScannerData/detector/raw/mendeley_corners"
SMARTDOC = r"D:/OpenScannerData/s1_cache/smartdoc"
CACHE = r"D:/OpenScannerData/s1_cache"
DECODE_EDGE = 1280      # StillOutline.DECODE_EDGE
DETECTION_EDGE = 640    # StillOutline.DETECTION_EDGE
FLOOR = 0.35            # Detection.DETECTION_CONFIDENCE_FLOOR
A4 = 210 / 297


def samples(which="ms", smartdoc_step=2):
    out = []
    if "m" in which:
        for line in open(os.path.join(MENDELEY, "labels.jsonl")):
            r = json.loads(line)
            if not r.get("present"):
                continue
            key = os.path.basename(r["file"])[:-4]          # mendeley_12
            raw = os.path.join(MENDELEY_RAW, "(%s).jpg" % key.split("_", 1)[1].replace("_", " "))
            out.append(dict(id="m_" + key, set="m", path=raw, gt=np.array(r["corners"], np.float64).reshape(4, 2)))
    if "s" in which:
        rows = [json.loads(l) for l in open(os.path.join(SMARTDOC, "labels.jsonl"))]
        rows.sort(key=lambda r: r["file"])
        for k, r in enumerate(rows):
            if k % smartdoc_step:
                continue
            out.append(dict(id="s_" + r["file"][:-4], set="s", path=os.path.join(SMARTDOC, r["file"]),
                            gt=np.array(r["corners"], np.float64).reshape(4, 2)))
    return out


def holdout(s):
    """The refiner CNN's test split: SmartDoc's *005 documents and a hash-chosen 30 % of Mendeley."""
    if s["set"] == "s":
        return "005_frame" in s["id"]
    return int(hashlib.sha1(s["id"].encode()).hexdigest()[:8], 16) % 100 < 30


def full_grey(s):
    return cv2.imread(s["path"], cv2.IMREAD_GRAYSCALE)


def shrink(img, edge):
    h, w = img.shape[:2]
    if max(h, w) <= edge:
        return img
    sc = edge / max(h, w)
    return cv2.resize(img, (max(1, int(w * sc)), max(1, int(h * sc))), interpolation=cv2.INTER_AREA)


def still(s):
    """(grey still at DECODE_EDGE, full width, full height); cached."""
    p = os.path.join(CACHE, "still1280", s["id"] + ".npz")
    if os.path.exists(p):
        z = np.load(p)
        return z["img"], int(z["fw"]), int(z["fh"])
    g = full_grey(s)
    st = shrink(g, DECODE_EDGE)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    np.savez(p, img=st, fw=g.shape[1], fh=g.shape[0])
    return st, g.shape[1], g.shape[0]


class Detector:
    def __init__(self):
        import onnxruntime as ort
        o = ort.SessionOptions()
        o.intra_op_num_threads = 1
        self.sess = ort.InferenceSession(MODEL, o, providers=["CPUExecutionProvider"])

    def __call__(self, still_img):
        x = cv2.resize(shrink(still_img, DETECTION_EDGE), (192, 192), interpolation=cv2.INTER_AREA).astype(np.float32)
        x = (x / 255 - 0.5) / 0.5
        coords, presence = self.sess.run(["coords", "presence"], {"luma": x[None, None]})
        q = np.clip(coords.reshape(4, 2), 0, 1).astype(np.float64)
        p = float(1 / (1 + np.exp(-presence.ravel()[0])))
        usable = p >= FLOOR and convex(q) and area(q) >= 0.02
        return q, p, usable


def convex(P):
    s = 0
    for i in range(4):
        a, b, c = P[i], P[(i + 1) % 4], P[(i + 2) % 4]
        cr = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if abs(cr) < 1e-12:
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


# ---------------------------------------------------------------- aspect estimates
def zhang_he(q, w, h, f=None):
    """Unclamped Zhang-He aspect (w/h), the focal it implies, and the side average. q: 4x2 fractions TL,TR,BR,BL.
    With f given, that focal (pixels of the w x h picture) is used instead of the one recovered from the corners."""
    cx, cy = w / 2, h / 2
    m1 = np.array([q[0, 0] * w - cx, q[0, 1] * h - cy, 1.0])
    m2 = np.array([q[1, 0] * w - cx, q[1, 1] * h - cy, 1.0])
    m4 = np.array([q[2, 0] * w - cx, q[2, 1] * h - cy, 1.0])
    m3 = np.array([q[3, 0] * w - cx, q[3, 1] * h - cy, 1.0])
    d = lambda a, b: np.hypot(a[0] - b[0], a[1] - b[1])
    simple = ((d(m1, m2) + d(m3, m4)) / 2) / max(1e-9, (d(m1, m3) + d(m2, m4)) / 2)
    k2d = np.dot(np.cross(m2, m4), m3)
    k3d = np.dot(np.cross(m3, m4), m2)
    if abs(k2d) < 1e-9 or abs(k3d) < 1e-9:
        return simple, None, simple
    k2 = np.dot(np.cross(m1, m4), m3) / k2d
    k3 = np.dot(np.cross(m1, m4), m2) / k3d
    n2 = k2 * m2 - m1
    n3 = k3 * m3 - m1
    fe = None
    den = n2[2] * n3[2]
    if abs(den) > 1e-9:
        f2 = -(n2[0] * n3[0] + n2[1] * n3[1]) / den
        if f2 > 0:
            fe = float(np.sqrt(f2))
    fu = f if f is not None else fe
    if fu is None:
        return simple, fe, simple
    ws = (n2[0] / fu) ** 2 + (n2[1] / fu) ** 2 + n2[2] ** 2
    hs = (n3[0] / fu) ** 2 + (n3[1] / fu) ** 2 + n3[2] ** 2
    if hs <= 0 or ws <= 0:
        return simple, fe, simple
    return float(np.sqrt(ws / hs)), fe, simple


def app_aspect(q, w, h, clamp=1.08):
    """PerspectiveGeometry.estimateAspect: Zhang-He clamped to the side average times / divided by `clamp` (shipped 1.08)."""
    a, _, simple = zhang_he(q, w, h)
    return float(np.clip(a, simple / clamp, simple * clamp))


# ---------------------------------------------------------------- metrics
def homography_to_rect(qpx, ow, oh):
    dst = np.float32([[0, 0], [ow, 0], [ow, oh], [0, oh]])
    return cv2.getPerspectiveTransform(np.asarray(qpx, np.float32), dst).astype(np.float64)


def apply_h(H, P):
    P = np.asarray(P, np.float64)
    X = np.c_[P, np.ones(len(P))] @ H.T
    return X[:, :2] / X[:, 2:3]


def metrics(q, gt, fw, fh, aspect, true_aspect=None):
    """q, gt: 4x2 fractions; aspect: the w/h the warp uses. The straightness numbers of the page as it lands."""
    Q = q * [fw, fh]
    G = gt * [fw, fh]
    # Which corner is "top left" is a matter of convention for a page turned near 45 degrees, and a quarter turn is the
    # orientation model's job, so the labels are matched to the outline up to a cyclic shift.
    shift = min(range(4), key=lambda k: np.linalg.norm(np.roll(G, -k, axis=0) - Q, axis=1).sum())
    G = np.roll(G, -shift, axis=0)
    if true_aspect and shift % 2:
        true_aspect = 1 / true_aspect
    diag = (np.linalg.norm(G[2] - G[0]) + np.linalg.norm(G[3] - G[1])) / 2
    corner = np.max(np.linalg.norm(Q - G, axis=1)) / diag * 100
    ow = (np.linalg.norm(Q[1] - Q[0]) + np.linalg.norm(Q[2] - Q[3])) / 2
    oh = ow / aspect
    H = homography_to_rect(Q, ow, oh)
    g = apply_h(H, G)
    tilts = []
    for a, b, horiz in [(0, 1, True), (3, 2, True), (0, 3, False), (1, 2, False)]:
        d = g[b] - g[a]
        ang = np.degrees(np.arctan2(d[1], d[0])) if horiz else np.degrees(np.arctan2(-d[0], d[1]))
        tilts.append(abs(ang))
    L = lambda i, j: np.linalg.norm(g[j] - g[i])
    top, bot, lef, rig = L(0, 1), L(3, 2), L(0, 3), L(1, 2)
    keystone = max(abs(top - bot) / ((top + bot) / 2), abs(lef - rig) / ((lef + rig) / 2)) * 100
    r = dict(corner=corner, tilt=max(tilts), keystone=keystone)
    if true_aspect:
        r["aspect"] = abs(aspect / true_aspect - 1) * 100
    return r


def summarize(name, rows, keys=("corner", "tilt", "keystone", "aspect")):
    out = {"name": name, "n": len(rows)}
    line = f"{name:>30} n={len(rows):4d}"
    for k in keys:
        v = np.array([r[k] for r in rows if k in r])
        if len(v) == 0:
            continue
        out[k] = dict(p50=float(np.median(v)), p75=float(np.percentile(v, 75)), p90=float(np.percentile(v, 90)),
                      p95=float(np.percentile(v, 95)), mean=float(v.mean()))
        line += f" | {k} {np.median(v):.2f}/{np.percentile(v, 90):.2f}/{np.percentile(v, 95):.2f}"
    t = np.array([r["tilt"] for r in rows])
    for th in (1, 2, 4):
        out[f"tilt>{th}"] = float(np.mean(t > th) * 100)
    line += f" | tilt>1 {np.mean(t>1)*100:.1f}% >2 {np.mean(t>2)*100:.1f}% >4 {np.mean(t>4)*100:.1f}%"
    print(line, flush=True)
    return out
