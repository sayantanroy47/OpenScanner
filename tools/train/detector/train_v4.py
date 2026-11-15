# SPDX-License-Identifier: AGPL-3.0-or-later
"""page_corners_v4 (S9, round 4): v3's network and loss, trained on a split that holds out S1's evaluation photographs.

Frames come from pre-drawn pools, mixed per batch:
  pool_s2_256    S2's fair pool (294,912 frames drawn by pregen.py with real.py HOLDOUT "s2": every SmartDoc *005 document,
                 Mendeley's hash 30 % and 3 % of the no-page photos never in it; half synthetic, half real, clutter 0.35),
                 drawn at 256 px and shrunk here to 192 with INTER_AREA
  pool_s9_comp   composite.py's frames: real page pictures on real no-page photographs (same split), 192 px
The recipe is v3's (batch 96, AdamW 2e-3, weight decay 1e-4, one-cycle with pct_start 0.08, loss 8 L1 + 0.05 KL + 0.5 BCE,
gradient clip 5, seed 0), from scratch; the last checkpoint is exported, since the held-out photographs must not pick one.

Usage: python -I train_v4.py --out v4.onnx [--steps 18000] [--comp-share 0.3] [--pools A,B]
"""
import argparse
import glob
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import cv2
import numpy as np
import torch
import torch.nn.functional as F

from model import CornerNet
from train import export, gaussian_target

SIZE = 192


class SizedPool:
    """pregen.py-style chunks at any square size, read with seeks (no memory map), shrunk to SIZE when larger."""

    def __init__(self, folder):
        files = sorted(glob.glob(folder + "/chunk_*_p.npy"))
        if not files:
            raise SystemExit(f"no chunks in {folder}")
        self.files, self.offsets = [], []
        for f in files:
            xf = open(f.replace("_p.npy", "_x.npy"), "rb")
            version = np.lib.format.read_magic(xf)
            shape, _, dtype = np.lib.format._read_array_header(xf, version)
            assert dtype == np.uint8 and shape[1] == shape[2], (f, shape)
            self.files.append(xf)
            self.offsets.append(xf.tell())
        self.side = shape[1]
        self.chunk = shape[0]
        self.c = np.concatenate([np.load(f.replace("_p.npy", "_c.npy")) for f in files])
        self.p = np.concatenate([np.load(f) for f in files])

    def __len__(self):
        return len(self.p)

    def frame(self, i):
        f = self.files[i // self.chunk]
        n = self.side * self.side
        f.seek(self.offsets[i // self.chunk] + (i % self.chunk) * n)
        g = np.frombuffer(f.read(n), np.uint8).reshape(self.side, self.side)
        return g if self.side == SIZE else cv2.resize(g, (SIZE, SIZE), interpolation=cv2.INTER_AREA)


def batches(pools, shares, steps, size, seed):
    rng = np.random.default_rng(seed)
    orders = [rng.permutation(len(p)) for p in pools]
    at = [0] * len(pools)
    counts = np.round(np.array(shares) / sum(shares) * size).astype(int)
    counts[0] += size - counts.sum()
    for _ in range(steps):
        xs, cs, ps = [], [], []
        for k, (pool, n) in enumerate(zip(pools, counts)):
            if at[k] + n > len(orders[k]):
                orders[k], at[k] = rng.permutation(len(pool)), 0
            idx = orders[k][at[k]:at[k] + n]
            at[k] += n
            xs += [pool.frame(int(i)) for i in idx]
            cs.append(pool.c[idx])
            ps.append(pool.p[idx])
        x = torch.from_numpy(np.stack(xs))[:, None].float() / 255.0 * 2 - 1
        yield x, torch.from_numpy(np.concatenate(cs)), torch.from_numpy(np.concatenate(ps))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--steps", type=int, default=18000)
    ap.add_argument("--batch", type=int, default=96)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("--pools", default="B:/OpenScannerData/detector-cache/pool_s2_256,B:/OpenScannerData/detector-cache/pool_s9_comp")
    ap.add_argument("--comp-share", type=float, default=0.3, help="share of each batch from the second pool")
    ap.add_argument("--shares", default=None, help="share of each batch per pool, comma separated (overrides --comp-share)")
    a = ap.parse_args()
    torch.manual_seed(a.seed)
    names = a.pools.split(",")
    pools = [SizedPool(n) for n in names]
    shares = [float(v) for v in a.shares.split(",")] if a.shares else [1.0] if len(pools) == 1 else [1 - a.comp_share, a.comp_share]
    for n, p, s in zip(names, pools, shares):
        print(f"{n}: {len(p)} frames at {p.side} px, {s:.0%} of each batch", flush=True)
    dev = "cuda"
    net = CornerNet().to(dev)
    opt = torch.optim.AdamW(net.parameters(), lr=a.lr, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=a.lr, total_steps=a.steps, pct_start=0.08)
    t0 = time.time()
    for step, (x, c, p) in enumerate(batches(pools, shares, a.steps, a.batch, a.seed)):
        x, c, p = x.to(dev), c.to(dev), p.to(dev)
        co, pr, logits = net(x)
        pos = p > 0
        loss_p = F.binary_cross_entropy_with_logits(pr.squeeze(1), p)
        if pos.any():
            l1 = (co[pos] - c[pos]).abs().mean()
            tgt = gaussian_target(c[pos], net.heat)
            logp = torch.log_softmax(logits[pos].reshape(-1, 4, net.heat * net.heat), -1)
            kl = -(tgt.reshape(-1, 4, net.heat * net.heat) * logp).sum(-1).mean()
        else:
            l1 = kl = torch.zeros((), device=dev)
        loss = 8.0 * l1 + 0.05 * kl + 0.5 * loss_p
        opt.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(net.parameters(), 5.0)
        opt.step()
        sched.step()
        if step % 200 == 0:
            print(f"step {step} loss {loss.item():.4f} l1 {l1.item():.4f} kl {kl.item():.3f} p {loss_p.item():.3f} "
                  f"t {time.time() - t0:.0f}s", flush=True)
        if step % 3000 == 2999:
            torch.save(net.state_dict(), a.out + ".pt")
    torch.save(net.state_dict(), a.out + ".pt")
    print("exporting the last checkpoint", flush=True)
    export(net, a.out)


if __name__ == "__main__":
    main()
