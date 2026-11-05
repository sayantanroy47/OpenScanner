"""Candidate outlines that do not depend on the model's one answer. All work on the still at 640 (grey, or colour)."""
import numpy as np
import cv2


def order(P):
    """4x2 points to a clockwise cycle starting at the top-left-most (smallest x+y)."""
    P = np.asarray(P, np.float64)
    c = P.mean(0)
    ang = np.arctan2(P[:, 1] - c[1], P[:, 0] - c[0])
    P = P[np.argsort(ang)]
    return np.roll(P, -int(np.argmin(P.sum(1))), axis=0)


def poly_area(P):
    x, y = P[:, 0], P[:, 1]
    return abs(np.dot(x, np.roll(y, -1)) - np.dot(y, np.roll(x, -1))) / 2


def convex(P):
    s = 0
    for i in range(4):
        a, b, c = P[i], P[(i + 1) % 4], P[(i + 2) % 4]
        cr = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if abs(cr) < 1e-6:
            return False
        sg = 1 if cr > 0 else -1
        if s == 0:
            s = sg
        elif sg != s:
            return False
    return True


def plausible(P, W, H, min_area=0.03):
    """Page-like: convex, big enough, corners not absurd, opposite sides of similar length, no sliver."""
    if not convex(P) or poly_area(P) < min_area * W * H:
        return False
    if P[:, 0].min() < -0.05 * W or P[:, 0].max() > 1.05 * W or P[:, 1].min() < -0.05 * H or P[:, 1].max() > 1.05 * H:
        return False
    L = np.linalg.norm(np.roll(P, -1, axis=0) - P, axis=1)
    if min(L[0], L[2]) < 0.4 * max(L[0], L[2]) or min(L[1], L[3]) < 0.4 * max(L[1], L[3]):
        return False
    w, h = (L[0] + L[2]) / 2, (L[1] + L[3]) / 2
    if max(w, h) > 3.6 * min(w, h):
        return False
    for i in range(4):
        a, b, c = P[i - 1], P[i], P[(i + 1) % 4]
        u, v = a - b, c - b
        cs = abs(np.dot(u, v)) / (np.linalg.norm(u) * np.linalg.norm(v) + 1e-9)
        if cs > 0.6:   # 53..127 degrees
            return False
    return True


# ------------------------------------------------------------------ the classic detector, as ClassicDocumentDetector does it
def classic(grey, thr=0.22):
    """Sobel, relative threshold, NMS, components, extreme points. Returns quads in pixels of grey."""
    g = grey.astype(np.float32)
    gx = cv2.Sobel(g, cv2.CV_32F, 1, 0, ksize=3)
    gy = cv2.Sobel(g, cv2.CV_32F, 0, 1, ksize=3)
    mag = cv2.magnitude(gx, gy)
    peak = mag.max()
    if peak <= 1:
        return []
    H, W = g.shape
    norm = mag + 1e-6
    sx = np.rint(gx / norm).astype(int); sy = np.rint(gy / norm).astype(int)
    yy, xx = np.mgrid[0:H, 0:W]
    f = mag[np.clip(yy + sy, 0, H - 1), np.clip(xx + sx, 0, W - 1)]
    b = mag[np.clip(yy - sy, 0, H - 1), np.clip(xx - sx, 0, W - 1)]
    t = peak * thr
    edges = ((mag >= t) & (mag >= f) & (mag >= b)).astype(np.uint8)
    edges[0, :] = edges[-1, :] = 0; edges[:, 0] = edges[:, -1] = 0
    frac = edges.mean()
    if frac < 0.0008 or frac > 0.22:
        return []
    n, lab, st, _ = cv2.connectedComponentsWithStats(edges, connectivity=8)
    minsize = max(24, (W + H) // 4)
    out = []
    keep = [i for i in range(1, n) if st[i, cv2.CC_STAT_AREA] >= minsize]
    ys, xs = np.nonzero(edges)
    ls = lab[ys, xs]
    for i in keep[:64]:
        m = ls == i
        x, y = xs[m], ys[m]
        a, d = x + y, x - y
        P = np.array([[x[a.argmin()], y[a.argmin()]], [x[d.argmax()], y[d.argmax()]], [x[a.argmax()], y[a.argmax()]], [x[d.argmin()], y[d.argmin()]]], np.float64)
        if len({tuple(p) for p in P}) < 4 or poly_area(P) <= 0.02 * W * H or not convex(P):
            continue
        out.append(P)
    return out


# ------------------------------------------------------------------ region candidates: rectangular shapes in a stack of thresholds
def _rect_quad(mask, min_area_px):
    """Quads for a binary mask's large components: the outer contour reduced to four corners. Keeps shapes that fill the quad."""
    out = []
    cs, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    for c in cs:
        a = cv2.contourArea(c)
        if a < min_area_px:
            continue
        hull = cv2.convexHull(c)
        peri = cv2.arcLength(hull, True)
        q = None
        for eps in (0.01, 0.02, 0.03, 0.05, 0.08):
            ap = cv2.approxPolyDP(hull, eps * peri, True)
            if len(ap) == 4:
                q = ap.reshape(4, 2).astype(np.float64)
                break
        if q is None:
            q = cv2.boxPoints(cv2.minAreaRect(hull)).astype(np.float64)
        q = order(q)
        if a / max(1.0, poly_area(q)) >= 0.75:
            out.append(q)
    return out


def regions(bgr, edge=320, levels=12, channels="Lab"):
    """Threshold each channel at several levels, both polarities, after closing away the text; keep rectangular components.
    Returns quads in the coordinates of bgr."""
    H, W = bgr.shape[:2]
    sc = edge / max(H, W)
    small = cv2.resize(bgr, (int(W * sc), int(H * sc)), interpolation=cv2.INTER_AREA)
    lab = cv2.cvtColor(small, cv2.COLOR_BGR2Lab)
    out = []
    h, w = small.shape[:2]
    min_px = 0.03 * w * h
    k3 = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (5, 5))
    planes = {"L": lab[..., 0], "a": lab[..., 1], "b": lab[..., 2]}
    for ch in channels:
        p = cv2.GaussianBlur(planes[ch], (0, 0), 1.0)
        lo, hi = np.percentile(p, [2, 98])
        if hi - lo < 12:
            continue
        for t in np.linspace(lo, hi, levels + 2)[1:-1]:
            m = (p > t).astype(np.uint8)
            for pol in (m, 1 - m):
                pol = cv2.morphologyEx(pol, cv2.MORPH_CLOSE, k3)
                pol = cv2.morphologyEx(pol, cv2.MORPH_OPEN, k3)
                out += _rect_quad(pol, min_px)
    return [q / sc for q in out]


# ------------------------------------------------------------------ line quads (Zhang-He / Tropin style): lines, every pair of pairs
def gradient(bgr_or_grey):
    """The strongest channel's Sobel at each pixel, on a Lab picture (colour) or the grey one; 1.0 sigma blur first."""
    im = cv2.GaussianBlur(bgr_or_grey, (0, 0), 1.0)
    if im.ndim == 2:
        im = im.astype(np.float32)
        return cv2.Sobel(im, cv2.CV_32F, 1, 0, ksize=3) / 4, cv2.Sobel(im, cv2.CV_32F, 0, 1, ksize=3) / 4
    lab = cv2.cvtColor(im, cv2.COLOR_BGR2Lab).astype(np.float32)
    gx = np.stack([cv2.Sobel(lab[..., i], cv2.CV_32F, 1, 0, ksize=3) for i in range(3)], -1) / 4
    gy = np.stack([cv2.Sobel(lab[..., i], cv2.CV_32F, 0, 1, ksize=3) for i in range(3)], -1) / 4
    best = (gx ** 2 + gy ** 2).argmax(-1)
    yy, xx = np.indices(best.shape)
    return gx[yy, xx, best], gy[yy, xx, best]


def lines_lsd(grey, top=28, min_len=0.08):
    """Long segments from LSD, merged by collinearity. Returns lines as (nx, ny, c, length) with nx*x+ny*y=c."""
    lsd = cv2.createLineSegmentDetector(cv2.LSD_REFINE_NONE)
    seg = lsd.detect(grey)[0]
    if seg is None:
        return []
    seg = seg.reshape(-1, 4).astype(np.float64)
    H, W = grey.shape
    L = np.hypot(seg[:, 2] - seg[:, 0], seg[:, 3] - seg[:, 1])
    keep = L >= 0.02 * max(H, W)
    seg, L = seg[keep], L[keep]
    idx = np.argsort(-L)
    lines = []
    for i in idx:   # greedy, longest first: a segment joins a line when both its ends lie close to it and its angle agrees
        x0, y0, x1, y1 = seg[i]
        d = np.array([x1 - x0, y1 - y0]); d /= np.linalg.norm(d)
        n = np.array([-d[1], d[0]]); c = n @ [x0, y0]
        for ln in lines:
            if abs(ln["n"] @ n) > 0.9986 and abs(ln["n"] @ [x0, y0] - ln["c"]) < 3.5 and abs(ln["n"] @ [x1, y1] - ln["c"]) < 3.5:
                ln["len"] += L[i]
                ln["pts"] += [(x0, y0), (x1, y1)]
                break
        else:
            lines.append(dict(n=n, c=c, len=L[i], pts=[(x0, y0), (x1, y1)]))
    out = []
    for ln in lines:
        P = np.array(ln["pts"], np.float64)
        m = P.mean(0)
        _, _, vt = np.linalg.svd(P - m)
        n = vt[1]
        out.append((n[0], n[1], n @ m, ln["len"]))
    out.sort(key=lambda r: -r[3])
    return [r for r in out if r[3] >= min_len * max(H, W)][:top]


def lines_hough(gx, gy, top=28, thetas=180, reach=3, min_mag=8.0):
    """Gradient-directed Hough: each strong edge pixel votes near the angle of its own gradient."""
    H, W = gx.shape
    mag = cv2.magnitude(gx, gy)
    t = max(min_mag, float(np.percentile(mag, 88)))
    ys, xs = np.nonzero(mag > t)
    ang = np.arctan2(gy[ys, xs], gx[ys, xs]) % np.pi
    ti = np.rint(ang / np.pi * thetas).astype(int)
    D = int(np.hypot(H, W)) + 2
    acc = np.zeros((thetas, 2 * D), np.float32)
    cs = np.cos(np.arange(thetas) * np.pi / thetas); sn = np.sin(np.arange(thetas) * np.pi / thetas)
    for dt in range(-reach, reach + 1):
        raw = ti + dt
        k = raw % thetas
        r = xs * cs[k] + ys * sn[k]
        np.add.at(acc, (k, np.clip(np.rint(r).astype(int) + D, 0, 2 * D - 1)), 1)
    blur = cv2.GaussianBlur(acc, (0, 0), 1.0)
    blur2 = cv2.dilate(blur, np.ones((5, 9), np.uint8))
    peaks = np.argwhere((blur >= blur2 - 1e-6) & (blur > 0))
    v = blur[peaks[:, 0], peaks[:, 1]]
    o = np.argsort(-v)[:top * 3]
    out = []
    for p in peaks[o]:
        th, r = p[0] * np.pi / thetas, float(p[1] - D)
        n = (np.cos(th), np.sin(th), r)
        if any(abs(n[0] * q[0] + n[1] * q[1]) > 0.9986 and abs(n[2] - q[2] * np.sign(n[0] * q[0] + n[1] * q[1])) < 6 for q in out):
            continue
        out.append((n[0], n[1], n[2], float(blur[p[0], p[1]])))
        if len(out) == top:
            break
    return out


def meet(a, b):
    den = a[0] * b[1] - a[1] * b[0]
    if abs(den) < 1e-6:
        return None
    return np.array([(a[2] * b[1] - a[1] * b[2]) / den, (a[0] * b[2] - a[2] * b[0]) / den])


class EdgeLook:
    """Quick support of a segment: the share of stations with a step across the line, within a pixel."""
    def __init__(self, gx, gy):
        self.gx, self.gy = gx, gy
        self.H, self.W = gx.shape

    def side(self, a, b, n=24, step=6.0):
        t = (np.arange(n) + 0.5) / n
        p = a[None] + t[:, None] * (b - a)
        x = np.rint(p[:, 0]).astype(int); y = np.rint(p[:, 1]).astype(int)
        ins = (x >= 1) & (x < self.W - 1) & (y >= 1) & (y < self.H - 1)
        d = b - a; L = np.linalg.norm(d) + 1e-9
        nx, ny = -d[1] / L, d[0] / L
        ok = np.zeros(n)
        xi, yi = x[ins], y[ins]
        dn = np.abs(self.gx[yi, xi] * nx + self.gy[yi, xi] * ny)
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            xj = np.clip(xi + dx, 0, self.W - 1); yj = np.clip(yi + dy, 0, self.H - 1)
            dn = np.maximum(dn, np.abs(self.gx[yj, xj] * nx + self.gy[yj, xj] * ny))
        ok[ins] = dn >= step
        return ok.mean()


def quads_from_lines(lines, look, W, H, keep=12, max_quads=6000, min_side=0.4):
    """Every pair of near-parallel lines with every pair across them, scored by the support on all four sides."""
    n = len(lines)
    if n < 4:
        return []
    L = np.array([(l[0], l[1], l[2]) for l in lines])
    ang = np.arctan2(L[:, 1], L[:, 0]) % np.pi
    pairs = []
    for i in range(n):
        for j in range(i + 1, n):
            d = abs(ang[i] - ang[j]); d = min(d, np.pi - d)
            if d < np.radians(25):
                pairs.append((i, j, ang[i]))
    cands = []
    done = 0
    for p, (a, b, ta) in enumerate(pairs):
        for (c, d, tc) in pairs[p + 1:]:
            dd = abs(ta - tc); dd = min(dd, np.pi - dd)
            if dd < np.radians(50) or len({a, b, c, d}) < 4:
                continue
            done += 1
            if done > max_quads:
                break
            P = [meet(L[a], L[c]), meet(L[c], L[b]), meet(L[b], L[d]), meet(L[d], L[a])]
            if any(x is None for x in P):
                continue
            P = np.array(P)
            if P[:, 0].min() < -0.02 * W or P[:, 0].max() > 1.02 * W or P[:, 1].min() < -0.02 * H or P[:, 1].max() > 1.02 * H:
                continue
            if poly_area(P) < 0.03 * W * H:
                continue
            P = order(P)
            if not plausible(P, W, H):
                continue
            per = np.array([look.side(P[i], P[(i + 1) % 4]) for i in range(4)])
            if per.min() < min_side:
                continue
            cands.append((per.mean() + 0.5 * per.min(), P))
        if done > max_quads:
            break
    cands.sort(key=lambda r: -r[0])
    out = []
    for s, P in cands:   # distinct outlines only
        if all(np.max(np.linalg.norm(P - Q, axis=1)) > 0.03 * max(W, H) for _, Q in out):
            out.append((s, P))
        if len(out) == keep:
            break
    return out
