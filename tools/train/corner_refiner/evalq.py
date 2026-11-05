"""End-to-end straightness of a corner variant, on Mendeley (m) and SmartDoc (s).

python evalq.py VARIANT [VARIANT ...] [--sets ms] [--holdout] [--save name]
VARIANT: det | qr | rr[:k=v,...] | qr+rr[:k=v,...] | rrfull[:...] (refine at full resolution) | qr+rrfull[:...]
Pages the detector does not find (presence < 0.35 or implausible) are counted as no-page and left out of the numbers.
"""
import os, sys, time, json
from multiprocessing import Pool
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib, rectref

BASE = None
TRUTH = None


def load_base():
    z = np.load(os.path.join(s1lib.CACHE, "base.npz"))
    return {i: dict(det=z["det"][k], pres=z["pres"][k], usable=bool(z["usable"][k]), qr=z["qr"][k], fw=int(z["fw"][k]),
                    fh=int(z["fh"][k]), t_qr=float(z["t_qr"][k])) for k, i in enumerate(z["ids"])}


def truth_aspect(s, b):
    t = TRUTH.get(s["id"]) if TRUTH else None
    if t is not None:
        return t
    return None


def parse(v):
    name, _, args = v.partition(":")
    kw = {}
    for part in filter(None, args.split(",")):
        k, val = part.split("=")
        try:
            kw[k] = float(val)
        except ValueError:
            kw[k] = val
    return name, kw


def run_variant(v, s, b, cache):
    name, kw = parse(v)
    parts = name.split("+")
    q = b["det"]
    info = {}
    for part in parts:
        if part == "det":
            q = b["det"]
        elif part == "qr":
            if part is parts[0]:
                q = b["qr"]
            else:
                import quadrefiner
                extra = "".join(f",{k[1:]}={kw[k]}" for k in ("qband", "qdist_pen", "qmin_support") if k in kw)
                q = quadrefiner.run("dist_pen=0.5,profile=1,polarity=region,cands=5" + extra, s1lib.still(s)[0],
                                    q.astype(np.float32).copy()).astype(np.float64)
        elif part == "rr":
            img = s1lib.still(s)[0]
            q, info = rectref.refine(img, q, **kw)
        elif part == "cnn":
            import cnnref
            img = s1lib.shrink(s1lib.still(s)[0], 640)
            q2, peaks = cnnref.refine(img, q, min_peak=kw.get("min_peak", 0.0))
            info = {"peaks": peaks.tolist()}
            if s1lib.convex(q2):
                q = q2
        elif part == "redet":   # detect again on a crop around the first outline, grown by `grow` of its size
            st = s1lib.still(s)[0]
            H, W = st.shape
            P = q * [W, H]
            x0, y0 = P.min(0); x1, y1 = P.max(0)
            g = kw.get("grow", 0.25)
            bw, bh = x1 - x0, y1 - y0
            x0 = int(max(0, x0 - g * bw)); y0 = int(max(0, y0 - g * bh))
            x1 = int(min(W, x1 + g * bw)); y1 = int(min(H, y1 + g * bh))
            if x1 - x0 > 32 and y1 - y0 > 32:
                global _DET
                if "_DET" not in globals():
                    _DET = s1lib.Detector()
                q2, p2, ok2 = _DET(st[y0:y1, x0:x1])
                if ok2:
                    q = (q2 * [x1 - x0, y1 - y0] + [x0, y0]) / [W, H]
        elif part == "cnnk":   # the Kotlin-exact patch reader
            import cnnref
            q2, peaks = cnnref.refine_k(s1lib.shrink(s1lib.still(s)[0], 640), q)
            if s1lib.convex(q2):
                q = q2
        elif part == "cnnqr":   # the CNN, then QuadRefiner with a band set by how sure the CNN is of all four corners
            import cnnref, quadrefiner
            st = s1lib.still(s)[0]
            q2, peaks = cnnref.refine(s1lib.shrink(st, 640), q)
            if s1lib.convex(q2):
                q = q2
            sure = float(np.min(peaks)) >= kw.get("thr", 0.1)
            band = kw.get("narrow", 0.02) if sure else kw.get("wide", 0.06)
            q = quadrefiner.run(f"dist_pen=0.5,profile=1,polarity=region,cands=5,band={band}", st,
                                q.astype(np.float32).copy()).astype(np.float64)
            info = {"peaks": peaks.tolist(), "sure": sure}
        elif part == "rrfull":
            if "full" not in cache:
                cache["full"] = s1lib.full_grey(s)
            img = cache["full"]
            q, info = rectref.refine(img, q, **kw)
        elif part == "rr2":   # 1280 first pass, full-resolution later passes
            img = s1lib.still(s)[0]
            q, info = rectref.refine(img, q, **dict(kw, iters=1))
            if "full" not in cache:
                cache["full"] = s1lib.full_grey(s)
            q, info = rectref.refine(cache["full"], q, **dict(kw, band0=kw.get("band1", rectref.DEFAULTS["band1"])))
        else:
            raise ValueError(part)
    return q, info


VARIANTS = []


def work(s):
    b = BASE[s["id"]]
    out = {"id": s["id"], "set": s["set"], "usable": b["usable"]}
    if not b["usable"]:
        return out
    cache = {}
    for v in VARIANTS:
        t0 = time.perf_counter()
        q, info = run_variant(v, s, b, cache)
        dt = time.perf_counter() - t0
        asp = s1lib.app_aspect(q, b["fw"], b["fh"], float(os.environ.get("ASPECT_CLAMP", "1.08")))
        m = s1lib.metrics(q, s["gt"], b["fw"], b["fh"], asp, truth_aspect(s, b))
        m["time"] = dt
        m["q"] = q.tolist()
        out[v] = m
    return out


def init(variants, truth):
    global BASE, VARIANTS, TRUTH
    BASE = load_base()
    VARIANTS = variants
    TRUTH = truth


def main():
    args = sys.argv[1:]
    sets = "ms"
    if "--sets" in args:
        sets = args[args.index("--sets") + 1]
    save = None
    if "--save" in args:
        save = args[args.index("--save") + 1]
    vals = {args[i + 1] for i, a in enumerate(args) if a in ("--sets", "--save", "--limit") and i + 1 < len(args)}
    variants = [a for a in args if not a.startswith("--") and a not in vals]
    data = [s for s in s1lib.samples() if s["set"] in sets]
    if "--holdout" in args:
        data = [s for s in data if s1lib.holdout(s)]
    if "--limit" in args:
        n = int(args[args.index("--limit") + 1])
        data = data[::max(1, len(data) // n)]
    truth = json.load(open(os.path.join(s1lib.CACHE, "truth_aspect.json"))) if os.path.exists(os.path.join(s1lib.CACHE, "truth_aspect.json")) else {}
    with Pool(7, initializer=init, initargs=(variants, truth)) as pool:
        res = pool.map(work, data, chunksize=4)
    summary = {}
    for st in sets:
        rs = [r for r in res if r["set"] == st]
        nop = sum(1 for r in rs if not r["usable"])
        print(f"== set {st}: {len(rs)} photos, no page {nop} ({nop / max(1, len(rs)) * 100:.1f} %)")
        for v in variants:
            rows = [r[v] for r in rs if v in r]
            summary[f"{st}:{v}"] = s1lib.summarize(v[:30], rows)
            summary[f"{st}:{v}"]["no_page"] = nop
            t = np.array([r["time"] for r in rows]) * 1000
            print(f"{'':>30}   time ms p50 {np.median(t):.1f} p90 {np.percentile(t, 90):.1f}")
    if save:
        with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "results", save + ".json"), "w") as f:
            json.dump({"summary": summary, "rows": res}, f)


if __name__ == "__main__":
    main()
