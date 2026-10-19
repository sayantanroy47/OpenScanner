# SPDX-License-Identifier: AGPL-3.0-or-later
"""Trains the page-corner network and exports ONNX (M1 1.3-13).

Synthetic frames (synth.py) only by default. With --real-frac, that share of every batch is real photographs
(real.py: pages, Open Images photos with no page, and crops of page photos that leave the page out), and
each checkpoint is also measured on the held-out real split.

With --pool, frames come from pregen.py's chunk files instead of being drawn while training: no loader
workers, so the run fits beside an emulator on a 16 GB machine. --val-synth and --val-real are pools made the
same way from the evaluation seeds, so the numbers mean what the drawn evaluation means.
"""
import glob
import argparse
import time

import cv2
import numpy as np
import torch
import torch.nn.functional as F
from torch.utils.data import DataLoader, Dataset

from model import CornerNet
from synth import SIZE, sample

_real = {}


def quiet_worker(_):
    """One OpenCV thread per loader worker: eight workers each fanning out to every core freezes the PC."""
    cv2.setNumThreads(1)
    torch.set_num_threads(1)


def check_memory(min_free_gb):
    """Refuse to start when the machine is short of memory; a swapping run stalls, then takes Windows with it."""
    try:
        import psutil
    except ImportError:
        return
    free = psutil.virtual_memory().available / 2**30
    if free < min_free_gb:
        raise SystemExit(f"only {free:.1f} GB of memory free, need {min_free_gb}; close something or pass --min-free-gb")


def memory_low(limit_gb=1.0):
    try:
        import psutil
    except ImportError:
        return False
    return psutil.virtual_memory().available / 2**30 < limit_gb


def be_polite():
    """Below-normal priority (inherited by the loader workers on Windows), so the machine stays usable."""
    try:
        import psutil
        psutil.Process().nice(psutil.BELOW_NORMAL_PRIORITY_CLASS if hasattr(psutil, "BELOW_NORMAL_PRIORITY_CLASS") else 10)
    except (ImportError, OSError):
        pass


def real_score(m):
    """How a checkpoint is chosen when real photographs are in play: pages placed within 2 %, less false pages."""
    return m["rate_2pct"] - m["false_positive_rate"]


def real_data(root, split):
    key = (root, split)
    if key not in _real:  # built once per worker process
        from real import RealData
        _real[key] = RealData(root, split)
    return _real[key]


class Synth(Dataset):
    """Sample i is synthetic, or with probability real_frac a real photograph; both decided by the seed."""

    def __init__(self, base, n, real_frac=0.0, root=None, split="train"):
        self.base, self.n, self.real_frac, self.root, self.split = base, n, real_frac, root, split

    def __len__(self):
        return self.n

    def __getitem__(self, i):
        seed = self.base + i
        if self.real_frac > 0 and np.random.default_rng([seed, 1]).random() < self.real_frac:
            g, c, p = real_data(self.root, self.split).sample(seed)
        else:
            g, c, p = sample(seed)
        return torch.from_numpy(g)[None].float() / 255.0 * 2 - 1, torch.from_numpy(c), torch.tensor(p)


class Pool:
    """pregen.py's chunks: frames read from disk as needed, corners and presence held in memory.

    Frames are read with plain seeks and reads, not a memory map: on Windows every mapped page a run has
    touched stays charged to the process, so one pass over a 9 GB pool left the machine without memory.
    Read this way the bytes sit in the OS file cache, which gives them back whenever anything else asks.
    """

    def __init__(self, folder):
        files = sorted(glob.glob(folder + "/chunk_*_p.npy"))
        if not files:
            raise SystemExit(f"no complete chunks in {folder}; run pregen.py first")
        self.files, self.offsets = [], []
        for f in files:
            xf = open(f.replace("_p.npy", "_x.npy"), "rb")
            version = np.lib.format.read_magic(xf)
            shape, _, dtype = np.lib.format._read_array_header(xf, version)
            assert dtype == np.uint8 and shape[1:] == (SIZE, SIZE), (f, shape, dtype)
            self.files.append(xf)
            self.offsets.append(xf.tell())
        self.c = np.concatenate([np.load(f.replace("_p.npy", "_c.npy")) for f in files])
        self.p = np.concatenate([np.load(f) for f in files])
        self.chunk = shape[0]

    def __len__(self):
        return len(self.p)

    def frame(self, i):
        f = self.files[i // self.chunk]
        f.seek(self.offsets[i // self.chunk] + (i % self.chunk) * SIZE * SIZE)
        return np.frombuffer(f.read(SIZE * SIZE), np.uint8).reshape(SIZE, SIZE)

    def batch(self, idx):
        x = np.stack([self.frame(int(i)) for i in idx])
        return (torch.from_numpy(x)[:, None].float() / 255.0 * 2 - 1, torch.from_numpy(self.c[idx]),
                torch.from_numpy(self.p[idx]))

    def batches(self, steps, size, seed):
        """steps batches without replacement inside each pass over the pool, reshuffled every pass."""
        rng = np.random.default_rng(seed)
        order, at = rng.permutation(len(self)), 0
        for _ in range(steps):
            if at + size > len(order):
                order, at = rng.permutation(len(self)), 0
            yield self.batch(order[at:at + size])
            at += size


def gaussian_target(coords, heat, sigma=1.6):
    b = coords.shape[0]
    xs = (torch.arange(heat, device=coords.device, dtype=torch.float32) + 0.5) / heat
    cx = coords[:, 0::2].reshape(b, 4, 1, 1) * heat
    cy = coords[:, 1::2].reshape(b, 4, 1, 1) * heat
    gx = xs.view(1, 1, 1, heat) * heat
    gy = xs.view(1, 1, heat, 1) * heat
    g = torch.exp(-((gx - cx) ** 2 + (gy - cy) ** 2) / (2 * sigma ** 2))
    return g / g.sum(dim=(2, 3), keepdim=True).clamp_min(1e-6)


def run_eval(net, dev, n=2000, real_root=None, pool=None):
    """Synthetic frames by default; with real_root, the held-out real split (val) instead; with pool, the
    first n frames of a pregen.py pool made from the same evaluation seeds."""
    net.eval()
    errs, hits1, hits2, fp, pos, neg = [], 0, 0, 0, 0, 0
    if pool is not None:
        m = min(n, len(pool))
        loader = (pool.batch(np.arange(i, min(i + 100, m))) for i in range(0, m, 100))
    else:
        data = Synth(10_000_000, n, 1.0, real_root, "val") if real_root else Synth(10_000_000, n)
        loader = DataLoader(data, batch_size=100, num_workers=1, worker_init_fn=quiet_worker)
    with torch.no_grad():
        for x, c, p in loader:
            co, pr, _ = net(x.to(dev))
            co, pr = co.cpu(), pr.cpu().squeeze(1)
            for i in range(x.shape[0]):
                if p[i] > 0:
                    pos += 1
                    e = (co[i] - c[i]).reshape(4, 2).norm(dim=1).max().item()
                    errs.append(e)
                    if pr[i] > 0 and e <= 0.01:
                        hits1 += 1
                    if pr[i] > 0 and e <= 0.02:
                        hits2 += 1
                else:
                    neg += 1
                    fp += int(pr[i] > 0)
    net.train()
    return dict(
        positives=pos, rate_1pct=hits1 / pos, rate_2pct=hits2 / pos, median_max_err=float(np.median(errs)),
        false_positive_rate=fp / max(1, neg),
    )


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--steps", type=int, default=24000)
    ap.add_argument("--batch", type=int, default=96)
    ap.add_argument("--out", default="detector.onnx")
    ap.add_argument("--resume", default=None)
    ap.add_argument("--seed-base", type=int, default=0)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--export-only", action="store_true", help="load --resume, evaluate, export; no training")
    ap.add_argument("--real-frac", type=float, default=0.0, help="share of each batch drawn from real photographs")
    ap.add_argument("--data-root", default="D:/OpenScannerData/detector", help="where data/fetch_*.py put the sets")
    ap.add_argument("--workers", type=int, default=2, help="data-loader processes; each holds its own torch")
    ap.add_argument("--min-free-gb", type=float, default=4.0)
    ap.add_argument("--pool", default=None, help="pregen.py output to train from instead of drawing frames")
    ap.add_argument("--val-synth", default=None, help="pregen.py pool of the synthetic evaluation seeds")
    ap.add_argument("--val-real", default=None, help="pregen.py pool of the real evaluation seeds (split val)")
    ap.add_argument("--export-last", action="store_true",
                    help="export the last checkpoint, not the best by the real split: for a run whose held-out split "
                         "is too small to choose by (real.py HOLDOUT=final), where the end of the schedule is the choice")
    a = ap.parse_args()
    check_memory(a.min_free_gb)
    be_polite()
    torch.manual_seed(a.seed_base)  # the starting weights, so a rerun is the same run
    val_synth = Pool(a.val_synth) if a.val_synth else None
    val_real = Pool(a.val_real) if a.val_real else None
    has_real = a.real_frac > 0 or val_real is not None

    def synth_eval(n):
        return run_eval(net, dev, n, pool=val_synth)

    def real_eval(n):
        return run_eval(net, dev, n, a.data_root, pool=val_real)

    if a.export_only:
        dev = "cuda" if torch.cuda.is_available() else "cpu"
        net = CornerNet().to(dev)
        net.load_state_dict(torch.load(a.resume))
        print("final eval", synth_eval(4000))
        if has_real:
            print("final real eval", real_eval(4000))
        export(net, a.out)
        return
    dev = "cuda" if torch.cuda.is_available() else "cpu"
    net = CornerNet().to(dev)
    if a.resume:
        net.load_state_dict(torch.load(a.resume))
    print("params", sum(p.numel() for p in net.parameters()))
    opt = torch.optim.AdamW(net.parameters(), lr=a.lr, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=a.lr, total_steps=a.steps, pct_start=0.08)
    if a.pool:
        pool = Pool(a.pool)
        print(f"training from {len(pool)} pre-drawn frames ({a.steps * a.batch / len(pool):.1f} passes)")
        loader = pool.batches(a.steps, a.batch, a.seed_base)
    else:
        data = Synth(a.seed_base, a.steps * a.batch, a.real_frac, a.data_root)
        loader = DataLoader(data, batch_size=a.batch, num_workers=a.workers, shuffle=False, persistent_workers=True,
                            prefetch_factor=2, worker_init_fn=quiet_worker)
    t0 = time.time()
    best = None
    for step, (x, c, p) in enumerate(loader):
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
        if step % 50 == 0 and memory_low():
            torch.save(net.state_dict(), a.out + ".pt")
            raise SystemExit(f"stopped at step {step}: under 1 GB of memory free; checkpoint saved to {a.out}.pt")
        if step % 200 == 0:
            print(f"step {step} loss {loss.item():.4f} l1 {l1.item():.4f} kl {kl.item():.3f} p {loss_p.item():.3f} "
                  f"t {time.time() - t0:.0f}s", flush=True)
        if step % 1500 == 1499 or step == a.steps - 1:
            torch.save(net.state_dict(), a.out + ".pt")
            print("eval", synth_eval(600), flush=True)
            if has_real:
                m = real_eval(2000)
                print("real eval", m, flush=True)
                if best is None or real_score(m) > best:
                    best = real_score(m)
                    torch.save(net.state_dict(), a.out + ".best.pt")
                    print(f"best so far at step {step + 1}: {best:.4f}", flush=True)
    torch.save(net.state_dict(), a.out + ".pt")
    if a.export_last:
        print("exporting the last checkpoint")
    elif has_real:
        net.load_state_dict(torch.load(a.out + ".best.pt", weights_only=True))
        print("exporting the best checkpoint by the held-out real split")
    print("final eval", synth_eval(4000))
    if has_real:
        print("final real eval", real_eval(4000))
    export(net, a.out)


def export(net, out):
    net = net.cpu().eval()
    dummy = torch.zeros(1, 1, SIZE, SIZE)

    class Wrap(torch.nn.Module):
        def __init__(self, n):
            super().__init__()
            self.n = n

        def forward(self, x):
            c, p, _ = self.n(x)
            return c, p

    torch.onnx.export(Wrap(net), dummy, out, input_names=["luma"], output_names=["coords", "presence"],
                      opset_version=17)
    print("exported", out)


if __name__ == "__main__":
    main()
