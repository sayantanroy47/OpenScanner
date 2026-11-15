"""MlDocumentDetector.shrinkInto, vectorised: the same integer box windows, mean in float32, (m/255-0.5)/0.5."""
import numpy as np


def kshrink(img, size):
    h, w = img.shape
    ii = np.zeros((h + 1, w + 1), np.int64)
    ii[1:, 1:] = img.astype(np.int64).cumsum(0).cumsum(1)
    o = np.arange(size)
    y0 = o * h // size; y1 = np.maximum(y0 + 1, (o + 1) * h // size)
    x0 = o * w // size; x1 = np.maximum(x0 + 1, (o + 1) * w // size)
    s = ii[y1][:, x1] - ii[y0][:, x1] - ii[y1][:, x0] + ii[y0][:, x0]
    n = ((y1 - y0)[:, None] * (x1 - x0)[None, :]).astype(np.float32)
    mean = s.astype(np.float32) / n
    return (mean / np.float32(255) - np.float32(0.5)) / np.float32(0.5)
