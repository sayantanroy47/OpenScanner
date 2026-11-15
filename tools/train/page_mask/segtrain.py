# SPDX-License-Identifier: AGPL-3.0-or-later
"""S4: trains SegNet (segmodel.py) from S2's fair-split pool (pool_s2_256: S1's held-out photographs never in it).

Masks come from the pool's corner labels (every page in the pool is wholly in frame, so the quad IS the page region).
On the GPU, a share of page frames gets a second sheet slid UNDER the page (another pool page, turned, scaled, moved):
the label stays the top page, which is what the Mendeley (25) class of photo needs.

python -I segtrain.py --out runs/seg_a.onnx --steps 20000
"""
import argparse, glob, os, queue, sys, threading, time
import numpy as np
import torch
import torch.nn.functional as F
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from segmodel import SegNet, export

POOL = "B:/OpenScannerData/detector-cache/pool_s2_256"
VAL = "B:/OpenScannerData/detector-cache/val_synth_s2_256"


class Pool:
    """Frames read with seek + read (not mmap; see tools/train/detector/train.py), labels in memory."""

    def __init__(self, folder):
        files = sorted(glob.glob(folder + "/chunk_*_p.npy"))
        self.files, self.offsets = [], []
        for f in files:
            xf = open(f.replace("_p.npy", "_x.npy"), "rb")
            version = np.lib.format.read_magic(xf)
            shape, _, dtype = np.lib.format._read_array_header(xf, version)
            self.src = shape[1]
            self.files.append(xf)
            self.offsets.append(xf.tell())
        self.c = np.concatenate([np.load(f.replace("_p.npy", "_c.npy")) for f in files])
        self.p = np.concatenate([np.load(f) for f in files])
        self.chunk = shape[0]

    def __len__(self):
        return len(self.p)

    def frame(self, i):
        f = self.files[i // self.chunk]
        n = self.src
        f.seek(self.offsets[i // self.chunk] + (i % self.chunk) * n * n)
        return np.frombuffer(f.read(n * n), np.uint8).reshape(n, n)

    size = 256

    def batch(self, idx):
        idx = np.sort(idx)
        x = np.stack([self.frame(int(i)) for i in idx])
        if self.size != x.shape[1]:  # S2's way: the 256 pool shrunk with INTER_AREA as it is read
            import cv2
            x = np.stack([cv2.resize(f, (self.size, self.size), interpolation=cv2.INTER_AREA) for f in x])
        return torch.from_numpy(x), torch.from_numpy(self.c[idx]), torch.from_numpy(self.p[idx])

    def batches(self, steps, size, seed):
        rng = np.random.default_rng(seed)
        order, at = rng.permutation(len(self)), 0
        for _ in range(steps):
            if at + size > len(order):
                order, at = rng.permutation(len(self)), 0
            yield self.batch(order[at:at + size])
            at += size


def prefetch(gen, depth=6):
    q = queue.Queue(depth)

    def run():
        for item in gen:
            q.put(item)
        q.put(None)

    threading.Thread(target=run, daemon=True).start()
    while True:
        item = q.get()
        if item is None:
            return
        yield item


def quad_mask(c, n, present):
    """Soft page masks [B,1,n,n] from corners [B,8] (fractions), by 2x2 supersampled half-plane tests."""
    b = c.shape[0]
    m = 2 * n
    xs = (torch.arange(m, device=c.device, dtype=torch.float32) + 0.5) / m
    gy, gx = torch.meshgrid(xs, xs, indexing="ij")
    P = c.reshape(b, 4, 2)
    sgn = torch.zeros(b, device=c.device)
    for i in range(4):  # shoelace sign, so either winding works
        a, d = P[:, i], P[:, (i + 1) % 4]
        sgn = sgn + a[:, 0] * d[:, 1] - a[:, 1] * d[:, 0]
    sgn = torch.where(sgn >= 0, 1.0, -1.0).view(b, 1, 1)
    inside = torch.ones(b, m, m, device=c.device, dtype=torch.bool)
    for i in range(4):
        a, d = P[:, i].view(b, 2, 1, 1), P[:, (i + 1) % 4].view(b, 2, 1, 1)
        cr = (d[:, 0] - a[:, 0]) * (gy - a[:, 1]) - (d[:, 1] - a[:, 1]) * (gx - a[:, 0])
        inside &= (cr * sgn) >= 0
    out = inside.float() * present.view(b, 1, 1)
    return F.avg_pool2d(out[:, None], 2)


def second_sheet(x, mfull, p, rate, gen):
    """Slides another page of the batch under a share of the pages. x [-1,1] at 256, mfull its masks at 256."""
    b = x.shape[0]
    pages = torch.nonzero(p > 0).flatten()
    if len(pages) < 2:
        return x
    pick = pages[torch.rand(len(pages), generator=gen, device=x.device) < rate]
    if len(pick) == 0:
        return x
    src = pages[torch.randint(0, len(pages), (len(pick),), generator=gen, device=x.device)]
    k = len(pick)
    ang = (torch.rand(k, generator=gen, device=x.device) * 2 - 1) * np.radians(40)
    sc = 0.6 + torch.rand(k, generator=gen, device=x.device) * 0.7
    tx = (torch.rand(k, 2, generator=gen, device=x.device) * 2 - 1) * 0.7
    theta = torch.zeros(k, 2, 3, device=x.device)
    theta[:, 0, 0] = torch.cos(ang) / sc
    theta[:, 0, 1] = -torch.sin(ang) / sc
    theta[:, 1, 0] = torch.sin(ang) / sc
    theta[:, 1, 1] = torch.cos(ang) / sc
    theta[:, :, 2] = tx
    grid = F.affine_grid(theta, (k, 1, x.shape[2], x.shape[3]), align_corners=False)
    dimg = F.grid_sample(x[src], grid, align_corners=False, padding_mode="zeros")
    dm = F.grid_sample(mfull[src], grid, align_corners=False, padding_mode="zeros")
    gain = 0.8 + torch.rand(k, 1, 1, 1, generator=gen, device=x.device) * 0.4
    dimg = ((dimg + 1) * gain - 1).clamp(-1, 1)
    top = mfull[pick] > 0.5
    mixed = torch.where(top, x[pick], dm * dimg + (1 - dm) * x[pick])
    x = x.clone()
    x[pick] = mixed
    return x


def photometric(x, rate, gen):
    """S8: on a share of frames, a random gamma, contrast and brightness, a light blur and sensor noise, on the GPU. The pool's
    frames were drawn once, so without this every pass shows the network the same pixels."""
    b = x.shape[0]
    dev = x.device
    pick = (torch.rand(b, 1, 1, 1, generator=gen, device=dev) < rate).float()
    u = (x + 1) / 2
    gamma = torch.exp((torch.rand(b, 1, 1, 1, generator=gen, device=dev) * 2 - 1) * 0.5)
    contrast = 0.6 + torch.rand(b, 1, 1, 1, generator=gen, device=dev) * 0.8
    shift = (torch.rand(b, 1, 1, 1, generator=gen, device=dev) * 2 - 1) * 0.15
    v = (u.clamp(1e-4, 1) ** gamma - 0.5) * contrast + 0.5 + shift
    k = torch.tensor([1.0, 4.0, 6.0, 4.0, 1.0], device=dev)
    k = (k[:, None] * k[None, :]) / 256.0
    blurred = F.conv2d(F.pad(v, (2, 2, 2, 2), mode="replicate"), k.view(1, 1, 5, 5))
    soft = (torch.rand(b, 1, 1, 1, generator=gen, device=dev) < 0.3).float()
    v = soft * blurred + (1 - soft) * v
    v = v + torch.randn(v.shape, generator=gen, device=dev) * torch.rand(b, 1, 1, 1, generator=gen, device=dev) * 0.04
    y = v.clamp(0, 1) * 2 - 1
    return pick * y + (1 - pick) * x


def gaussian_target(coords, heat):
    sigma = 1.6 * heat / 48
    b = coords.shape[0]
    xs = (torch.arange(heat, device=coords.device, dtype=torch.float32) + 0.5) / heat
    cx = coords[:, 0::2].reshape(b, 4, 1, 1) * heat
    cy = coords[:, 1::2].reshape(b, 4, 1, 1) * heat
    gx = xs.view(1, 1, 1, heat) * heat
    gy = xs.view(1, 1, heat, 1) * heat
    g = torch.exp(-((gx - cx) ** 2 + (gy - cy) ** 2) / (2 * sigma ** 2))
    return g / g.sum(dim=(2, 3), keepdim=True).clamp_min(1e-6)


def evaluate(net, val, dev, M=128, n=1200):
    net.eval()
    ious, errs, fp, neg = [], [], 0, 0
    with torch.no_grad():
        for s in range(0, n, 100):
            x, c, p = val.batch(np.arange(s, s + 100))
            x = x.to(dev)[:, None].float() / 127.5 - 1
            c, p = c.to(dev), p.to(dev)
            co, pr, _, mk = net(x)
            tgt = quad_mask(c, M, p) > 0.5
            pm = mk[:, 0] > 0
            for i in range(len(p)):
                if p[i] > 0:
                    inter = (pm[i] & tgt[i, 0]).sum().item()
                    uni = (pm[i] | tgt[i, 0]).sum().item()
                    ious.append(inter / max(1, uni))
                    errs.append((co[i] - c[i]).reshape(4, 2).norm(dim=1).max().item())
                else:
                    neg += 1
                    fp += int(pr[i].item() > 0)
    net.train()
    return dict(iou50=float(np.median(ious)), iou_lt90=float(np.mean(np.array(ious) < 0.9)), corner50=float(np.median(errs)),
                corner_gt5=float(np.mean(np.array(errs) > 0.05)), fp=fp / max(1, neg))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--steps", type=int, default=20000)
    ap.add_argument("--batch", type=int, default=64)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--sheet", type=float, default=0.3)
    ap.add_argument("--width", type=float, default=1.0)
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("--size", type=int, default=256)
    ap.add_argument("--lite", action="store_true")
    ap.add_argument("--aug", type=float, default=0.0, help="S8: share of frames given extra light, contrast, blur and noise")
    a = ap.parse_args()
    torch.manual_seed(a.seed)
    dev = "cuda"
    net = SegNet(a.size, a.width, a.lite).to(dev)
    Pool.size = a.size
    M = a.size // 2
    print("params", sum(p.numel() for p in net.parameters()), flush=True)
    pool, val = Pool(POOL), Pool(VAL)
    print("pool", len(pool), "val", len(val), flush=True)
    opt = torch.optim.AdamW(net.parameters(), lr=a.lr, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=a.lr, total_steps=a.steps, pct_start=0.06)
    scaler = torch.cuda.amp.GradScaler()
    gen = torch.Generator(device=dev)
    gen.manual_seed(a.seed)
    t0 = time.time()
    for step, (x, c, p) in enumerate(prefetch(pool.batches(a.steps, a.batch, a.seed))):
        x = x.to(dev, non_blocking=True)[:, None].float() / 127.5 - 1
        c, p = c.to(dev), p.to(dev)
        with torch.no_grad():
            mfull = quad_mask(c, a.size, p)
            if a.sheet > 0:
                x = second_sheet(x, mfull, p, a.sheet, gen)
            if torch.rand(1, generator=gen, device=dev).item() < 0.5:  # mirror the batch (corners re-ordered)
                x = x.flip(3)
                mfull = mfull.flip(3)
                cc = c.reshape(-1, 4, 2).clone()
                cc[:, :, 0] = 1 - cc[:, :, 0]
                cc = cc[:, [3, 2, 1, 0]]  # clockwise again
                start = (cc[:, :, 0] + cc[:, :, 1]).argmin(1)  # synth._order: from the top-left-most corner
                idx = (start.view(-1, 1) + torch.arange(4, device=dev).view(1, 4)) % 4
                cc = torch.gather(cc, 1, idx.unsqueeze(2).expand(-1, 4, 2))
                c = cc.reshape(-1, 8) * (p > 0).float().view(-1, 1)
            mt = F.avg_pool2d(mfull, 2)
            if a.aug > 0:
                x = photometric(x, a.aug, gen)
        with torch.autocast("cuda", dtype=torch.float16):
            co, pr, logits, mk = net(x)
        co, pr, logits, mk = co.float(), pr.float(), logits.float(), mk.float()
        pos = p > 0
        loss_p = F.binary_cross_entropy_with_logits(pr.squeeze(1), p)
        bce = F.binary_cross_entropy_with_logits(mk, mt)
        prob = torch.sigmoid(mk)
        inter = (prob * mt).sum(dim=(1, 2, 3))
        dice = 1 - (2 * inter + 1) / (prob.sum(dim=(1, 2, 3)) + mt.sum(dim=(1, 2, 3)) + 1)
        dice = dice[pos].mean() if pos.any() else torch.zeros((), device=dev)
        if pos.any():
            l1 = (co[pos] - c[pos]).abs().mean()
            tgt = gaussian_target(c[pos], net.heat)
            logp = torch.log_softmax(logits[pos].reshape(-1, 4, net.heat * net.heat), -1)
            kl = -(tgt.reshape(-1, 4, net.heat * net.heat) * logp).sum(-1).mean()
        else:
            l1 = kl = torch.zeros((), device=dev)
        loss = 8.0 * l1 + 0.05 * kl + 0.5 * loss_p + 2.0 * bce + 1.0 * dice
        opt.zero_grad(set_to_none=True)
        scaler.scale(loss).backward()
        scaler.unscale_(opt)
        torch.nn.utils.clip_grad_norm_(net.parameters(), 5.0)
        scaler.step(opt)
        scaler.update()
        sched.step()
        if step % 250 == 0:
            print(f"step {step} loss {loss.item():.4f} l1 {l1.item():.4f} kl {kl.item():.3f} p {loss_p.item():.3f} "
                  f"bce {bce.item():.4f} dice {dice.item():.4f} t {time.time() - t0:.0f}s", flush=True)
        if step % 2500 == 2499 or step == a.steps - 1:
            torch.save(net.state_dict(), a.out + ".pt")
            print("eval", evaluate(net, val, dev, M), flush=True)
    torch.save(net.state_dict(), a.out + ".pt")
    export(net, a.out, a.size)
    print("exported", a.out, flush=True)


if __name__ == "__main__":
    main()
