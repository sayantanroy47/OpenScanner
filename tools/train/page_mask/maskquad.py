"""S4: the page outline from a page mask, in plain numpy so the Kotlin port (MaskQuad.kt) can follow it step by step.

quad(logits n x n, W, H) -> 4x2 fractions TL, TR, BR, BL (clockwise from the top-left-most corner), or None.
1. the mask is logits > 0; the biggest 4-connected piece is the page (ties: the first found in row order);
2. edge points: between a page pixel and a non-page neighbour, at the logit's zero crossing (linear between centres);
   a page pixel on the grid's border gives a point on the border;
3. the convex hull of those points, in pixels of a W x H picture (the mask is squashed square like the model input);
4. the hull is cut to four sides by removing, again and again, the side whose removal (its two neighbours extended to
   meet) adds the least area: a corner the mask rounds off or misses comes back where the sides meet;
5. each side is fitted again (total least squares) to the edge points near it, away from the corners, and neighbours
   are intersected.
"""
import numpy as np

MIN_SHARE = 0.02      # the page piece must cover this share of the grid
NEAR = 1.5            # edge points within this many mask pixels of a side belong to it
SPAN = (0.1, 0.9)     # ... and between these shares of its length
MIN_POINTS = 6
MAX_MOVE = 3.0        # a refitted corner may move this many mask pixels from the hull's corner, or the hull's is kept


def biggest_piece(m):
    """Label of the biggest 4-connected True piece (iterative flood fill), as a boolean array, or None."""
    n0, n1 = m.shape
    seen = np.zeros_like(m, dtype=bool)
    best, best_size = None, 0
    for y in range(n0):
        for x in range(n1):
            if m[y, x] and not seen[y, x]:
                stack = [(y, x)]
                seen[y, x] = True
                piece = []
                while stack:
                    cy, cx = stack.pop()
                    piece.append((cy, cx))
                    for ny, nx in ((cy - 1, cx), (cy + 1, cx), (cy, cx - 1), (cy, cx + 1)):
                        if 0 <= ny < n0 and 0 <= nx < n1 and m[ny, nx] and not seen[ny, nx]:
                            seen[ny, nx] = True
                            stack.append((ny, nx))
                if len(piece) > best_size:
                    best, best_size = piece, len(piece)
    if best is None:
        return None
    out = np.zeros_like(m, dtype=bool)
    ys, xs = zip(*best)
    out[list(ys), list(xs)] = True
    return out


def edge_points(L, page):
    """Zero crossings of L between page pixels and their non-page 4-neighbours, in mask pixel units (centres at i + 0.5)."""
    n0, n1 = page.shape
    pts = []
    for y in range(n0):
        for x in range(n1):
            if not page[y, x]:
                continue
            a = L[y, x]
            for dy, dx in ((0, 1), (0, -1), (1, 0), (-1, 0)):
                ny, nx = y + dy, x + dx
                if 0 <= ny < n0 and 0 <= nx < n1:
                    if page[ny, nx]:
                        continue
                    b = L[ny, nx]
                    t = a / (a - b) if a - b > 1e-6 else 0.5
                    t = min(1.0, max(0.0, t))
                    pts.append((x + 0.5 + dx * t, y + 0.5 + dy * t))
                else:  # the grid's border
                    pts.append((x + 0.5 + dx * 0.5, y + 0.5 + dy * 0.5))
    return np.array(pts, np.float64)


def hull(P):
    """Andrew's monotone chain; counter-clockwise in a y-up sense = clockwise on screen? Returned in the order built."""
    P = sorted(set(map(tuple, P)))
    if len(P) < 3:
        return np.array(P)
    cross = lambda o, a, b: (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    lower, upper = [], []
    for p in P:
        while len(lower) >= 2 and cross(lower[-2], lower[-1], p) <= 0:
            lower.pop()
        lower.append(p)
    for p in reversed(P):
        while len(upper) >= 2 and cross(upper[-2], upper[-1], p) <= 0:
            upper.pop()
        upper.append(p)
    return np.array(lower[:-1] + upper[:-1], np.float64)


def meet(p0, p1, q0, q1):
    """Where line p0p1 meets line q0q1, or None when they are (nearly) parallel."""
    d1, d2 = p1 - p0, q1 - q0
    den = d1[0] * d2[1] - d1[1] * d2[0]
    if abs(den) < 1e-12:
        return None
    t = ((q0[0] - p0[0]) * d2[1] - (q0[1] - p0[1]) * d2[0]) / den
    return p0 + t * d1


def tri_area(a, b, c):
    return abs((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])) / 2


def to_four(H):
    """Cuts a convex polygon (vertices in order) to four sides by removing the side that adds the least area each time."""
    V = [np.array(v) for v in H]
    while len(V) > 4:
        n = len(V)
        best, best_cost, best_pt = None, None, None
        for i in range(n):  # remove side V[i] -> V[i+1]: extend side V[i-1]V[i] and side V[i+1]V[i+2]
            a, b, c, d = V[(i - 1) % n], V[i], V[(i + 1) % n], V[(i + 2) % n]
            p = meet(a, b, c, d)
            if p is None:
                continue
            # the new corner must lie beyond the removed side (outside the polygon), on the far side from the others
            if np.dot(p - b, b - a) <= 0 or np.dot(p - c, c - d) <= 0:
                continue
            cost = tri_area(b, p, c)
            if best_cost is None or cost < best_cost:
                best, best_cost, best_pt = i, cost, p
        if best is None:
            return None
        i = best
        n = len(V)
        nxt = (i + 1) % n
        V[i] = best_pt
        del V[nxt]
    return np.array(V)


def fit_line(P):
    c = P.mean(0)
    u, s, vt = np.linalg.svd(P - c)
    d = vt[0]
    return c, c + d


def order(Q):
    c = Q.mean(0)
    ang = np.arctan2(Q[:, 1] - c[1], Q[:, 0] - c[0])
    Q = Q[np.argsort(ang)]
    s = int(np.argmin(Q[:, 0] + Q[:, 1]))
    return np.roll(Q, -s, axis=0)


def quad(L, W, H, refit=True):
    """L: n x n logits; returns 4x2 fractions of the W x H picture or None."""
    n = L.shape[0]
    m = L > 0
    if m.sum() < MIN_SHARE * n * n:
        return None
    page = biggest_piece(m)
    if page is None or page.sum() < MIN_SHARE * n * n:
        return None
    E = edge_points(L, page)
    if len(E) < 8:
        return None
    sx, sy = W / n, H / n
    S = E * [sx, sy]
    Hh = hull(S)
    if len(Hh) < 4:
        return None
    Q = to_four(Hh)
    if Q is None:
        return None
    Q = order(Q)
    if refit:
        near = NEAR * max(sx, sy)
        lines = []
        for i in range(4):
            a, b = Q[i], Q[(i + 1) % 4]
            d = b - a
            Ln = np.linalg.norm(d)
            u = d / Ln
            nrm = np.array([-u[1], u[0]])
            t = (S - a) @ u / Ln
            dist = np.abs((S - a) @ nrm)
            sel = S[(dist <= near) & (t >= SPAN[0]) & (t <= SPAN[1])]
            lines.append(fit_line(sel) if len(sel) >= MIN_POINTS else (a, b))
        R = []
        for i in range(4):
            p = meet(*lines[(i - 1) % 4], *lines[i])
            R.append(p if p is not None and np.linalg.norm(p - Q[i]) <= MAX_MOVE * max(sx, sy) else Q[i])
        Q = np.array(R)
    return Q / [W, H]


# ---------------------------------------------------------------- S4 option B: the quad that best covers the mask
TAU = 0.5          # softness of the quad's edge, in grid cells
STEPS = (2.0, 1.0, 0.5, 0.25)
ROUNDS = 3


def soft_quad(Q, n, tau=TAU):
    """Soft coverage [n x n] of quad Q (grid units, either winding): product of edge sigmoids at cell centres."""
    xs = np.arange(n) + 0.5
    gx, gy = np.meshgrid(xs, xs)
    a2 = 0.0
    for i in range(4):
        a, b = Q[i], Q[(i + 1) % 4]
        a2 += a[0] * b[1] - a[1] * b[0]
    sgn = 1.0 if a2 >= 0 else -1.0
    out = np.ones((n, n))
    for i in range(4):
        a, b = Q[i], Q[(i + 1) % 4]
        d = b - a
        L = np.hypot(d[0], d[1]) + 1e-9
        sd = sgn * (d[0] * (gy - a[1]) - d[1] * (gx - a[0])) / L   # > 0 inside
        out *= 1 / (1 + np.exp(-sd / tau))
    return out


def dice(P, Q):
    return 2 * (P * Q).sum() / (P.sum() + Q.sum() + 1e-9)


def best_cover(P, Q0):
    """Coordinate search on the 8 corner coordinates (grid units) for the largest soft Dice with P."""
    Q = Q0.copy()
    best = dice(P, soft_quad(Q, P.shape[0]))
    for step in STEPS:
        for _ in range(ROUNDS):
            moved = False
            for i in range(4):
                for k in range(2):
                    for s in (step, -step):
                        T = Q.copy()
                        T[i, k] += s
                        v = dice(P, soft_quad(T, P.shape[0]))
                        if v > best + 1e-6:
                            best, Q, moved = v, T, True
                            break
            if not moved:
                break
    return Q, best


def quad_cover(L, W, H, head=None):
    """Option B: start from the hull quad (and the corner head's quad, if given, in fractions), keep the better cover, refine it."""
    n = L.shape[0]
    P = 1 / (1 + np.exp(-L))
    starts = []
    q = quad(L, n, n, refit=False)
    if q is not None:
        starts.append(q * n)
    if head is not None:
        starts.append(np.asarray(head, np.float64) * n)
    if not starts:
        return None
    scored = [(dice(P, soft_quad(Q, n)), Q) for Q in starts]
    Q = max(scored, key=lambda t: t[0])[1]
    Q, _ = best_cover(P, Q)
    return order(Q / n)
