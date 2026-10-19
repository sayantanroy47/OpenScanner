# SPDX-License-Identifier: AGPL-3.0-or-later
"""The page-corner network (M1 1.3-08): four corner heatmaps with a soft-argmax, and a presence logit.

Input  `luma`   [1, 1, 192, 192] float32, (y / 255 - 0.5) / 0.5.
Output `coords` [1, 8]  TL, TR, BR, BL as x0, y0, ... fractions of the frame, in image order.
       `presence` [1, 1] a logit; sigmoid gives P(a page is in frame).

The soft-argmax lives inside the graph so the Kotlin side has no decoding to get wrong, and so the
exported file is the whole detector. It uses only Conv, Relu, Resize, Add, Softmax, ReduceSum and Gemm.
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


class CornerNet(nn.Module):
    def __init__(self, heat=48):
        super().__init__()
        self.heat = heat
        self.stem = conv_bn(1, 16, 3, 2)  # 96
        self.s1 = stage(16, 24, 2, 2)  # 48
        self.s2 = stage(24, 40, 3, 2)  # 24
        self.s3 = stage(40, 80, 3, 2)  # 12
        self.s4 = stage(80, 128, 3, 2)  # 6
        self.l4 = nn.Conv2d(128, 48, 1)
        self.l3 = nn.Conv2d(80, 48, 1)
        self.l2 = nn.Conv2d(40, 48, 1)
        self.l1 = nn.Conv2d(24, 48, 1)
        self.smooth = nn.Sequential(conv_bn(48, 48, 3, 1, 48), conv_bn(48, 48, 1))
        self.head = nn.Conv2d(48, 4, 1)
        self.pres = nn.Linear(128, 1)
        xs = (torch.arange(heat, dtype=torch.float32) + 0.5) / heat
        self.register_buffer("gx", xs.view(1, 1, 1, heat))
        self.register_buffer("gy", xs.view(1, 1, heat, 1))

    def forward(self, x):
        x = self.stem(x)
        c1 = self.s1(x)
        c2 = self.s2(c1)
        c3 = self.s3(c2)
        c4 = self.s4(c3)
        p = self.l4(c4)
        p = F.interpolate(p, scale_factor=2.0, mode="nearest") + self.l3(c3)
        p = F.interpolate(p, scale_factor=2.0, mode="nearest") + self.l2(c2)
        p = F.interpolate(p, scale_factor=2.0, mode="nearest") + self.l1(c1)
        logits = self.head(self.smooth(p))  # [B, 4, 48, 48]
        b = logits.shape[0]
        prob = torch.softmax(logits.reshape(b, 4, -1), dim=-1).reshape(b, 4, self.heat, self.heat)
        px = (prob * self.gx).sum(dim=(2, 3))
        py = (prob * self.gy).sum(dim=(2, 3))
        coords = torch.stack([px, py], dim=2).reshape(b, 8)
        presence = self.pres(c4.mean(dim=(2, 3)))
        return coords, presence, logits
