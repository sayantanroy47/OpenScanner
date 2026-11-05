"""The chain as Kotlin runs it after S3, run fresh on photographs from nothing but the chain cache's first outline.
python s3chain.py v3|s2 [held|all]   Weights come from sel_final.json (final_fit.py), fitted on the training split only.
detector -> re-detect -> corner CNN -> narrow fit (band tied to the outline's size) -> if a side shows no edge: offers (fan, model
views), best three by side support, each through CNN and fit, switch on evidence over a margin."""
import sys, os, time, pickle, json
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from s3lib import *
import cands as C, evidence as E, fan as F

K = 0.05
IDX = [0, 1, 8, 9, 10, 11]   # sup, supmin, axis, foc, logarea, border
N_OFFERS = 3


def fit(st, placed):
    H, W = st.shape
    P = placed * [W, H]
    qd = (np.linalg.norm(P[2] - P[0]) + np.linalg.norm(P[3] - P[1])) / 2
    b = min(0.03, K * qd / np.hypot(W, H))
    return quadrefiner.run("dist_pen=0.5,profile=1,polarity=region,cands=5,band=%g" % b, st, placed.astype(np.float32).copy()).astype(np.float64)


def refine(st, small, q):
    q2, _ = cnnref.refine_k(small, q)
    pl = q2 if s1lib.convex(q2) else q
    return fit(st, pl)


def views(det, st):
    out = []
    SH, SW = st.shape
    for fx, fy in ((0, 0), (0.3, 0), (0, 0.3), (0.3, 0.3), (0.15, 0.15)):
        x0, y0 = int(fx * SW), int(fy * SH)
        crop = st[y0:y0 + int(.7 * SH), x0:x0 + int(.7 * SW)]
        q, p, ok = det(crop)
        if ok:
            out.append((q * [crop.shape[1], crop.shape[0]] + [x0, y0]) / [SW, SH])
    return out


def rescue(det, st, small, cur, w, sd, margin, bgr=None):
    H, W = small.shape
    g = cv2.GaussianBlur(small.astype(np.float32), (0, 0), 1.2)
    P = cur * [W, H]
    if min(F.side_support(g, P)) >= F.WEAK:
        return cur, False, 0.0
    t0 = time.perf_counter()
    fanq, _ = F.offers(g, P, W, H)
    offers = [Q for Q in fanq]
    for q in views(det, st):
        Q = np.clip(q, 0, 1) * [W, H]
        if all(np.max(np.linalg.norm(Q - R, axis=1)) >= 0.012 * W for R in offers):
            offers.append(Q)
    def coarse(Q):
        s = F.side_support(g, Q)
        return sum(s) + min(s)
    offers.sort(key=lambda Q: -coarse(Q))
    pic = E.Pic(small if bgr is None else bgr)
    fc = np.array(E.features(pic, P))[IDX] / sd
    best, bs = None, margin
    for Q in offers[:N_OFFERS]:
        ft = refine(st, small, np.clip(Q / [W, H], 0, 1))
        if not C.convex(ft * [W, H]) or np.max(np.linalg.norm(ft - cur, axis=1)) < 0.015:
            continue
        f = E.features(pic, ft * [W, H])
        if f is None:
            continue
        s = float(w @ (np.array(f)[IDX] / sd - fc))
        if s > bs:
            best, bs = ft, s
    return (cur if best is None else best), best is not None, time.perf_counter() - t0


def main():
    model = sys.argv[1]
    which = sys.argv[2] if len(sys.argv) > 2 else "held"
    COL = "colour" in sys.argv
    sel = json.load(open(os.path.join(HERE, "sel_final_c.json" if COL else "sel_final.json")))
    w, sd, margin = np.array(sel["w"]), np.array(sel["sd"]), sel["margin"]
    det = Det(model)
    chain = pickle.load(open(os.path.join(CACHE, f"chain_{model}.pkl"), "rb"))
    data = [s for s in s1lib.samples() if s1lib.holdout(s) or which == "all"]
    rows = {}
    T = []
    for n, s in enumerate(data):
        r = chain[s["id"]]
        if not r["ok"]:
            rows[s["id"]] = dict(set=s["set"], ship=None, band=None, new=None, sw=False)
            continue
        st, fw, fh = s1lib.still(s)
        small = s1lib.shrink(st, 640)
        f5 = fit(st, r["placed"])
        bgr = None
        if COL:
            bgr = colour640(s)
            if bgr.shape[:2] != small.shape:
                bgr = cv2.resize(bgr, (small.shape[1], small.shape[0]), interpolation=cv2.INTER_AREA)
        new, sw, t = rescue(det, st, small, f5, w, sd, margin, bgr)
        if t:
            T.append(t)
        rows[s["id"]] = dict(set=s["set"], ship=r["m"], band=score_row(f5, s, fw, fh), new=score_row(new, s, fw, fh), sw=sw, q=new)
        if n % 100 == 0:
            print(n, flush=True)
    pickle.dump(rows, open(os.path.join(CACHE, f"final_{model}{'_c' if COL else ''}.pkl"), "wb"))
    for st in "ms":
        R = [r for r in rows.values() if r["set"] == st]
        for k in ("ship", "band", "new"):
            print(model, fmt(stats([r[k] for r in R], st + " " + k)))
        print("  switched", sum(r["sw"] for r in R))
        a = [r["ship"] for r in R]; b = [r["new"] for r in R]
        for key, th in (("tilt", 2), ("tilt", 4), ("corner", 8)):
            print(f"   new vs shipped {key}>{th}:", np.round(paired(a, b, key, th), 2).tolist())
        a = [r["band"] for r in R]
        for key, th in (("tilt", 2), ("tilt", 4), ("corner", 8)):
            print(f"   new vs band    {key}>{th}:", np.round(paired(a, b, key, th), 2).tolist())
    if T:
        print("rescue seconds p50/p90 on doubtful stills", np.percentile(T, [50, 90]).round(3).tolist(), "doubtful", len(T), "of", len(rows))


if __name__ == "__main__":
    main()
