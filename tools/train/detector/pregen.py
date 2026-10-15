# SPDX-License-Identifier: AGPL-3.0-or-later
"""Draws training frames ahead of time into chunk files that train.py --pool reads (M1 1.3-13).

Why: train.py's DataLoader workers each import torch (with its CUDA libraries, ~1.5 GB apiece on Windows),
so drawing frames while training needs more memory than a 16 GB machine with an emulator running has. This
script imports no torch: its processes stay small, run at below-normal priority, and the result is reused
by every training run.

Sample i is exactly what train.py's Synth dataset would give for seed base + i: synthetic, or with
probability --real-frac a real photograph (real.py), chosen by the same rule.

Usage: python pregen.py <out dir> [--chunks 64] [--real-frac 0.5] [--split train] [--seed-base 0]
Writes <out>/chunk_NNNN_{x,c,p}.npy (uint8 frames, float32 corners, float32 presence), 4096 samples each.
A chunk that already exists is skipped, so a stopped run can simply be started again.
"""
import argparse
import os
import time
from multiprocessing import get_context
from pathlib import Path

import numpy as np

CHUNK = 4096


def _polite():
    try:
        import psutil
        psutil.Process().nice(psutil.BELOW_NORMAL_PRIORITY_CLASS)
    except (ImportError, OSError, AttributeError):
        pass
    import cv2
    cv2.setNumThreads(1)


FREE_GB = 2.5


def wait_for_memory():
    """Sit still while the machine is short of memory (a Gradle build, an emulator) instead of adding to it."""
    try:
        import psutil
    except ImportError:
        return
    while psutil.virtual_memory().available / 2**30 < FREE_GB:
        time.sleep(30)


def draw(seed, real_frac, root, split):
    from synth import sample
    if real_frac > 0 and np.random.default_rng([seed, 1]).random() < real_frac:
        from real import RealData
        global _real
        if "_real" not in globals():
            _real = RealData(root, split)
        return _real.sample(seed)
    return sample(seed)


def make_chunk(job):
    out, k, base, real_frac, root, split = job
    final = Path(out) / f"chunk_{k:04d}_p.npy"
    if final.exists():
        return k, "skipped"
    xs = np.empty((CHUNK, 192, 192), np.uint8)
    cs = np.empty((CHUNK, 8), np.float32)
    ps = np.empty((CHUNK,), np.float32)
    for j in range(CHUNK):
        if j % 256 == 0:
            wait_for_memory()
        g, c, p = draw(base + k * CHUNK + j, real_frac, root, split)
        xs[j], cs[j], ps[j] = g, c, p
    for name, arr in (("x", xs), ("c", cs), ("p", ps)):  # p last: its presence marks the chunk complete
        tmp = Path(out) / f"chunk_{k:04d}_{name}.tmp.npy"
        np.save(tmp, arr)
        os.replace(tmp, Path(out) / f"chunk_{k:04d}_{name}.npy")
    return k, f"{int(ps.sum())} pages"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--chunks", type=int, default=64)
    ap.add_argument("--real-frac", type=float, default=0.5)
    ap.add_argument("--split", default="train")
    ap.add_argument("--seed-base", type=int, default=0)
    ap.add_argument("--data-root", default="D:/OpenScannerData/detector")
    ap.add_argument("--procs", type=int, default=4)
    a = ap.parse_args()
    Path(a.out).mkdir(parents=True, exist_ok=True)
    jobs = [(a.out, k, a.seed_base, a.real_frac, a.data_root, a.split) for k in range(a.chunks)]
    with get_context("spawn").Pool(a.procs, initializer=_polite) as pool:
        for k, what in pool.imap_unordered(make_chunk, jobs):
            print(f"chunk {k}: {what}", flush=True)


if __name__ == "__main__":
    main()
