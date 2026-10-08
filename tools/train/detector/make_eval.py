# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes a held-out synthetic evaluation set: native-aspect grayscale PNGs and a labels file (M1 1.3-12).

The frames are the generator's output *before* the stretch to the model's input size, so the app's own
resize runs in the test exactly as it does on a camera frame. Seeds start at 10,000,000, which training never
reaches, so none of these frames was seen by the model.
"""
import argparse
import os

import cv2

from synth import sample

ap = argparse.ArgumentParser()
ap.add_argument("--out", required=True)
ap.add_argument("--n", type=int, default=40)
ap.add_argument("--seed-base", type=int, default=10_000_000)
a = ap.parse_args()
os.makedirs(a.out, exist_ok=True)
with open(os.path.join(a.out, "labels.csv"), "w") as f:
    f.write("file,present,x0,y0,x1,y1,x2,y2,x3,y3\n")
    for i in range(a.n):
        gray, corners, present = sample(a.seed_base + i, raw=True)
        name = f"frame_{i:04d}.png"
        cv2.imwrite(os.path.join(a.out, name), gray)
        f.write(f"{name},{int(present)}," + ",".join(f"{c:.5f}" for c in corners) + "\n")
print("wrote", a.n, "frames to", a.out)
