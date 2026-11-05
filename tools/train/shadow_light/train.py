import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Trains LightNet on the pre-rendered set. Loss: masked L1 on log T plus L1 on its gradients (sharp shadow edges).
# Usage: train.py <data dir> <run name> [epochs] [size] [init checkpoint] [peak lr]
import os, glob, time, math, numpy as np, cv2, torch, torch.nn.functional as F
from torch.utils.data import Dataset, DataLoader
from net import LightNet, macs

HERE = _o.path.dirname(_o.path.abspath(__file__))


class Pages(Dataset):
    def __init__(self, root, ids, size, aug):
        self.root, self.ids, self.size, self.aug = root, ids, size, aug

    def __len__(self):
        return len(self.ids)

    def __getitem__(self, k):
        # Workers only decode (uint8); scaling, the log decode of T and the flips run on the GPU (see gpu_batch).
        n = self.ids[k]
        x = cv2.imread(f'{self.root}/x_{n:06d}.jpg')
        t = cv2.imread(f'{self.root}/t_{n:06d}.png')
        wp = f'{self.root}/w_{n:06d}.png'
        w = cv2.imread(wp, 0) if os.path.exists(wp) else np.full(x.shape[:2], 255, np.uint8)
        return torch.from_numpy(x), torch.from_numpy(t), torch.from_numpy(w)


LOG003 = math.log(0.03)


def gpu_batch(x, t, w, dev, aug):
    x = x.to(dev, non_blocking=True).flip(-1).permute(0, 3, 1, 2).float() / 255  # BGR -> RGB
    t = torch.exp(t.to(dev, non_blocking=True).flip(-1).permute(0, 3, 1, 2).float() / 255 * LOG003)
    w = w.to(dev, non_blocking=True)[:, None].float() / 255
    if aug:
        r = int(np.random.randint(8))
        if r & 1: x, t, w = x.flip(-1), t.flip(-1), w.flip(-1)
        if r & 2: x, t, w = x.flip(-2), t.flip(-2), w.flip(-2)
        if r & 4: x, t, w = x.transpose(-1, -2), t.transpose(-1, -2), w.transpose(-1, -2)
    return x.contiguous(), t.contiguous(), w.contiguous()


ASYM = 1.0  # extra weight on a lighting answered darker than it is: that error lifts (washes out) the page


def loss_fn(p, t, w):
    lp, lt = torch.log(p.clamp_min(1e-3)), torch.log(t.clamp_min(1e-3))
    d = (lp - lt).abs() * w * (1 + ASYM * (lp < lt).float())
    l1 = d.sum() / (w.sum() * 3 + 1)
    gx = ((lp[..., :, 1:] - lp[..., :, :-1]) - (lt[..., :, 1:] - lt[..., :, :-1])).abs() * w[..., :, 1:] * w[..., :, :-1]
    gy = ((lp[..., 1:, :] - lp[..., :-1, :]) - (lt[..., 1:, :] - lt[..., :-1, :])).abs() * w[..., 1:, :] * w[..., :-1, :]
    g = (gx.sum() + gy.sum()) / (w.sum() * 6 + 1)
    return l1 + 2.0 * g, l1


if __name__ == '__main__':
    root, name = _s.argv[1], _s.argv[2]
    epochs = int(_s.argv[3]) if len(_s.argv) > 3 else 30
    size = int(_s.argv[4]) if len(_s.argv) > 4 else 384
    ids = sorted(int(os.path.basename(p)[2:8]) for p in glob.glob(root + '/x_*.jpg') if os.path.exists(p.replace('x_', 't_').replace('.jpg', '.png')))
    ids = ids if len(ids) >= 20000 else ids[:-50]  # while pregen runs, the newest files may still be being written
    # validation: the last 500 of the first set and of the hard-negative set (round 2), when it exists
    val = [n for n in ids if 19500 <= n < 20000 or n >= 27500] if ids[-1] >= 27500 else ids[-1000:]
    vs = set(val)
    tr = [n for n in ids if n not in vs]
    dl = DataLoader(Pages(root, tr, size, True), batch_size=32, shuffle=True, num_workers=6, drop_last=True, persistent_workers=True, pin_memory=True)
    vl = DataLoader(Pages(root, val, size, False), batch_size=32, num_workers=2)
    dev = 'cuda'
    model = LightNet().to(dev)
    if len(_s.argv) > 5:
        model.load_state_dict(torch.load(_s.argv[5], map_location=dev, weights_only=True))
    lr = float(_s.argv[6]) if len(_s.argv) > 6 else 2e-3
    print('params', sum(p.numel() for p in model.parameters()), flush=True)
    opt = torch.optim.AdamW(model.parameters(), lr, weight_decay=1e-4)
    steps = epochs * len(dl)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, lr, total_steps=steps, pct_start=0.05)
    scaler = torch.amp.GradScaler('cuda')
    os.makedirs(f'{HERE}/runs', exist_ok=True)
    best = 9
    for ep in range(epochs):
        model.train()
        t0 = time.time(); tot = 0; n = 0
        for x, t, w in dl:
            x, t, w = gpu_batch(x, t, w, dev, True)
            with torch.autocast('cuda', dtype=torch.float16):
                p = model(x)
            loss, l1 = loss_fn(p.float(), t, w)
            opt.zero_grad(set_to_none=True)
            scaler.scale(loss).backward()
            scaler.step(opt); scaler.update(); sched.step()
            tot += l1.item(); n += 1
        model.eval(); vt = 0; vn = 0
        with torch.no_grad():
            for x, t, w in vl:
                x, t, w = gpu_batch(x, t, w, dev, False)
                _, l1 = loss_fn(model(x), t, w)
                vt += l1.item(); vn += 1
        v = vt / vn
        print(f'ep {ep} train {tot / n:.4f} val {v:.4f} {time.time() - t0:.0f}s', flush=True)
        if v < best:
            best = v
            torch.save(model.state_dict(), f'{HERE}/runs/{name}.pt')
    print('best', best)
