"""S8 scorer: end-to-end numbers on the outlines the app's own Kotlin chain wrote (StillChainHarness JSON lines).

python -I s8score.py <harness.jsonl> [--gt heldout_gt.json] [--json out.json] [--rows rows.json]

Per page, with the warp's aspect computed exactly as PerspectiveGeometry.estimateAspect (import: no focal; camera: the camera's
focal recorded at the shutter):
  corner    max corner error, % of the page diagonal (labels matched up to a cyclic shift)
  tilt      worst side of the labelled page in the straightened output, degrees
  keystone  difference between opposite sides of the labelled page in the output, %
  aspect    error of the output's width/height against the true page shape, %
  bg / cut  background kept / content cut, % of the page's area, measured in the true page's own frame
  wrong     tilt > 2 degrees or corner > 2 % of the diagonal, or no outline at all
"""
import json, os, sys
import numpy as np
import cv2
from shapely.geometry import Polygon, box

PRIOR, FMIN, FMAX, CLAMP = 0.8, 0.6, 1.4, 1.25


def estimate_aspect(q, w, h, focal_px=None):
    """PerspectiveGeometry.estimateAspect, line for line. q: 4x2 fractions TL, TR, BR, BL."""
    cx, cy = w / 2.0, h / 2.0
    m1 = np.array([q[0, 0] * w - cx, q[0, 1] * h - cy, 1.0])
    m2 = np.array([q[1, 0] * w - cx, q[1, 1] * h - cy, 1.0])
    m3 = np.array([q[3, 0] * w - cx, q[3, 1] * h - cy, 1.0])
    m4 = np.array([q[2, 0] * w - cx, q[2, 1] * h - cy, 1.0])
    d = lambda a, b: np.hypot(a[0] - b[0], a[1] - b[1])
    hh = (d(m1, m3) + d(m2, m4)) / 2
    simple = 1.0 if hh <= 0 else ((d(m1, m2) + d(m3, m4)) / 2) / hh
    k2d = np.dot(np.cross(m2, m4), m3)
    k3d = np.dot(np.cross(m3, m4), m2)
    if abs(k2d) < 1e-9 or abs(k3d) < 1e-9:
        return simple
    k2 = np.dot(np.cross(m1, m4), m3) / k2d
    k3 = np.dot(np.cross(m1, m4), m2) / k3d
    n2 = k2 * m2 - m1
    n3 = k3 * m3 - m1
    den = n2[2] * n3[2]
    if focal_px is not None and focal_px > 0:
        f = focal_px
    else:
        f2 = np.nan if abs(den) < 1e-9 else -(n2[0] * n3[0] + n2[1] * n3[1]) / den
        long_edge = max(w, h)
        if np.isnan(f2) or f2 <= 0:
            f = PRIOR * long_edge
        else:
            f = np.sqrt(f2)
            if f < FMIN * long_edge or f > FMAX * long_edge:
                f = PRIOR * long_edge
    ws = (n2[0] / f) ** 2 + (n2[1] / f) ** 2 + n2[2] ** 2
    hs = (n3[0] / f) ** 2 + (n3[1] / f) ** 2 + n3[2] ** 2
    if hs <= 0:
        return simple
    a = np.sqrt(ws / hs)
    if np.isnan(a):
        return simple
    return float(np.clip(a, simple / CLAMP, simple * CLAMP))


def H(src, dst):
    return cv2.getPerspectiveTransform(np.float32(src), np.float32(dst)).astype(np.float64)


def apply(Hm, P):
    X = np.c_[P, np.ones(len(P))] @ Hm.T
    return X[:, :2] / X[:, 2:3]


def page_metrics(q, gt, w, h, aspect, true_aspect=None):
    Q = q * [w, h]
    G = gt * [w, h]
    shift = min(range(4), key=lambda k: np.linalg.norm(np.roll(G, -k, axis=0) - Q, axis=1).sum())
    G = np.roll(G, -shift, axis=0)
    if true_aspect and shift % 2:
        true_aspect = 1 / true_aspect
    diag = (np.linalg.norm(G[2] - G[0]) + np.linalg.norm(G[3] - G[1])) / 2
    corner = np.max(np.linalg.norm(Q - G, axis=1)) / diag * 100
    ow = (np.linalg.norm(Q[1] - Q[0]) + np.linalg.norm(Q[2] - Q[3])) / 2
    oh = ow / aspect
    g = apply(H(Q, [[0, 0], [ow, 0], [ow, oh], [0, oh]]), G)
    tilts = []
    for a, b, horiz in [(0, 1, True), (3, 2, True), (0, 3, False), (1, 2, False)]:
        dd = g[b] - g[a]
        tilts.append(abs(np.degrees(np.arctan2(dd[1], dd[0]) if horiz else np.arctan2(-dd[0], dd[1]))))
    L = lambda i, j: np.linalg.norm(g[j] - g[i])
    top, bot, lef, rig = L(0, 1), L(3, 2), L(0, 3), L(1, 2)
    keystone = max(abs(top - bot) / ((top + bot) / 2), abs(lef - rig) / ((lef + rig) / 2)) * 100
    r = dict(corner=float(corner), tilt=float(max(tilts)), keystone=float(keystone))
    # Background kept and content cut, in the true page's frame (unit height, true width): the outline mapped there.
    A = true_aspect if true_aspect else (np.linalg.norm(G[1] - G[0]) + np.linalg.norm(G[2] - G[3])) / max(
        1e-9, np.linalg.norm(G[3] - G[0]) + np.linalg.norm(G[2] - G[1]))
    try:
        qp = apply(H(G, [[0, 0], [A, 0], [A, 1], [0, 1]]), Q)
        P = Polygon(qp)
        page = box(0, 0, A, 1)
        if P.is_valid and P.area > 0:
            r["bg"] = float(P.difference(page).area / page.area * 100)
            r["cut"] = float(page.difference(P).area / page.area * 100)
    except Exception:
        pass
    if true_aspect:
        r["aspect"] = float(abs(aspect / true_aspect - 1) * 100)
    r["wrong"] = bool(r["tilt"] > 2 or r["corner"] > 2)
    return r


def score(rows, gtall, focal_mode="none"):
    gt, foc = gtall["rows"], gtall["focal"]
    out = {}
    for r in rows:
        k = r["id"]
        if k not in gt:
            continue
        g = gt[k]
        w, h = r.get("w"), r.get("h")
        if w is None:
            w, h = (720, 1280)  # filled by the caller from the still when absent
        if not r.get("usable"):
            out[k] = dict(set=g["set"], none=True, wrong=True, doubtful=True)
            continue
        q = np.array(r["final"], np.float64).reshape(4, 2)
        fpx = None
        if focal_mode == "camera":
            share = foc.get(f"{g['set']}:{max(r['fw'], r['fh'])}x{min(r['fw'], r['fh'])}") if "fw" in r else None
            fpx = share * max(w, h) if share else None
        a = estimate_aspect(q, w, h, fpx)
        m = page_metrics(q, np.array(g["gt"], np.float64).reshape(4, 2), w, h, a, g.get("aspect"))
        m.update(set=g["set"], doubtful=bool(r.get("doubtful")), none=False)
        out[k] = m
    return out


def summary(rows, label=""):
    lines, res = [], {}
    for st, name in (("m", "Mendeley"), ("s", "SmartDoc")):
        R = [r for r in rows.values() if r["set"] == st]
        if not R:
            continue
        n = len(R)
        F = [r for r in R if not r["none"]]
        wrong = [r for r in R if r["wrong"]]
        flagged = sum(r["doubtful"] for r in wrong)
        good = [r for r in R if not r["wrong"]]
        pct = lambda v, q: float(np.percentile(v, q)) if len(v) else float("nan")
        c = np.array([r["corner"] for r in F]); t = np.array([r["tilt"] for r in F])
        bg = np.array([r.get("bg", 0) for r in F]); cut = np.array([r.get("cut", 0) for r in F])
        asp = np.array([r["aspect"] for r in F if "aspect" in r]); ks = np.array([r["keystone"] for r in F])
        d = dict(n=n, none=n - len(F), wrong=len(wrong) / n * 100, flagged_of_wrong=flagged / max(1, len(wrong)) * 100,
                 flagged_of_good=sum(r["doubtful"] for r in good) / max(1, len(good)) * 100,
                 corner_p50=pct(c, 50), corner_p90=pct(c, 90), corner_gt2=float(np.mean(c > 2) * 100),
                 tilt_p50=pct(t, 50), tilt_p90=pct(t, 90), tilt_gt1=float(np.mean(t > 1) * 100),
                 tilt_gt2=float(np.mean(t > 2) * 100), tilt_gt4=float(np.mean(t > 4) * 100),
                 keystone_p50=pct(ks, 50), keystone_p90=pct(ks, 90), aspect_p50=pct(asp, 50), aspect_p90=pct(asp, 90),
                 bg_p50=pct(bg, 50), bg_p90=pct(bg, 90), bg_gt1=float(np.mean(bg > 1) * 100),
                 cut_p50=pct(cut, 50), cut_p90=pct(cut, 90), cut_gt1=float(np.mean(cut > 1) * 100))
        res[name] = d
        lines.append(f"{label} {name:9s} n={n} none={d['none']} WRONG {d['wrong']:.1f}% flagged {d['flagged_of_wrong']:.0f}% "
                     f"(good flagged {d['flagged_of_good']:.0f}%) | corner p50 {d['corner_p50']:.2f} p90 {d['corner_p90']:.2f} >2% "
                     f"{d['corner_gt2']:.1f} | tilt p50 {d['tilt_p50']:.2f} >1 {d['tilt_gt1']:.1f} >2 {d['tilt_gt2']:.1f} >4 "
                     f"{d['tilt_gt4']:.1f} | aspect p50 {d['aspect_p50']:.2f} p90 {d['aspect_p90']:.2f} | bg>1% {d['bg_gt1']:.1f} "
                     f"cut>1% {d['cut_gt1']:.1f}")
    print("\n".join(lines))
    return res


if __name__ == "__main__":
    path = sys.argv[1]
    gtp = sys.argv[sys.argv.index("--gt") + 1] if "--gt" in sys.argv else "D:/OpenScannerData/r4_S8/sets/heldout_gt.json"
    gtall = json.load(open(gtp))
    rows = [json.loads(l) for l in open(path) if l.strip()]
    sizes = json.load(open(os.path.join(os.path.dirname(gtp), "sizes.json")))
    for r in rows:
        if r["id"] in sizes:
            r["w"], r["h"], r["fw"], r["fh"] = sizes[r["id"]]
    neg = [r for r in rows if r["id"].startswith("n_")]
    if neg:
        fp = sum(r["usable"] for r in neg)
        print(f"no-page photos n={len(neg)} false page {fp / len(neg) * 100:.1f}%")
    res = {}
    for mode in ("none", "camera"):
        sc = score(rows, gtall, mode)
        res[mode] = summary(sc, f"[{mode}]")
        if "--rows" in sys.argv and mode == "none":
            json.dump(sc, open(sys.argv[sys.argv.index("--rows") + 1], "w"))
    if neg:
        res["false_page"] = fp / len(neg) * 100
    t = [r["msAll"] for r in rows if "msAll" in r]
    res["ms_p50"] = float(np.median(t)) if t else None
    if "--json" in sys.argv:
        json.dump(res, open(sys.argv[sys.argv.index("--json") + 1], "w"), indent=1)
