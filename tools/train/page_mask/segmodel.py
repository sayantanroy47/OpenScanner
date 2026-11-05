# SPDX-License-Identifier: AGPL-3.0-or-later
"""S4: page mask + corner network (page_mask_v1 candidate).

Same backbone family as tools/train/detector/model.py (CornerNet), at 256 px, with a page-mask head at 128 px
next to the corner heatmaps. The mask is what the still path fits its outline to; the corners stay so the
model is a drop-in replacement for page_corners_v3's contract as well.

Input  `luma`     [1, 1, 256, 256] float32, (y / 255 - 0.5) / 0.5, the whole frame squashed square.
Output `coords`   [1, 8]  TL, TR, BR, BL fractions (soft-argmax of 64 x 64 heatmaps), image order.
       `presence` [1, 1]  logit.
       `mask`     [1, 1, 128, 128] page logits (> 0 = page), pixel centres at (i + 0.5) / 128.
"""
import torch
import torch.nn as nn
import torch.nn.functional as F


def conv_bn(i, o, k=3, s=1, g=1):
    return nn.Sequential(nn.Conv2d(i, o, k, s, k // 2, groups=g, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True))


class Block(nn.Module):
    def __init__(self, i, o, s, e=3):
        super().__init__()
        m = i * e
        self.body = nn.Sequential(conv_bn(i, m, 1), conv_bn(m, m, 3, s, m), nn.Conv2d(m, o, 1, bias=False), nn.BatchNorm2d(o))
        self.skip = s == 1 and i == o

    def forward(self, x):
        y = self.body(x)
        return x + y if self.skip else y


def stage(i, o, n, s):
    return nn.Sequential(Block(i, o, s), *[Block(o, o, 1) for _ in range(n - 1)])


class Context(nn.Module):
    """LR-ASPP-style global context on the deepest features: a pooled gate, so a page is judged as a whole."""

    def __init__(self, c):
        super().__init__()
        self.gate = nn.Conv2d(c, c, 1)

    def forward(self, x):
        return x * torch.sigmoid(self.gate(x.mean(dim=(2, 3), keepdim=True)))


class SegNet(nn.Module):
    def __init__(self, size=256, width=1.0, lite=False):
        super().__init__()
        w = lambda c: int(round(c * width))
        self.size = size
        self.heat = size // 4
        self.lite = lite
        deep = 3 if lite else 4                      # lite: page_corners_v3's own backbone
        self.stem = conv_bn(1, w(16), 3, 2)        # 1/2
        self.s1 = stage(w(16), w(24), 2, 2)        # 1/4
        self.s2 = stage(w(24), w(40), 3, 2)        # 1/8
        self.s3 = stage(w(40), w(80), deep, 2)     # 1/16
        self.s4 = stage(w(80), w(128), deep, 2)    # 1/32
        self.ctx = Context(w(128))
        f = 48
        self.l4 = nn.Conv2d(w(128), f, 1)
        self.l3 = nn.Conv2d(w(80), f, 1)
        self.l2 = nn.Conv2d(w(40), f, 1)
        self.l1 = nn.Conv2d(w(24), f, 1)
        self.smooth = nn.Sequential(conv_bn(f, f, 3, 1, f), conv_bn(f, f, 1))
        self.head = nn.Conv2d(f, 4, 1)
        if lite:  # a 16-channel mask path: squeezed at 1/4, then one skip from the stem and one depthwise layer at 1/2
            self.msqueeze = nn.Conv2d(f, 16, 1)
            self.l0 = nn.Conv2d(w(16), 16, 1)
            self.msmooth = nn.Sequential(conv_bn(16, 16, 3, 1, 16), conv_bn(16, 16, 1))
            self.mhead = nn.Conv2d(16, 1, 1)
        else:
            self.l0 = nn.Conv2d(w(16), f, 1)
            self.msmooth = nn.Sequential(conv_bn(f, f, 3, 1, f), conv_bn(f, f, 1), conv_bn(f, f, 3, 1, f), conv_bn(f, 24, 1))
            self.mhead = nn.Conv2d(24, 1, 1)
        self.pres = nn.Linear(w(128), 1)
        xs = (torch.arange(self.heat, dtype=torch.float32) + 0.5) / self.heat
        self.register_buffer("gx", xs.view(1, 1, 1, self.heat))
        self.register_buffer("gy", xs.view(1, 1, self.heat, 1))

    def forward(self, x):
        c0 = self.stem(x)
        c1 = self.s1(c0)
        c2 = self.s2(c1)
        c3 = self.s3(c2)
        c4 = self.ctx(self.s4(c3))
        p = self.l4(c4)
        p = F.interpolate(p, scale_factor=2.0, mode="nearest") + self.l3(c3)
        p = F.interpolate(p, scale_factor=2.0, mode="nearest") + self.l2(c2)
        p = F.interpolate(p, scale_factor=2.0, mode="nearest") + self.l1(c1)   # 1/4
        logits = self.head(self.smooth(p))
        b = logits.shape[0]
        prob = torch.softmax(logits.reshape(b, 4, -1), dim=-1).reshape(b, 4, self.heat, self.heat)
        px = (prob * self.gx).sum(dim=(2, 3))
        py = (prob * self.gy).sum(dim=(2, 3))
        coords = torch.stack([px, py], dim=2).reshape(b, 8)
        presence = self.pres(c4.mean(dim=(2, 3)))
        q = self.msqueeze(p) if self.lite else p
        m = F.interpolate(q, scale_factor=2.0, mode="bilinear", align_corners=False) + self.l0(c0)  # 1/2
        mask = self.mhead(self.msmooth(m))
        return coords, presence, logits, mask


class Export(nn.Module):
    def __init__(self, n):
        super().__init__()
        self.n = n

    def forward(self, x):
        c, p, _, m = self.n(x)
        return c, p, m


def export(net, out, size=256):
    net = net.cpu().eval()
    torch.onnx.export(Export(net), torch.zeros(1, 1, size, size), out, input_names=["luma"],
                      output_names=["coords", "presence", "mask"], opset_version=17)
