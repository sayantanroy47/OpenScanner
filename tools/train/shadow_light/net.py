import torch, torch.nn as nn, torch.nn.functional as F

# The lighting net: a small U-Net. In: the page squashed to S x S RGB (S a multiple of 64), 0-1. Out: the page's lighting per
# channel, T in (0, 1], at the same S x S. The app divides the full-size page by T, upsampled bilinearly.


def cbr(i, o, s=1):
    return nn.Sequential(nn.Conv2d(i, o, 3, s, 1, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True))


class LightNet(nn.Module):
    def __init__(self, c=(16, 24, 32, 48, 64, 96)):
        super().__init__()
        self.enc = nn.ModuleList()
        prev = 3
        for k, ch in enumerate(c):
            self.enc.append(nn.Sequential(cbr(prev, ch, 2), cbr(ch, ch)))
            prev = ch
        self.ctx = nn.Sequential(nn.Conv2d(c[-1], c[-1], 1), nn.ReLU(inplace=True))
        self.dec = nn.ModuleList()
        for k in range(len(c) - 1, 0, -1):
            last = k == 1  # the 1/2-size stage keeps one conv: it is the costliest
            self.dec.append(cbr(c[k] + c[k - 1], c[k - 1]) if last else nn.Sequential(cbr(c[k] + c[k - 1], c[k - 1]), cbr(c[k - 1], c[k - 1])))
        self.hi = cbr(3, 8)
        self.head = nn.Sequential(nn.Conv2d(c[0] + 8, 8, 1, bias=False), nn.BatchNorm2d(8), nn.ReLU(inplace=True), nn.Conv2d(8, 3, 3, 1, 1))

    def forward(self, x):
        x = x - 0.5
        skips = []
        h = x
        for e in self.enc:
            h = e(h)
            skips.append(h)
        h = h + self.ctx(h.mean((2, 3), keepdim=True))
        for k, d in enumerate(self.dec):
            s = skips[-2 - k]
            h = F.interpolate(h, size=s.shape[-2:], mode='bilinear', align_corners=False)
            h = d(torch.cat([h, s], 1))
        h = F.interpolate(h, size=x.shape[-2:], mode='bilinear', align_corners=False)
        z = self.head(torch.cat([h, self.hi(x)], 1))
        return torch.exp(-F.softplus(z))  # T in (0, 1]


def macs(model, size=384):
    total = [0]

    def hook(m, i, o):
        if isinstance(m, nn.Conv2d):
            total[0] += o.numel() * m.in_channels // m.groups * m.kernel_size[0] * m.kernel_size[1]
    hs = [m.register_forward_hook(hook) for m in model.modules() if isinstance(m, nn.Conv2d)]
    with torch.no_grad():
        model.eval()(torch.zeros(1, 3, size, size))
    for h in hs:
        h.remove()
    return total[0]


if __name__ == '__main__':
    m = LightNet()
    print('params', sum(p.numel() for p in m.parameters()), 'GMAC@384', macs(m) / 1e9, 'GMAC@320', macs(m, 320) / 1e9)
