# SPDX-License-Identifier: AGPL-3.0-or-later
"""Polygon IoU of the exported ONNX against held-out synthetic frames (M1 1.3-12)."""
import sys

import cv2
import numpy as np
import onnxruntime as ort

from synth import SIZE, sample


def iou(a, b, scale=1000):
    pa = (np.asarray(a).reshape(4, 2) * scale).astype(np.float32)
    pb = (np.asarray(b).reshape(4, 2) * scale).astype(np.float32)
    ma = np.zeros((scale, scale), np.uint8)
    mb = np.zeros((scale, scale), np.uint8)
    cv2.fillConvexPoly(ma, pa.astype(np.int32), 1)
    cv2.fillConvexPoly(mb, pb.astype(np.int32), 1)
    inter = int((ma & mb).sum())
    union = int((ma | mb).sum())
    return inter / union if union else 0.0


model, n = sys.argv[1], int(sys.argv[2])
sess = ort.InferenceSession(model, providers=["CPUExecutionProvider"])
ious, hits, pos, fp, neg = [], {}, 0, 0, 0
for i in range(n):
    g, c, p = sample(10_000_000 + i)
    x = (g.astype(np.float32) / 255 * 2 - 1)[None, None]
    coords, presence = sess.run(None, {"luma": x})
    present = 1 / (1 + np.exp(-presence[0, 0])) > 0.5
    if p > 0:
        pos += 1
        v = iou(coords[0], c) if present else 0.0
        ious.append(v)
    else:
        neg += 1
        fp += int(present)
ious = np.array(ious)
print(f"positives={pos} median_iou={np.median(ious):.4f} mean_iou={ious.mean():.4f}")
for t in (0.8, 0.85, 0.9, 0.95):
    print(f"iou>={t}: {(ious >= t).mean():.3f}")
print(f"false_positive_rate={fp / max(1, neg):.3f}")
