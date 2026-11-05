"""Approach 1: iterative refinement in rectified space.

Each pass maps a strip along every side of the current outline into the page's own (rectified) frame, where the side is
almost horizontal or vertical. There the strip is averaged along the side in short chunks (the edge is a straight step,
text and noise are not), the step of the right polarity is found in each chunk to a fraction of a pixel, a line is fitted
through them (RANSAC, then weighted least squares), mapped back through the inverse homography, and the four lines are
intersected for the new corners. Passes repeat with a narrower band until the corners move less than `stop` pixels.

refine(img, q, **params) -> (q, info). img: grey uint8 (any resolution), q: 4x2 fractions TL,TR,BR,BL.
"""
import numpy as np
import cv2

DEFAULTS = dict(
    band0=0.05,      # first pass half-band, share of the page's mean side
    band1=0.012,     # later passes
    band_min=6.0,    # px
    chunks=40,       # stations along a side
    margin_t=0.06,   # share of the side skipped at each end (corners, page curl)
    cands=4,         # peaks kept a station
    tol=1.0,         # inlier distance, px of the working image
    min_support=0.4, # share of stations on the line
    max_turn=12.0,   # degrees a side may turn in one pass
    dist_pen=0.5,    # a candidate line loses this much at the edge of the band
    outer=0.0,       # bonus for the outermost line, share
    iters=3,
    stop=0.5,        # px
    sigma=1.0,       # blur across the edge, px
    polarity="region",
    tries=120,
    max_move=2.0,    # corner may move at most this many bands
)


def _intersect(p0, p1, q0, q1):
    d1 = p1 - p0
    d2 = q1 - q0
    den = d1[0] * d2[1] - d1[1] * d2[0]
    if abs(den) < 1e-12:
        return None
    t = ((q0[0] - p0[0]) * d2[1] - (q0[1] - p0[1]) * d2[0]) / den
    return p0 + t * d1


def _convex(P):
    s = 0
    for i in range(4):
        a, b, c = P[i], P[(i + 1) % 4], P[(i + 2) % 4]
        cr = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
        if abs(cr) < 1e-9:
            return False
        sg = 1 if cr > 0 else -1
        if s == 0:
            s = sg
        elif sg != s:
            return False
    return True


def _homography(P, W, Hh):
    dst = np.float32([[0, 0], [W, 0], [W, Hh], [0, Hh]])
    return cv2.getPerspectiveTransform(np.float32(P), dst).astype(np.float64)


def _map(Hinv, pts):
    pts = np.asarray(pts, np.float64)
    X = pts @ Hinv[:, :2].T + Hinv[:, 2]
    return X[..., :2] / X[..., 2:3]


def side_frame(side, W, Hh):
    """origin, along-unit, inward-unit and length of side `side` in the rectified frame."""
    if side == 0:   # top: TL -> TR, inward +y
        return np.array([0.0, 0.0]), np.array([1.0, 0.0]), np.array([0.0, 1.0]), W
    if side == 1:   # right: TR -> BR, inward -x
        return np.array([W, 0.0]), np.array([0.0, 1.0]), np.array([-1.0, 0.0]), Hh
    if side == 2:   # bottom: BR -> BL, inward -y
        return np.array([W, Hh]), np.array([-1.0, 0.0]), np.array([0.0, -1.0]), W
    return np.array([0.0, Hh]), np.array([0.0, -1.0]), np.array([1.0, 0.0]), Hh   # left: BL -> TL, inward +x


def fit_side(img, Hinv, side, W, Hh, half, p, rng, scale):
    """The side found again: two points on it in image pixels, or None. scale = image px per rectified px."""
    o, u, n, L = side_frame(side, W, Hh)
    t0, t1 = p["margin_t"] * L, (1 - p["margin_t"]) * L
    nt = max(p["chunks"], int(t1 - t0))
    ts = np.linspace(t0, t1, nt)
    ss = np.arange(-half, half + 1e-6, 1.0)
    pts = o + ts[:, None, None] * u + ss[None, :, None] * n          # nt x ns x 2 rectified
    src = _map(Hinv, pts.reshape(-1, 2))
    src = src.reshape(nt, len(ss), 2).astype(np.float32)
    h, w = img.shape
    inside = (src[..., 0] >= 0) & (src[..., 0] <= w - 1) & (src[..., 1] >= 0) & (src[..., 1] <= h - 1)
    strip = cv2.remap(img, src[..., 0], src[..., 1], cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
    # chunks along the side
    K = p["chunks"]
    edges = np.linspace(0, nt, K + 1).astype(int)
    prof = np.zeros((K, len(ss)), np.float32)
    ok = np.zeros((K, len(ss)), bool)
    tc = np.zeros(K)
    for k in range(K):
        a, b = edges[k], max(edges[k] + 1, edges[k + 1])
        m = inside[a:b]
        cnt = m.sum(0)
        prof[k] = np.where(cnt > 0, (strip[a:b] * m).sum(0) / np.maximum(cnt, 1), 0)
        ok[k] = cnt >= (b - a) * 0.8
        tc[k] = ts[a:b].mean()
    if p["sigma"] > 0:
        prof = cv2.GaussianBlur(prof, (0, 0), sigmaX=p["sigma"], sigmaY=1e-3)
    d = np.zeros_like(prof)
    d[:, 1:-1] = (prof[:, 2:] - prof[:, :-2]) / 2
    valid = ok.copy()
    valid[:, 0] = valid[:, -1] = False
    valid[:, 1:-1] &= ok[:, 2:] & ok[:, :-2]
    d[~valid] = 0
    if p["polarity"] == "region":
        c = len(ss) // 2
        inn = prof[:, c:][ok[:, c:]]
        out = prof[:, :c][ok[:, :c]]
        if len(inn) == 0 or len(out) == 0:
            return None
        sign = 1.0 if inn.mean() >= out.mean() else -1.0
        r = np.clip(d * sign, 0, None)
    else:
        r = np.abs(d)
    if p.get("mode", "ransac") == "hough":
        return _hough(r, ok, tc, ss, half, L, o, u, n, Hinv, p)
    pos = r[r > 0]
    floor = max(2.0, np.median(pos) if len(pos) else 2.0)
    cs, ct, cw, cst = [], [], [], []
    for k in range(K):
        rk = r[k]
        lm = np.where((rk[1:-1] >= rk[:-2]) & (rk[1:-1] >= rk[2:]) & (rk[1:-1] > floor))[0] + 1
        if len(lm) == 0:
            continue
        top = lm[np.argsort(-rk[lm])[:p["cands"]]]
        for j in top:
            y0, y1, y2 = rk[j - 1], rk[j], rk[j + 1]
            den = y0 - 2 * y1 + y2
            off = 0.5 * (y0 - y2) / den if abs(den) > 1e-6 else 0.0
            cs.append(ss[j] + np.clip(off, -0.5, 0.5))
            ct.append(tc[k])
            cw.append(rk[j])
            cst.append(k)
    need = K * p["min_support"]
    if len(cs) < need:
        return None
    cs, ct, cw, cst = map(np.array, (cs, ct, cw, cst))
    tol = p["tol"] / scale
    maxb = np.tan(np.radians(p["max_turn"]))
    best = None
    n_c = len(cs)
    for _ in range(p["tries"]):
        i, j = rng.integers(n_c), rng.integers(n_c)
        if cst[i] == cst[j]:
            continue
        b = (cs[j] - cs[i]) / (ct[j] - ct[i])
        if abs(b) > maxb:
            continue
        a = cs[i] - b * ct[i]
        inl = np.abs(cs - (a + b * ct)) < tol
        support = len(np.unique(cst[inl]))
        mid = a + b * L / 2
        score = support * (1 - p["dist_pen"] * abs(mid) / half) - p["outer"] * K * mid / half + 1e-3 * cw[inl].sum() / (cw.sum() + 1e-9)
        if best is None or score > best[0]:
            best = (score, a, b)
    if best is None:
        return None
    _, a, b = best
    inl = np.abs(cs - (a + b * ct)) < tol
    if len(np.unique(cst[inl])) < need:
        return None
    for _ in range(2):
        inl = np.abs(cs - (a + b * ct)) < tol
        if inl.sum() < 2:
            break
        A = np.stack([np.ones(inl.sum()), ct[inl]], 1)
        wt = np.sqrt(cw[inl])
        coef, *_ = np.linalg.lstsq(A * wt[:, None], cs[inl] * wt, rcond=None)
        a, b = coef
    e0 = o + 0 * u + a * n
    e1 = o + L * u + (a + b * L) * n
    E = _map(Hinv, np.stack([e0, e1]))
    return E[0], E[1], len(np.unique(cst[inl])) / K


def _hough(r, ok, tc, ss, half, L, o, u, n, Hinv, p):
    """Dense search over lines s = a + b t: the score is the summed (clipped) step response the line crosses."""
    K, S = r.shape
    smax = r.max(1)
    has = smax > 0
    if has.sum() < K * p["min_support"]:
        return None
    clipv = max(1e-6, np.percentile(smax[has], p.get("clip_pct", 60)))
    rc = np.minimum(r, clipv) / clipv                              # each station votes at most 1
    maxb = np.tan(np.radians(p["max_turn"]))
    tcen = tc - L / 2
    span = max(1.0, np.abs(tcen).max())
    nb = int(2 * maxb * span / p.get("slope_step", 0.5)) + 1
    bs = np.linspace(-maxb, maxb, max(1, nb)) if nb > 1 else np.zeros(1)
    as_ = np.arange(ss[0], ss[-1] + 1e-6, p.get("offset_step", 0.5))
    # position of each (a, b) line at each station, as a fractional index into the profile
    pos = (as_[None, :, None] + bs[:, None, None] * tcen[None, None, :] - ss[0])   # nb x na x K
    i0 = np.floor(pos).astype(int)
    fr = pos - i0
    valid = (i0 >= 0) & (i0 < S - 1)
    i0c = np.clip(i0, 0, S - 2)
    kk = np.arange(K)[None, None, :]
    val = rc[kk, i0c] * (1 - fr) + rc[kk, i0c + 1] * fr
    val[~valid] = 0
    score = val.sum(2)                                                             # nb x na
    pen = p["dist_pen"] * np.abs(as_)[None, :] / half * K * 0.5
    score = score - pen
    bi, ai = np.unravel_index(np.argmax(score), score.shape)
    a, b = as_[ai], bs[bi]
    support = (val[bi, ai] > 0.3).sum()
    if support < K * p["min_support"]:
        return None
    # sub-pixel: the response peak of every station within a pixel and a half of the line, then weighted least squares
    tsel, ssel, wsel = [], [], []
    for k in range(K):
        c = a + b * tcen[k]
        j = int(round(c - ss[0]))
        if j < 1 or j >= S - 1:
            continue
        lo, hi = max(1, j - 2), min(S - 2, j + 2)
        jj = lo + int(np.argmax(r[k, lo:hi + 1]))
        y0, y1, y2 = r[k, jj - 1], r[k, jj], r[k, jj + 1]
        if y1 <= 0:
            continue
        den = y0 - 2 * y1 + y2
        off = 0.5 * (y0 - y2) / den if abs(den) > 1e-6 else 0.0
        sv = ss[jj] + np.clip(off, -0.5, 0.5)
        if abs(sv - c) > p["tol"] * 1.5:
            continue
        tsel.append(tcen[k]); ssel.append(sv); wsel.append(min(y1, clipv))
    if len(tsel) >= max(3, K * p["min_support"]):
        A = np.stack([np.ones(len(tsel)), tsel], 1)
        wt = np.sqrt(np.array(wsel))
        coef, *_ = np.linalg.lstsq(A * wt[:, None], np.array(ssel) * wt, rcond=None)
        if abs(coef[1]) <= maxb and abs(coef[0] - a) < 2 * p["tol"]:
            a, b = coef
    # back to the side's own parameter t (from its start)
    a0 = a - b * L / 2
    e0 = o + a0 * n
    e1 = o + L * u + (a0 + b * L) * n
    E = _map(Hinv, np.stack([e0, e1]))
    return E[0], E[1], support / K


def refine(img, q, **kw):
    p = dict(DEFAULTS)
    p.update(kw)
    h, w = img.shape
    img = img.astype(np.float32)
    P = np.asarray(q, np.float64) * [w, h]
    rng = np.random.default_rng(1)
    info = dict(passes=0, sides=[])
    start = P.copy()
    for it in range(int(p["iters"])):
        Wp = (np.linalg.norm(P[1] - P[0]) + np.linalg.norm(P[2] - P[3])) / 2
        Hp = (np.linalg.norm(P[3] - P[0]) + np.linalg.norm(P[2] - P[1])) / 2
        if Wp < 20 or Hp < 20:
            break
        Hm = _homography(P, Wp, Hp)
        Hinv = np.linalg.inv(Hm)
        side_mean = (Wp + Hp) / 2
        half = max(p["band_min"], (p["band0"] if it == 0 else p["band1"]) * side_mean)
        lines = []
        found = []
        for side in range(4):
            f = fit_side(img, Hinv, side, Wp, Hp, half, p, rng, 1.0)
            if f is None:
                a, b = P[side], P[(side + 1) % 4]
                lines.append((a, b))
                found.append(0.0)
            else:
                lines.append((f[0], f[1]))
                found.append(f[2])
        newP = P.copy()
        bad = False
        for i in range(4):
            c = _intersect(*lines[(i - 1) % 4], *lines[i])
            if c is None or np.linalg.norm(c - P[i]) > p["max_move"] * half:
                bad = True
                break
            newP[i] = c
        if bad or not _convex(newP):
            break
        move = np.max(np.linalg.norm(newP - P, axis=1))
        P = newP
        info["passes"] = it + 1
        info["sides"] = found
        if move < p["stop"]:
            break
    P[:, 0] = np.clip(P[:, 0], 0, w)
    P[:, 1] = np.clip(P[:, 1], 0, h)
    return P / [w, h], info
