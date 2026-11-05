"""Can the app tell a wrong outline from a right one, so the crop check opens with the editor instead of auto-accepting?
Held-out pages, final S1 chain. Bad = final corner error > 8 % of the page diagonal (a wrong object or a page half missed)
or tilt > 4 deg. Features the app has at no extra cost: detector presence, how far the corner model moved the detector's
corners, how far the narrow edge fit then moved them, how much of the outline's perimeter shows a page edge, whether a
corner sits on the picture border, and the outline's share of the frame."""
import os, sys, json
import numpy as np
import cv2
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib, cnnref

V = "redet+cnnk+qr:qband=0.03,grow=0.15"
_DET = None


def redet(st, q, g=0.15):
    global _DET
    if _DET is None:
        _DET = s1lib.Detector()
    H, W = st.shape
    P = q * [W, H]
    x0, y0 = P.min(0); x1, y1 = P.max(0)
    bw, bh = x1 - x0, y1 - y0
    x0 = int(max(0, x0 - g * bw)); y0 = int(max(0, y0 - g * bh))
    x1 = int(min(W, x1 + g * bw)); y1 = int(min(H, y1 + g * bh))
    if x1 - x0 > 32 and y1 - y0 > 32:
        q2, p2, ok2 = _DET(st[y0:y1, x0:x1])
        if ok2:
            return (q2 * [x1 - x0, y1 - y0] + [x0, y0]) / [W, H]
    return q


def edge_support(img, q, band=3, step_min=8.0):
    """Share of 64 stations per side where the grey level steps by >= step_min across the side within +-band px."""
    h, w = img.shape
    P = q * [w, h]
    c = P.mean(0)
    g = cv2.GaussianBlur(img.astype(np.float32), (0, 0), 1.2)
    hits = tot = 0
    per_side = []
    for i in range(4):
        a, b = P[i], P[(i + 1) % 4]
        d = b - a
        L = np.linalg.norm(d)
        if L < 10:
            per_side.append(0.0)
            continue
        n = np.array([-d[1], d[0]]) / L
        if np.dot(c - (a + b) / 2, n) < 0:
            n = -n
        ts = np.linspace(0.1, 0.9, 64)
        base = a + ts[:, None] * d
        best = np.zeros(64)
        for s in range(-band, band + 1):
            pin = base + (s + 3) * n
            pout = base + (s - 3) * n
            vin = cv2.remap(g, pin[:, 0:1].astype(np.float32), pin[:, 1:2].astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE).ravel()
            vout = cv2.remap(g, pout[:, 0:1].astype(np.float32), pout[:, 1:2].astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE).ravel()
            best = np.maximum(best, np.abs(vin - vout))
        inside = (base[:, 0] > 2) & (base[:, 0] < w - 3) & (base[:, 1] > 2) & (base[:, 1] < h - 3)
        s_hits = ((best >= step_min) & inside).sum()
        per_side.append(s_hits / 64)
        hits += s_hits
        tot += 64
    return hits / max(1, tot), min(per_side)


def auc(score, bad):
    order = np.argsort(score)
    r = np.empty(len(score)); r[order] = np.arange(1, len(score) + 1)
    nb, ng = bad.sum(), (~bad).sum()
    return (r[bad].sum() - nb * (nb + 1) / 2) / (nb * ng)


def main():
    rows = {r["id"]: r for r in json.load(open("results/redet.json"))["rows"]}
    base = np.load(os.path.join(s1lib.CACHE, "base.npz"))
    B = {i: k for k, i in enumerate(base["ids"])}
    feats, bad, sets = [], [], []
    for s in s1lib.samples():
        r = rows.get(s["id"])
        if r is None or V not in r:
            continue
        st = s1lib.still(s)[0]
        h, w = st.shape
        det = redet(st, base["det"][B[s["id"]]])
        cnn, peaks = cnnref.refine_k(s1lib.shrink(st, 640), det)
        fin = np.array(r[V]["q"])
        diag = np.linalg.norm([w, h])
        move_cnn = np.max(np.linalg.norm((cnn - det) * [w, h], axis=1)) / diag
        move_qr = np.max(np.linalg.norm((fin - cnn) * [w, h], axis=1)) / diag
        sup, sup_min = edge_support(st, fin)
        border = float(np.any((fin < 0.005) | (fin > 0.995)))
        feats.append([float(base["pres"][B[s["id"]]]), move_cnn, move_qr, sup, sup_min, border, s1lib.area(fin), float(np.min(peaks))])
        bad.append(r[V]["corner"] > 8 or r[V]["tilt"] > 4)
        sets.append(s["set"])
    F = np.array(feats); bad = np.array(bad); sets = np.array(sets)
    names = ["presence", "cnn_move", "fit_move", "edge_support", "edge_support_min_side", "on_border", "area", "cnn_peak_min"]
    sign = [-1, 1, 1, -1, -1, 1, 1, -1]
    print(f"pages {len(bad)}, bad {bad.sum()} ({bad.mean()*100:.1f} %)")
    for j, n in enumerate(names):
        print(f"  {n:>22}: AUC {auc(sign[j] * F[:, j], bad):.3f}")
    # a simple combined score, fitted on Mendeley holdout halves by rank-sum (no learning beyond signs and a z-score)
    Z = (F - F.mean(0)) / (F.std(0) + 1e-9) * np.array(sign)
    use = [1, 3, 4, 0]
    comb = Z[:, use].mean(1)
    print(f"  combined {[names[u] for u in use]}: AUC {auc(comb, bad):.3f}")
    for fa in (0.05, 0.10, 0.20):
        thr = np.quantile(comb[~bad], 1 - fa)
        print(f"    flag {fa*100:.0f} % of good pages -> catches {np.mean(comb[bad] > thr)*100:.1f} % of bad ones "
              f"(m {np.mean(comb[bad & (sets=='m')] > thr)*100:.1f} %, s {np.mean(comb[bad & (sets=='s')] > thr)*100:.1f} %)")
    # the single-rule gate the app can ship: edge support of the weakest side
    for t in (0.2, 0.3, 0.4):
        flag = F[:, 4] < t
        print(f"  rule min-side edge support < {t}: flags {flag[~bad].mean()*100:.1f} % of good, {flag[bad].mean()*100:.1f} % of bad")
    np.savez("results/gate_redet.npz", F=F, bad=bad, sets=sets)


if __name__ == "__main__":
    main()
