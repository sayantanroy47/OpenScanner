"""The commonest miss is not a wrong object: it is the right page with one corner flown off, so two sides are right and two are not.
Sides that show an edge are kept. From the ends of what is kept, rays are swept (a fan), and each ray is scored by how far along it
the picture steps with one polarity, the way a page's edge does. Where the two best rays meet, or where their edges stop, is the
corner. Uses the grey still at 640 only.
python fan.py v3 : adds candidates with source 'fan' to a separate cache."""
import sys, os, time, pickle
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from s3lib import *
import cands as C, evidence as E

STEP_GREY = 8.0
OFF = 3.0
HIT_SPACING = 4.0
WEAK = 0.6
TURN = 40.0
TURN_STEP = 0.75


def side_support(g, P):
    """Signed support of each side: the larger share of stations stepping one way or the other, reading 3 px each side of the line."""
    h, w = g.shape
    c = P.mean(0)
    out = []
    t = 0.06 + 0.88 * (np.arange(32) + 0.5) / 32
    for i in range(4):
        a, b = P[i], P[(i + 1) % 4]
        d = b - a; L = np.linalg.norm(d)
        if L < 10:
            out.append(0.0); continue
        n = np.array([-d[1], d[0]]) / L
        if np.dot(c - (a + b) / 2, n) < 0:
            n = -n
        base = a[None] + t[:, None] * d
        best = np.zeros(32)
        for s in (-2.0, 0.0, 2.0):   # a pixel or two of play: a side need not be exact to be recognised
            vi = cv2.remap(g, (base[:, 0] + (s + OFF) * n[0]).astype(np.float32)[None], (base[:, 1] + (s + OFF) * n[1]).astype(np.float32)[None], cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE).ravel()
            vo = cv2.remap(g, (base[:, 0] + (s - OFF) * n[0]).astype(np.float32)[None], (base[:, 1] + (s - OFF) * n[1]).astype(np.float32)[None], cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE).ravel()
            dv = vi - vo
            best = np.where(np.abs(dv) > np.abs(best), dv, best)
        ins = (base[:, 0] > 2) & (base[:, 0] < w - 3) & (base[:, 1] > 2) & (base[:, 1] < h - 3)
        out.append(float(max(((best >= STEP_GREY) & ins).mean(), ((best <= -STEP_GREY) & ins).mean())))
    return out


def fan(g, B, angle0, maxlen, seen_turn=TURN):
    """Rays from B. Returns [(score px, angle, end distance)] best first, thinned to distinct directions."""
    h, w = g.shape
    th = np.radians(angle0 + np.arange(-seen_turn, seen_turn + 1e-3, TURN_STEP))   # R angles
    ds = np.arange(HIT_SPACING, maxlen, HIT_SPACING)                                # S stations
    if len(ds) < 8:
        return []
    ux, uy = np.cos(th)[:, None], np.sin(th)[:, None]
    bx = B[0] + ux * ds; by = B[1] + uy * ds
    vi = cv2.remap(g, (bx - uy * OFF).astype(np.float32), (by + ux * OFF).astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
    vo = cv2.remap(g, (bx + uy * OFF).astype(np.float32), (by - ux * OFF).astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
    dv = vi - vo
    inside = (bx > 2) & (bx < w - 3) & (by > 2) & (by < h - 3)
    res = []
    for sign in (1.0, -1.0):
        hit = ((dv * sign) >= STEP_GREY) & inside
        # prefix score: +1 for a hit, -1 for a miss; the best prefix is how far the edge runs from the corner
        walk = np.cumsum(np.where(hit, 1.0, -1.0), axis=1)
        end = walk.argmax(1)
        top = walk[np.arange(len(th)), end]
        for k in np.argsort(-top)[:8]:
            if top[k] >= 6:
                res.append((float(top[k]) * HIT_SPACING, float(np.degrees(th[k])), float(ds[end[k]])))
    res.sort(key=lambda r: -r[0])
    out = []
    for r in res:
        if all(abs(r[1] - q[1]) > 2.0 for q in out):
            out.append(r)
        if len(out) == 3:
            break
    return out


def ang(a, b):
    return float(np.degrees(np.arctan2(b[1] - a[1], b[0] - a[0])))


def line_from(p, deg):
    n = np.array([-np.sin(np.radians(deg)), np.cos(np.radians(deg))])
    return (n[0], n[1], float(n @ p))


def offers(g, P, W, H, keep=4):
    """Outlines that keep what the picture supports and look again for the rest. P: outline in pixels of g."""
    sup = side_support(g, P)
    strong = [s >= WEAK for s in sup]
    n = sum(strong)
    out = []
    diag = max(W, H) * 1.3
    if n == 4 or n == 0:
        return [], sup
    # one corner off: two adjacent sides strong
    for i in range(4):
        s0, s1 = i, (i + 1) % 4    # sides P[i]P[i+1] and P[i+1]P[i+2] are strong, corner P[i+3] is the one off
        if strong[s0] and strong[s1] and not strong[(i + 2) % 4] and not strong[(i + 3) % 4]:
            B, D = P[(i + 2) % 4], P[i]
            Cc = P[(i + 3) % 4]
            fb = fan(g, B, ang(B, Cc), diag); fd = fan(g, D, ang(D, Cc), diag)
            for rb in fb:
                for rd in fd:
                    x = C.meet(line_from(B, rb[1]), line_from(D, rd[1]))
                    if x is None:
                        continue
                    Q = P.copy(); Q[(i + 3) % 4] = x
                    out.append(Q)
    # one side strong: the two corners of the far side are off; each ray's edge stops at the corner
    if n == 1:
        i = strong.index(True)
        A, B = P[i], P[(i + 1) % 4]       # strong side A-B; then C = P[i+2], D = P[i+3]
        Cc, Dd = P[(i + 2) % 4], P[(i + 3) % 4]
        fb = fan(g, B, ang(B, Cc), diag); fa = fan(g, A, ang(A, Dd), diag)
        for rb in fb:
            for ra in fa:
                Q = P.copy()
                Q[(i + 2) % 4] = B + rb[2] * np.array([np.cos(np.radians(rb[1])), np.sin(np.radians(rb[1]))])
                Q[(i + 3) % 4] = A + ra[2] * np.array([np.cos(np.radians(ra[1])), np.sin(np.radians(ra[1]))])
                out.append(Q)
    # two opposite sides strong, or a side strong beside others: the weak side alone is off along the strong ones (a corner slid)
    if n == 2 and strong[0] == strong[2]:
        i = strong.index(False)           # weak sides i and i+2; slide each along the strong sides next to it by the edge's own stop
        for k in (i, (i + 2) % 4):
            A, B = P[k], P[(k + 1) % 4]    # weak side A-B, strong sides end at A and at B
            Z, Y = P[(k - 1) % 4], P[(k + 2) % 4]
            ra = fan(g, Z, ang(Z, A), diag, seen_turn=4.0); rb = fan(g, Y, ang(Y, B), diag, seen_turn=4.0)
            for r1 in ra:
                for r2 in rb:
                    Q = P.copy()
                    Q[k] = Z + r1[2] * np.array([np.cos(np.radians(r1[1])), np.sin(np.radians(r1[1]))])
                    Q[(k + 1) % 4] = Y + r2[2] * np.array([np.cos(np.radians(r2[1])), np.sin(np.radians(r2[1]))])
                    out.append(Q)
    if n == 3:
        k = strong.index(False)           # one weak side between two strong ones: its ends slide along them
        A, B = P[k], P[(k + 1) % 4]
        Z, Y = P[(k - 1) % 4], P[(k + 2) % 4]
        ra = fan(g, Z, ang(Z, A), diag, seen_turn=4.0); rb = fan(g, Y, ang(Y, B), diag, seen_turn=4.0)
        for r1 in ra:
            for r2 in rb:
                Q = P.copy()
                Q[k] = Z + r1[2] * np.array([np.cos(np.radians(r1[1])), np.sin(np.radians(r1[1]))])
                Q[(k + 1) % 4] = Y + r2[2] * np.array([np.cos(np.radians(r2[1])), np.sin(np.radians(r2[1]))])
                out.append(Q)
    good = []
    for Q in out:
        if not C.plausible(Q, W, H) or np.max(np.linalg.norm(Q - P, axis=1)) < 0.015 * max(W, H):
            continue
        s = side_support(g, Q)
        if min(s) >= 0.5:
            good.append((sum(s) + min(s), Q))
    good.sort(key=lambda r: -r[0])
    pick = []
    for _, Q in good:
        if all(np.max(np.linalg.norm(Q - R, axis=1)) > 0.02 * max(W, H) for R in pick):
            pick.append(Q)
        if len(pick) == keep:
            break
    return pick, sup


def main():
    model = sys.argv[1]
    res = pickle.load(open(os.path.join(CACHE, f"cands_{model}.pkl"), "rb"))
    det = Det(model)
    S = {s["id"]: s for s in s1lib.samples()}
    add = {}
    t0 = time.time()
    T = []
    for n, (i, r) in enumerate(res.items()):
        if not r["ok"]:
            continue
        s = S[i]
        st, fw, fh = s1lib.still(s)
        small = s1lib.shrink(st, 640)
        H, W = small.shape
        g = cv2.GaussianBlur(small.astype(np.float32), (0, 0), 1.2)
        P = r["cur"]["q"] * [W, H]
        t1 = time.perf_counter()
        pick, sup = offers(g, P, W, H)
        T.append(time.perf_counter() - t1)
        bgr = None
        rows = []
        for Q in pick:
            q = np.clip(Q / [W, H], 0, 1)
            q2, _ = cnnref.refine_k(small, q)
            pl = q2 if s1lib.convex(q2) else q
            H2, W2 = st.shape
            PP = pl * [W2, H2]
            qd = (np.linalg.norm(PP[2] - PP[0]) + np.linalg.norm(PP[3] - PP[1])) / 2
            b = min(0.03, 0.05 * qd / np.hypot(W2, H2))
            ft = quadrefiner.run("dist_pen=0.5,profile=1,polarity=region,cands=5,band=%g" % b, st, pl.astype(np.float32).copy()).astype(np.float64)
            if not C.convex(ft * [W, H]):
                continue
            if bgr is None:
                bgr = colour640(s)
                if bgr.shape[:2] != small.shape:
                    bgr = cv2.resize(bgr, (W, H), interpolation=cv2.INTER_AREA)
                picC = E.Pic(bgr); picL = E.Pic(small)
            fC = E.features(picC, ft * [W, H]); fL = E.features(picL, ft * [W, H])
            if fC is None or fL is None:
                continue
            rows.append(dict(src=["fan"], q0=q, q=ft, fC=fC, fL=fL, m=score_row(ft, s, fw, fh), s=side_support(g, ft * [W, H])))
        add[i] = dict(sup=sup, rows=rows, cursup=side_support(g, P))
        if n % 200 == 0:
            print(n, round(time.time() - t0), flush=True)
    pickle.dump(add, open(os.path.join(CACHE, f"fan_{model}.pkl"), "wb"))
    print("fan ms p50/p90", np.percentile(T, 50) * 1000, np.percentile(T, 90) * 1000)
    tr = [i for i in add if not res[i]["held"] and res[i]["set"] == "m"]
    wrong = [i for i in tr if res[i]["cur"]["m"]["corner"] > 8]
    print("train m wrong", len(wrong), "pages with a fan offer", sum(bool(add[i]["rows"]) for i in wrong), "offer within 8 %", sum(any(c["m"]["corner"] <= 8 for c in add[i]["rows"]) for i in wrong))
    good = [i for i in tr if res[i]["cur"]["m"]["corner"] <= 5]
    print("train m good", len(good), "pages with a fan offer", sum(bool(add[i]["rows"]) for i in good))


if __name__ == "__main__":
    main()
