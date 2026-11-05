import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Python mirror of filters.cpp relight (SH1 round 2), operation for operation in float32, for the parity check.
import numpy as np

FLOOR, CELL = np.float32(0.25), 4
f32 = np.float32


def smoothstep(x, lo, hi):
    t = np.clip((x - f32(lo)) / f32(hi - lo), 0, 1).astype(np.float32)
    return t * t * (f32(3) - f32(2) * t)


def relight(rgb, T, strength=1.0):
    h, w = rgb.shape[:2]
    S = T.shape[1]
    light = (f32(0.299) * T[0] + f32(0.587) * T[1] + f32(0.114) * T[2]).astype(np.float32)
    st = f32(strength)

    def gain_of(t):
        t = np.where(np.isnan(t), f32(1), np.where(t > FLOOR, t, FLOOR))
        t = np.minimum(t, f32(1))
        return (f32(1) + (f32(1) / t - f32(1)) * st).astype(np.float32)

    def light_at(px, py):  # px (n,), py (m,) -> (m, n)
        fx = (px.astype(np.float32) + f32(0.5)) * f32(S) / f32(w) - f32(0.5)
        fy = (py.astype(np.float32) + f32(0.5)) * f32(S) / f32(h) - f32(0.5)
        x0 = np.clip(np.floor(fx).astype(int), 0, S - 1); x1 = np.minimum(x0 + 1, S - 1)
        y0 = np.clip(np.floor(fy).astype(int), 0, S - 1); y1 = np.minimum(y0 + 1, S - 1)
        wx = np.clip(fx - x0, 0, 1).astype(np.float32); wy = np.clip(fy - y0, 0, 1).astype(np.float32)[:, None]
        a = light[y0]; b = light[y1]
        left = a[:, x0] * (1 - wy) + b[:, x0] * wy
        right = a[:, x1] * (1 - wy) + b[:, x1] * wy
        return left * (1 - wx) + right * wx

    gw, gh = (w + CELL - 1) // CELL, (h + CELL - 1) // CELL
    pad = np.zeros((gh * CELL, gw * CELL, 3), np.float64)
    pad[:h, :w] = rgb
    sums = pad.reshape(gh, CELL, gw, CELL, 3).sum((1, 3))
    ny = np.minimum(CELL, h - np.arange(gh) * CELL)[:, None]
    nx = np.minimum(CELL, w - np.arange(gw) * CELL)[None, :]
    n = (ny * nx).astype(np.float32)
    cr = (sums[..., 0].astype(np.float32) / n).astype(np.float32)
    cg = (sums[..., 1].astype(np.float32) / n).astype(np.float32)
    cb = (sums[..., 2].astype(np.float32) / n).astype(np.float32)
    cy = (f32(0.299) * cr + f32(0.587) * cg + f32(0.114) * cb).astype(np.float32)
    r8 = rgb.astype(np.int32)
    lu = (77 * r8[..., 0] + 150 * r8[..., 1] + 29 * r8[..., 2]) >> 8
    hist = np.bincount(lu.ravel(), minlength=256)
    paper = f32(np.argmax(np.cumsum(hist) >= 0.99 * h * w))
    gcell = gain_of(light_at(np.arange(gw) * CELL + 1.5, np.arange(gh) * CELL + 1.5))
    sel = (gcell < f32(1.05)) & (cy > f32(0.85) * paper)
    if sel.sum() * CELL * CELL > 1000:
        pc = [float((c - cy)[sel].astype(np.float64).sum() / sel.sum()) for c in (cr, cg, cb)]
    else:
        pc = [0.0, 0.0, 0.0]
    pc = [f32(v) for v in pc]

    fxs = (np.arange(w, dtype=np.float32) - f32(1.5)) / f32(CELL)
    gx0 = np.clip(np.floor(fxs).astype(int), 0, gw - 1); gx1 = np.minimum(gx0 + 1, gw - 1)
    gwx = np.clip(fxs - gx0, 0, 1).astype(np.float32)
    fys = (np.arange(h, dtype=np.float32) - f32(1.5)) / f32(CELL)
    j0 = np.clip(np.floor(fys).astype(int), 0, gh - 1); j1 = np.minimum(j0 + 1, gh - 1)
    wy = np.clip(fys - j0, 0, 1).astype(np.float32)[:, None]

    def cell(v):
        a = v[j0]; b = v[j1]
        left = a[:, gx0] * (1 - wy) + b[:, gx0] * wy
        right = a[:, gx1] * (1 - wy) + b[:, gx1] * wy
        return left * (1 - gwx) + right * gwx

    g = gain_of(light_at(np.arange(w), np.arange(h)))
    x = rgb.astype(np.float32)
    r, gr, b = x[..., 0], x[..., 1], x[..., 2]
    lum = f32(0.299) * r + f32(0.587) * gr + f32(0.114) * b
    sy = cell(cy)
    scr, scg, scb = cell(cr) - sy, cell(cg) - sy, cell(cb) - sy
    sat = np.sqrt(scr * scr + scg * scg + scb * scb) / np.maximum(sy, f32(16))
    sal = smoothstep(sat, 0.15, 0.35)
    cgain = np.minimum(g, f32(1.8)) - f32(1)
    to_paper = smoothstep(g, 1.1, 1.5) * (f32(1) - sal)
    detail = lum - sy
    lifted = smoothstep(g, 1.1, 1.6)
    kept = f32(1) - lifted + lifted * smoothstep(np.abs(detail), 1.5, 5.0)
    base = (sy + detail * kept) * g
    out = np.stack([base + ((ch - lum) + cgain * sc) * (f32(1) - to_paper) + p * to_paper
                    for ch, sc, p in ((r, scr, pc[0]), (gr, scg, pc[1]), (b, scb, pc[2]))], -1)
    return np.where(out <= 0, 0, np.where(out >= 255, 255, np.floor(out + f32(0.5)))).astype(np.uint8)
