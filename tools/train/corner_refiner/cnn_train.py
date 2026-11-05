"""Approach 2: a small heatmap CNN that puts one page corner right, from a 128-px patch of the 640-px still around the
detector's corner (mirrored so every corner is a top-left one). Trained on CPU; exported to ONNX.

python cnn_train.py [--epochs N] [--out corner_refiner.onnx]
Input  `patch` [B, 1, 128, 128] float32, (y / 255 - 0.5) / 0.5
Output `xy`    [B, 2] the corner in patch pixels (0..128), `peak` [B, 1] the heatmap's largest probability (confidence)
"""
import os, sys, time
import numpy as np
import cv2
import torch
import torch.nn as nn
import torch.nn.functional as F

HERE = os.path.dirname(os.path.abspath(__file__))
CACHE = "D:/OpenScannerData/s1_cache"
P = 128
HEAT = 32
torch.set_num_threads(6)


def cbr(i, o, s=1, d=1):
    return nn.Sequential(nn.Conv2d(i, o, 3, s, d, dilation=d, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True))


class CornerRefiner(nn.Module):
    def __init__(self):
        super().__init__()
        self.a = nn.Sequential(cbr(1, 16, 2), cbr(16, 16))            # 64
        self.b = nn.Sequential(cbr(16, 32, 2), cbr(32, 32))           # 32
        self.c = nn.Sequential(cbr(32, 48, 2), cbr(48, 48), cbr(48, 48, d=2))   # 16
        self.d = nn.Sequential(cbr(48, 64, 2), cbr(64, 64, d=2))      # 8
        self.l3 = nn.Conv2d(64, 32, 1)
        self.l2 = nn.Conv2d(48, 32, 1)
        self.l1 = nn.Conv2d(32, 32, 1)
        self.head = nn.Sequential(cbr(32, 32), nn.Conv2d(32, 1, 1))
        xs = (torch.arange(HEAT, dtype=torch.float32) + 0.5) * (P / HEAT)
        self.register_buffer("gx", xs.view(1, 1, HEAT))
        self.register_buffer("gy", xs.view(1, HEAT, 1))

    def forward(self, x):
        a = self.a(x)
        b = self.b(a)
        c = self.c(b)
        d = self.d(c)
        p = F.interpolate(self.l3(d), scale_factor=2.0, mode="nearest") + self.l2(c)
        p = F.interpolate(p, scale_factor=2.0, mode="nearest") + self.l1(b)
        logits = self.head(p).reshape(x.shape[0], HEAT * HEAT)
        prob = torch.softmax(logits, dim=1).reshape(x.shape[0], HEAT, HEAT)
        px = (prob * self.gx).sum(dim=(1, 2))
        py = (prob * self.gy).sum(dim=(1, 2))
        peak = prob.reshape(x.shape[0], -1).max(dim=1, keepdim=True).values
        return torch.stack([px, py], dim=1), peak


def offsets_for(offs, rng, n):
    """Where the patch is centred, relative to the label: the detector's own error (jittered) or a random one."""
    det = offs[:, 2:4]
    use = rng.random(n) < 0.6
    o = rng.normal(0, 14, (n, 2))
    have = ~np.isnan(det[:, 0])
    o[use & have] = det[use & have] + rng.normal(0, 3, ((use & have).sum(), 2))
    return np.clip(o, -46, 46)


def make_batch(crops, offs, idx, rng, train=True):
    n = len(idx)
    X = np.zeros((n, 1, P, P), np.float32)
    Y = np.zeros((n, 2), np.float32)
    o = offsets_for(offs[idx], rng, n) if train else np.nan_to_num(offs[idx, 2:4]).clip(-46, 46)
    for k, i in enumerate(idx):
        c = crops[i].astype(np.float32)
        C = c.shape[0] / 2
        gx, gy = C + offs[i, 0], C + offs[i, 1]      # the label in the crop
        if train:
            ang = rng.normal(0, 6)
            sc = np.exp(rng.normal(0, 0.12))
            M = cv2.getRotationMatrix2D((gx, gy), ang, sc)
        else:
            M = np.float64([[1, 0, 0], [0, 1, 0]])
        # patch centred at label + offset
        cx, cy = gx + o[k, 0], gy + o[k, 1]
        M2 = M.copy()
        M2[:, 2] += [P / 2 - cx, P / 2 - cy]
        patch = cv2.warpAffine(c, M2, (P, P), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
        if train:
            if rng.random() < 0.3:
                patch = cv2.GaussianBlur(patch, (0, 0), rng.uniform(0.5, 1.8))
            patch = patch * rng.uniform(0.6, 1.3) + rng.normal(0, 20)
            patch += rng.normal(0, rng.uniform(0, 6), patch.shape)
            if rng.random() < 0.15:
                patch = 255 - patch
        X[k, 0] = (np.clip(patch, 0, 255) / 255 - 0.5) / 0.5
        Y[k] = [P / 2 - o[k, 0], P / 2 - o[k, 1]]
    return torch.from_numpy(X), torch.from_numpy(Y)


def main():
    epochs = int(sys.argv[sys.argv.index("--epochs") + 1]) if "--epochs" in sys.argv else 30
    out = sys.argv[sys.argv.index("--out") + 1] if "--out" in sys.argv else os.path.join(HERE, "corner_refiner.onnx")
    tr = np.load(os.path.join(CACHE, "corners_train.npz"))
    te = np.load(os.path.join(CACHE, "corners_test.npz"))
    crops, offs = tr["crops"], tr["offs"]
    tcrops, toffs = te["crops"], te["offs"]
    print("train", len(crops), "test", len(tcrops), flush=True)
    torch.manual_seed(0)
    rng = np.random.default_rng(0)
    net = CornerRefiner()
    print("params", sum(p.numel() for p in net.parameters()), flush=True)
    opt = torch.optim.AdamW(net.parameters(), 2e-3, weight_decay=1e-4)
    steps_per = len(crops) // 64
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, 3e-3, total_steps=epochs * steps_per)
    best = 1e9
    for ep in range(epochs):
        net.train()
        perm = rng.permutation(len(crops))
        t0 = time.time()
        tot = 0
        for s in range(steps_per):
            X, Y = make_batch(crops, offs, perm[s * 64:(s + 1) * 64], rng)
            xy, _ = net(X)
            loss = F.smooth_l1_loss(xy, Y, beta=1.0)
            opt.zero_grad()
            loss.backward()
            opt.step()
            sched.step()
            tot += loss.item()
        net.eval()
        with torch.no_grad():
            errs = []
            for s in range(0, len(tcrops), 256):
                X, Y = make_batch(tcrops, toffs, np.arange(s, min(len(tcrops), s + 256)), rng, train=False)
                xy, _ = net(X)
                errs.append((xy - Y).norm(dim=1).numpy())
            e = np.concatenate(errs)
            d0 = np.linalg.norm(np.nan_to_num(toffs[:, 2:4]).clip(-46, 46), axis=1)
        print(f"ep {ep} loss {tot / steps_per:.3f} test err px@640 median {np.median(e):.2f} p90 {np.percentile(e, 90):.2f} "
              f"(detector {np.median(d0):.2f}/{np.percentile(d0, 90):.2f}) {time.time() - t0:.0f}s", flush=True)
        torch.save(net.state_dict(), out + ".pt")
    net.eval()
    torch.onnx.export(net, torch.zeros(1, 1, P, P), out, input_names=["patch"], output_names=["xy", "peak"],
                      dynamic_axes={"patch": {0: "b"}, "xy": {0: "b"}, "peak": {0: "b"}}, opset_version=13)
    print("exported", out, os.path.getsize(out))


if __name__ == "__main__":
    main()
