"""Approach 2 inference: each corner put right by corner_refiner.onnx on a 128-px patch of the 640-px still."""
import os
import numpy as np
import cv2
import onnxruntime as ort

HERE = os.path.dirname(os.path.abspath(__file__))
P = 128
FLIPS = [(False, False), (True, False), (True, True), (False, True)]
_sess = None


def session(path=None):
    global _sess
    if _sess is None:
        o = ort.SessionOptions()
        o.intra_op_num_threads = 1
        _sess = ort.InferenceSession(path or os.path.join(HERE, "corner_refiner.onnx"), o, providers=["CPUExecutionProvider"])
    return _sess


def patches(img640, q):
    h, w = img640.shape
    X = np.zeros((4, 1, P, P), np.float32)
    centres = []
    for i in range(4):
        fx, fy = FLIPS[i]
        F = img640
        x, y = q[i, 0] * w, q[i, 1] * h
        if fx:
            F = F[:, ::-1]
            x = w - x
        if fy:
            F = F[::-1, :]
            y = h - y
        M = np.float64([[1, 0, P / 2 - x], [0, 1, P / 2 - y]])
        patch = cv2.warpAffine(np.ascontiguousarray(F).astype(np.float32), M, (P, P), flags=cv2.INTER_LINEAR,
                               borderMode=cv2.BORDER_REPLICATE)
        X[i, 0] = (patch / 255 - 0.5) / 0.5
        centres.append((x, y))
    return X, centres


def refine(img640, q, min_peak=0.0, max_move=None):
    """q: 4x2 fractions. Returns (q', peaks)."""
    h, w = img640.shape
    X, centres = patches(img640, q)
    xy, peak = session().run(["xy", "peak"], {"patch": X})
    out = q.copy()
    for i in range(4):
        fx, fy = FLIPS[i]
        x = xy[i, 0] + centres[i][0] - P / 2
        y = xy[i, 1] + centres[i][1] - P / 2
        if fx:
            x = w - x
        if fy:
            y = h - y
        if peak[i, 0] < min_peak:
            continue
        if max_move is not None and np.hypot(x - q[i, 0] * w, y - q[i, 1] * h) > max_move:
            continue
        out[i] = [x / w, y / h]
    return out, peak.ravel()


def bilinear(img, xs, ys):
    """Float bilinear read of img at index coordinates (pixel centres on integers), edges replicated: what the Kotlin does."""
    h, w = img.shape
    x = np.clip(xs, 0, w - 1)
    y = np.clip(ys, 0, h - 1)
    x0 = np.minimum(np.floor(x).astype(int), w - 2)
    y0 = np.minimum(np.floor(y).astype(int), h - 2)
    fx = x - x0
    fy = y - y0
    f = img.astype(np.float32)
    top = f[y0, x0] + (f[y0, x0 + 1] - f[y0, x0]) * fx
    bot = f[y0 + 1, x0] + (f[y0 + 1, x0 + 1] - f[y0 + 1, x0]) * fx
    return top + (bot - top) * fy


def patches_k(img640, q):
    """The patches exactly as MlCornerRefiner builds them: the mirror is folded into the read, no image is flipped."""
    h, w = img640.shape
    X = np.zeros((4, 1, P, P), np.float32)
    centres = []
    k = np.arange(P, dtype=np.float64)
    for i in range(4):
        fx, fy = FLIPS[i]
        x, y = q[i, 0] * w, q[i, 1] * h
        cx = w - x if fx else x          # the corner in the mirrored picture
        cy = h - y if fy else y
        sx = k + cx - P / 2              # mirrored index coordinates of each patch column / row
        sy = k + cy - P / 2
        ox = (w - 1) - sx if fx else sx   # back to the picture's own index coordinates
        oy = (h - 1) - sy if fy else sy
        OX, OY = np.meshgrid(ox, oy)
        X[i, 0] = (bilinear(img640, OX, OY) / 255 - 0.5) / 0.5
        centres.append((cx, cy))
    return X, centres


def refine_k(img640, q):
    h, w = img640.shape
    X, centres = patches_k(img640, q)
    xy, peak = session().run(["xy", "peak"], {"patch": X})
    out = q.copy()
    for i in range(4):
        fx, fy = FLIPS[i]
        x = xy[i, 0] + centres[i][0] - P / 2
        y = xy[i, 1] + centres[i][1] - P / 2
        out[i] = [(w - x if fx else x) / w, (h - y if fy else y) / h]
    return out, peak.ravel()
