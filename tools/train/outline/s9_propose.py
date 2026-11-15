"""S9: outline proposals on fresh photos, for screening only (never a label by itself).

For each photo (decoded upright at 1280 px as the app decodes a still, then shrunk to 640 like the first look): page_corners_v3, a
page_corners_v4 candidate, page_mask_v2's corner head, and page_mask_v2's mask hull cut to four sides. A photo is kept for screening
when any proposal is a convex quad covering 3-85 % of the frame with every corner at least 1 % inside it. The union of the two
corner models under test (and the mask both chains share) keeps the screen even-handed between them.

python -I s9_propose.py out.jsonl v3.onnx v4.onnx mask.onnx img_dir [img_dir ...]
"""
import glob, json, os, sys
import cv2, numpy as np, onnxruntime as ort


def shrink(g, s):
    """MlDocumentDetector.shrinkInto: box filter to s x s, (y/255-0.5)/0.5."""
    h, w = g.shape
    y0 = np.arange(s) * h // s; y1 = np.maximum(y0 + 1, (np.arange(s) + 1) * h // s)
    x0 = np.arange(s) * w // s; x1 = np.maximum(x0 + 1, (np.arange(s) + 1) * w // s)
    ii = np.pad(g.astype(np.float64), ((1, 0), (1, 0))).cumsum(0).cumsum(1)
    tot = ii[y1][:, x1] - ii[y0][:, x1] - ii[y1][:, x0] + ii[y0][:, x0]
    m = tot / ((y1 - y0)[:, None] * (x1 - x0)[None, :])
    return ((m / 255.0 - 0.5) / 0.5).astype(np.float32)[None, None]


def ok(q):
    q = np.asarray(q, np.float64).reshape(4, 2)
    if q.min() < 0.01 or q.max() > 0.99:
        return False
    t = [(q[(i + 1) % 4][0] - q[i][0]) * (q[(i + 2) % 4][1] - q[(i + 1) % 4][1]) -
         (q[(i + 1) % 4][1] - q[i][1]) * (q[(i + 2) % 4][0] - q[(i + 1) % 4][0]) for i in range(4)]
    if not (all(v > 0 for v in t) or all(v < 0 for v in t)):
        return False
    a = 0.5 * abs(np.dot(q[:, 0], np.roll(q[:, 1], 1)) - np.dot(q[:, 1], np.roll(q[:, 0], 1)))
    return 0.03 <= a <= 0.85


def hull4(mask):
    m = (mask > 0).astype(np.uint8)
    n, lab, st, _ = cv2.connectedComponentsWithStats(m)
    if n < 2:
        return None
    k = 1 + int(np.argmax(st[1:, cv2.CC_STAT_AREA]))
    cs, _ = cv2.findContours((lab == k).astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    hull = cv2.convexHull(max(cs, key=cv2.contourArea))
    for eps in np.linspace(0.01, 0.1, 19):
        ap = cv2.approxPolyDP(hull, eps * cv2.arcLength(hull, True), True)
        if len(ap) == 4:
            return (ap.reshape(4, 2).astype(np.float64) + 0.5) / mask.shape[::-1]
    return None


def main():
    out, v3p, v4p, mp = sys.argv[1:5]
    so = ort.SessionOptions(); so.intra_op_num_threads = 2
    v3 = ort.InferenceSession(v3p, so); v4 = ort.InferenceSession(v4p, so); mk = ort.InferenceSession(mp, so)
    files = sorted(f for d in sys.argv[5:] for f in glob.glob(d + "/*.jpg"))
    with open(out, "w") as fo:
        for f in files:
            im = cv2.imread(f, cv2.IMREAD_GRAYSCALE)
            if im is None:
                continue
            s = 640 / max(im.shape)
            g = cv2.resize(im, None, fx=s, fy=s, interpolation=cv2.INTER_AREA) if s < 1 else im
            r = dict(file=f, w=int(im.shape[1]), h=int(im.shape[0]))
            for name, sess in (("v3", v3), ("v4", v4)):
                c, p = sess.run(None, {"luma": shrink(g, 192)})
                r[name] = c.reshape(-1).tolist(); r[name + "_p"] = float(1 / (1 + np.exp(-p.reshape(-1)[0])))
            c, p, m = mk.run(["coords", "presence", "mask"], {"luma": shrink(g, 256)})
            r["head"] = c.reshape(-1).tolist(); r["mask_p"] = float(1 / (1 + np.exp(-p.reshape(-1)[0])))
            h4 = hull4(m.reshape(128, 128))
            r["hull"] = h4.reshape(-1).tolist() if h4 is not None else None
            r["keep"] = any(r[k] is not None and ok(r[k]) and r.get(k + "_p", r["mask_p"]) >= 0.35 for k in ("v3", "v4", "head", "hull"))
            fo.write(json.dumps(r) + "\n")


if __name__ == "__main__":
    main()
