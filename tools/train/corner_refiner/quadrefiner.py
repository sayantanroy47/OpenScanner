"""Corner refinement candidates. run(name, grey, quad01) -> quad01."""
import numpy as np
import cv2

STATIONS = 48
PROFILE = False
OUTERMOST = False
CANDS = 3


def run(name, grey, q):
    if name == "base":
        return q
    params = dict(band=0.06, polarity="majority", min_support=0.5, max_angle=15.0, sigma=1.2, tol=1.5, dist_pen=0.0, cover=0.0, outer=0.0, strength=0.0)
    for part in name.split(","):
        if "=" in part:
            k, v = part.split("=")
            params[k] = v if k == "polarity" else float(v)
    global PROFILE
    PROFILE = params.pop("profile", 0) == 1
    global OUTERMOST
    OUTERMOST = params.pop("outermost", 0) == 1
    global CANDS
    CANDS = int(params.pop("cands", 3))
    return refine(grey, q, **params)


def _cross(a, b):
    return a[0] * b[1] - a[1] * b[0]


def convex(P):
    s = 0
    for i in range(4):
        a, b, c = P[i], P[(i + 1) % 4], P[(i + 2) % 4]
        cr = _cross(b - a, c - b)
        if abs(cr) < 1e-9:
            return False
        sg = 1 if cr > 0 else -1
        if s == 0:
            s = sg
        elif sg != s:
            return False
    return True


def fit_side(img, gx, gy, a, b, centre, band, polarity, min_support, max_angle, tol, rng, dist_pen, cover, outer, strength):
    h, w = img.shape
    d = b - a
    L = np.linalg.norm(d)
    if L < 20:
        return None
    u = d / L
    n = np.array([-u[1], u[0]])
    if np.dot(centre - (a + b) / 2, n) < 0:  # n points into the page
        n = -n
    half = max(4.0, band)
    ts = np.linspace(0.08, 0.92, STATIONS)
    ss = np.arange(-half, half + 0.5, 1.0)
    base = a[None, :] + ts[:, None] * d[None, :]                     # S x 2
    pts = base[:, None, :] + ss[None, :, None] * n[None, None, :]     # S x K x 2
    inside = (pts[..., 0] >= 1) & (pts[..., 0] < w - 2) & (pts[..., 1] >= 1) & (pts[..., 1] < h - 2)
    mx = pts[..., 0].astype(np.float32); my = pts[..., 1].astype(np.float32)
    if PROFILE:
        # intensity along the normal on three parallel lines (tangent smoothing), then a central difference
        acc = 0
        for o in (-1.0, 0.0, 1.0):
            acc = acc + cv2.remap(img, (mx + o * u[0]).astype(np.float32), (my + o * u[1]).astype(np.float32), cv2.INTER_LINEAR)
        prof = acc / 3
        dn = np.zeros_like(prof)
        dn[:, 1:-1] = (prof[:, 2:] - prof[:, :-2]) / 2
    else:
        sgx = cv2.remap(gx, mx, my, cv2.INTER_LINEAR)
        sgy = cv2.remap(gy, mx, my, cv2.INTER_LINEAR)
        dn = sgx * n[0] + sgy * n[1]
    dn[~inside] = 0
    mag = np.abs(dn)
    if polarity == "region":
        # which side is lighter on average: the page body against what is beyond it
        P = prof if PROFILE else cv2.remap(img, mx, my, cv2.INTER_LINEAR)
        K = P.shape[1] // 2
        m = inside
        ins = np.where(m[:, K:], P[:, K:], np.nan); out = np.where(m[:, :K], P[:, :K], np.nan)
        sign = 1 if np.nanmean(ins) >= np.nanmean(out) else -1
        resp = np.clip(dn * sign, 0, None)
    elif polarity == "majority":
        pos = np.where(dn > 0, dn, 0).max(axis=1).sum()
        neg = np.where(dn < 0, -dn, 0).max(axis=1).sum()
        sign = 1 if pos >= neg else -1
        resp = np.clip(dn * sign, 0, None)
    elif polarity == "bright":
        resp = np.clip(dn, 0, None)
    else:
        resp = mag
    # candidate points: top-3 local maxima per station
    cands = []
    floor = max(4.0, np.percentile(resp[resp > 0], 50) if np.any(resp > 0) else 4.0)
    for i in range(STATIONS):
        r = resp[i]
        if not inside[i].any():
            continue
        lm = np.where((r[1:-1] >= r[:-2]) & (r[1:-1] >= r[2:]) & (r[1:-1] > floor))[0] + 1
        if len(lm) == 0:
            continue
        top = lm[np.argsort(-r[lm])[:CANDS]]
        if OUTERMOST and lm[0] not in top:
            top = np.append(top, lm[0])
        for k in top:
            # sub-pixel by parabola
            y0, y1, y2 = r[k - 1], r[k], r[k + 1]
            den = y0 - 2 * y1 + y2
            off = 0.5 * (y0 - y2) / den if abs(den) > 1e-6 else 0.0
            s = ss[k] + np.clip(off, -0.5, 0.5)
            cands.append((i, ts[i], s, r[k]))
    if len(cands) < STATIONS * min_support:
        return None
    C = np.array(cands)
    st = C[:, 0].astype(int); tt = C[:, 1]; sv = C[:, 2]; wv = C[:, 3]
    # line in (t, s) space: s = alpha + beta * t (t scaled to pixels along the side)
    tp = tt * L
    max_beta = np.tan(np.radians(max_angle))
    ref = strength * np.percentile(wv, 90) if strength > 0 else 0
    best = None
    for _ in range(150):
        i, j = rng.choice(len(C), 2, replace=False)
        if st[i] == st[j]:
            continue
        beta = (sv[j] - sv[i]) / (tp[j] - tp[i])
        if abs(beta) > max_beta:
            continue
        alpha = sv[i] - beta * tp[i]
        res = np.abs(sv - (alpha + beta * tp))
        inl = res < tol
        # one vote per station, weighted by response
        stations = np.unique(st[inl])
        if cover > 0:
            thirds = np.bincount(np.minimum(stations * 3 // STATIONS, 2), minlength=3)
            if thirds.min() < cover * STATIONS / 3:
                continue
        mid = alpha + beta * L / 2
        if ref > 0:
            best_per = np.zeros(STATIONS)
            np.maximum.at(best_per, st[inl], wv[inl])
            support = np.minimum(1.0, best_per / ref).sum()
        else:
            support = len(stations)
        score = support * (1 - dist_pen * abs(mid) / half) - outer * mid / half * STATIONS + 1e-3 * wv[inl].sum() / (wv.sum() + 1e-6)
        if best is None or score > best[0]:
            best = (score, alpha, beta, inl)
    if best is None:
        return None
    score, alpha, beta, inl = best
    if len(np.unique(st[inl])) < STATIONS * min_support:
        return None
    # weighted least squares refit on inliers, one more round
    for _ in range(2):
        A = np.stack([np.ones(inl.sum()), tp[inl]], 1)
        wts = wv[inl]
        coef, *_ = np.linalg.lstsq(A * wts[:, None] ** 0.5, sv[inl] * wts ** 0.5, rcond=None)
        alpha, beta = coef
        inl = np.abs(sv - (alpha + beta * tp)) < tol
    p0 = a + n * alpha
    p1 = a + d + n * (alpha + beta * L)
    return p0, p1


def intersect(p0, p1, q0, q1):
    d1 = p1 - p0; d2 = q1 - q0
    den = _cross(d1, d2)
    if abs(den) < 1e-9:
        return None
    t = _cross(q0 - p0, d2) / den
    return p0 + t * d1


def refine(grey, q, band, polarity, min_support, max_angle, sigma, tol, dist_pen, cover, outer, strength):
    h, w = grey.shape
    img = grey.astype(np.float32)
    if sigma > 0:
        img = cv2.GaussianBlur(img, (0, 0), sigma)
    gx = cv2.Sobel(img, cv2.CV_32F, 1, 0, ksize=3) / 8
    gy = cv2.Sobel(img, cv2.CV_32F, 0, 1, ksize=3) / 8
    P = q * [w, h]
    centre = P.mean(0)
    diag = np.hypot(w, h)
    bandpx = band * diag
    rng = np.random.default_rng(1)
    lines = []
    for i in range(4):
        a, b = P[i], P[(i + 1) % 4]
        f = fit_side(img, gx, gy, a, b, centre, bandpx, polarity, min_support, max_angle, tol, rng, dist_pen, cover, outer, strength)
        lines.append(f if f is not None else (a, b))
    out = P.copy()
    for i in range(4):
        prev = lines[(i - 1) % 4]; cur = lines[i]
        c = intersect(prev[0], prev[1], cur[0], cur[1])
        if c is None or np.linalg.norm(c - P[i]) > 2.0 * bandpx:
            return q
        out[i] = c
    if not convex(out):
        return q
    out[:, 0] = np.clip(out[:, 0], 0, w); out[:, 1] = np.clip(out[:, 1], 0, h)
    return (out / [w, h]).astype(np.float32)
