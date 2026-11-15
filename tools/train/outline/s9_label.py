"""S9: the hand-checked corner labels for fresh photos (evaluation only). Steps, each leaving a file that can be checked:

  screen  <proposals.jsonl> <ids-out-prefix>      sheets of the kept photos at 1280-px still scale, every proposal drawn
          (v3 red, v4 blue, mask head yellow, mask hull magenta) on a 10 % grid, 4 x 4 per sheet, numbered; kept when a proposal passes `strict` with presence >= 0.5
  refine  <picks.tsv> <labels.json>               picks.tsv: `n<TAB>source` where source is a proposal name (v3, v4, head, hull) or
          eight grid numbers (x0 y0 ... in tenths of the frame, clockwise from top-left) read off the sheet by eye.
          Each side is then put on the photo's strongest straight edge within 2.5 % of the side's length of the rough line (colour
          gradient across the side, RANSAC through the per-station maxima, least squares on the inliers), independent of the app's
          QuadRefiner / EdgeSnap; a side without 40 % support keeps the rough line
  check   <labels.json> <out-prefix>              corner sheets: every corner of every label, 112 px of the still around it at 3x,
          the label drawn one pixel wide, to accept or correct by eye
  stills  <labels.json> <out-dir>                 the stills (1280 px, as the app decodes them), harness TSV, gt json, sizes.json

Stills are the photo decoded at 1280 px on the long side (INTER_AREA), as StillDetector decodes one.
"""
import json, os, sys
import cv2, numpy as np

COL = {"v3": (0, 0, 255), "v4": (255, 0, 0), "head": (0, 255, 255), "hull": (255, 0, 255)}


def still(path):
    im = cv2.imread(path, cv2.IMREAD_COLOR)
    s = 1280 / max(im.shape[:2])
    return cv2.resize(im, None, fx=s, fy=s, interpolation=cv2.INTER_AREA) if s < 1 else im


def strict(q):
    """The screen's rule: a convex quad of 5-70 % of the frame, every corner at least 3 % inside it."""
    if q is None:
        return False
    q = np.array(q, np.float64).reshape(4, 2)
    if q.min() < 0.03 or q.max() > 0.97:
        return False
    t = [(q[(i + 1) % 4][0] - q[i][0]) * (q[(i + 2) % 4][1] - q[(i + 1) % 4][1]) -
         (q[(i + 1) % 4][1] - q[i][1]) * (q[(i + 2) % 4][0] - q[(i + 1) % 4][0]) for i in range(4)]
    if not (all(v > 0 for v in t) or all(v < 0 for v in t)):
        return False
    a = 0.5 * abs(np.dot(q[:, 0], np.roll(q[:, 1], 1)) - np.dot(q[:, 1], np.roll(q[:, 0], 1)))
    return 0.05 <= a <= 0.7


def screen(props, prefix):
    rows = [json.loads(l) for l in open(props) if l.strip()]
    rows = [r for r in rows if any(strict(r[k]) and r.get(k + "_p", r["mask_p"]) >= 0.5 for k in COL)]
    T = 320
    index = []
    for s in range(0, len(rows), 25):
        tiles = []
        for j, r in enumerate(rows[s:s + 25]):
            n = s + j
            im = still(r["file"])
            h, w = im.shape[:2]
            f = (T - 24) / max(h, w)
            im = cv2.resize(im, None, fx=f, fy=f, interpolation=cv2.INTER_AREA)
            h, w = im.shape[:2]
            for i in range(1, 10):
                c = (0, 160, 0) if i != 5 else (0, 220, 220)
                cv2.line(im, (round(i * w / 10), 0), (round(i * w / 10), h), c, 1)
                cv2.line(im, (0, round(i * h / 10)), (w, round(i * h / 10)), c, 1)
            for k, c in COL.items():
                if r.get(k):
                    q = np.array(r[k]).reshape(4, 2) * [w, h]
                    cv2.polylines(im, [np.int32(np.round(q))], True, c, 1, cv2.LINE_AA)
            t = np.full((T, T, 3), 25, np.uint8)
            t[:h, :w] = im
            cv2.putText(t, str(n), (4, T - 6), 0, 0.6, (255, 255, 255), 2)
            tiles.append(t)
            index.append(f"{n}\t{r['file']}")
        while len(tiles) % 5:
            tiles.append(np.zeros((T, T, 3), np.uint8))
        cv2.imwrite(f"{prefix}_{s // 25}.jpg", np.vstack([np.hstack(tiles[i:i + 5]) for i in range(0, len(tiles), 5)]),
                    [cv2.IMWRITE_JPEG_QUALITY, 85])
    open(prefix + "_index.tsv", "w").write("\n".join(index) + "\n")
    json.dump(rows, open(prefix + "_rows.json", "w"))
    print(len(rows), "kept photos")


def fit_side(grad_img, a, b, centre):
    d = b - a
    L = np.linalg.norm(d)
    u = d / L
    nrm = np.array([-u[1], u[0]])
    if np.dot(centre - (a + b) / 2, nrm) < 0:
        nrm = -nrm  # into the page
    R = max(6.0, 0.025 * L)
    ts = np.linspace(0.1, 0.9, 40)
    offs = np.arange(-R, R + 0.25, 0.5)
    pts = []
    for t in ts:
        base = a + t * d
        xy = base[None] + offs[:, None] * nrm[None]
        mx = cv2.remap(grad_img, xy[:, 0].astype(np.float32)[None], xy[:, 1].astype(np.float32)[None], cv2.INTER_LINEAR)[0]
        k = int(np.argmax(mx))
        if mx[k] < 6:
            continue
        pts.append((t * L, offs[k]))
    if len(pts) < 16:
        return None
    P = np.array(pts)
    rng = np.random.default_rng(0)
    best, bi = None, 0
    for _ in range(300):
        i, j = rng.choice(len(P), 2, replace=False)
        if abs(P[i, 0] - P[j, 0]) < 1e-6:
            continue
        beta = (P[j, 1] - P[i, 1]) / (P[j, 0] - P[i, 0])
        alpha = P[i, 1] - beta * P[i, 0]
        inl = np.abs(P[:, 1] - (alpha + beta * P[:, 0])) < 1.0
        if inl.sum() > bi:
            bi, best = inl.sum(), inl
    if bi < 16:
        return None
    A = np.c_[np.ones(bi), P[best, 0]]
    alpha, beta = np.linalg.lstsq(A, P[best, 1], rcond=None)[0]
    return a + nrm * alpha, b + nrm * (alpha + beta * L)


def refine_quad(im, q):
    """q: 4x2 still pixels, clockwise from top-left. Each side on the strongest straight colour edge near it."""
    f = cv2.GaussianBlur(im.astype(np.float32), (0, 0), 1.0)
    gx = cv2.Sobel(f, cv2.CV_32F, 1, 0, ksize=3) / 8
    gy = cv2.Sobel(f, cv2.CV_32F, 0, 1, ksize=3) / 8
    g = np.sqrt((gx ** 2 + gy ** 2).sum(2))
    c = q.mean(0)
    lines, moved = [], []
    for i in range(4):
        a, b = q[i], q[(i + 1) % 4]
        r = fit_side(g, a, b, c)
        lines.append(r if r is not None else (a, b))
        moved.append(r is not None)
    out = []
    for i in range(4):
        (p1, p2), (p3, p4) = lines[(i + 3) % 4], lines[i]
        d1, d2 = p2 - p1, p4 - p3
        den = d1[0] * d2[1] - d1[1] * d2[0]
        if abs(den) < 1e-9:
            return q, [False] * 4
        t = ((p3[0] - p1[0]) * d2[1] - (p3[1] - p1[1]) * d2[0]) / den
        out.append(p1 + t * d1)
    return np.array(out), moved


def order(q):
    c = q.mean(0)
    a = np.arctan2(q[:, 1] - c[1], q[:, 0] - c[0])
    q = q[np.argsort(a)]
    return np.roll(q, -int(np.argmin(q[:, 0] + q[:, 1])), 0)


def refine(picks, out, rows_json):
    rows = json.load(open(rows_json))
    labels = json.load(open(out)) if os.path.exists(out) else {}
    for line in open(picks):
        if not line.strip() or line.startswith("#"):
            continue
        n, src = line.rstrip("\n").split("\t", 1)
        r = rows[int(n)]
        im = still(r["file"])
        h, w = im.shape[:2]
        if src.strip() in COL:
            k = next(k for k in (src.strip(), "hull", "v3", "head") if r.get(k) is not None and len(r[k]) == 8)
            rough = np.array(r[k]).reshape(4, 2) * [w, h]
        else:
            v = [float(x) for x in src.split()]
            rough = np.array(v).reshape(4, 2) / 10 * [w, h]
        rough = order(rough)
        q, moved = refine_quad(im, rough)
        labels[os.path.basename(r["file"])[:-4]] = dict(file=r["file"], source=src.strip(), rough=(rough / [w, h]).tolist(), gt=(q / [w, h]).tolist(),
                         moved=moved, w=w, h=h)
    json.dump(labels, open(out, "w"), indent=0)
    print(len(labels), "labels")


def check(labels_json, prefix, only=None):
    labels = json.load(open(labels_json))
    keys = [k for k in labels if only is None or k in only]
    Z, S = 112, 3
    tiles = []
    for k in keys:
        L = labels[k]
        im = still(L["file"])
        h, w = im.shape[:2]
        big = cv2.resize(im, None, fx=S, fy=S, interpolation=cv2.INTER_CUBIC)
        q = np.array(L["gt"]) * [w, h] * S
        cv2.polylines(big, [np.int32(np.round(q))], True, (0, 255, 0), 1, cv2.LINE_AA)
        for i, (x, y) in enumerate(q):
            x0, y0 = int(x - Z * S / 2), int(y - Z * S / 2)
            t = np.zeros((Z * S, Z * S, 3), np.uint8)
            xs, ys = max(0, x0), max(0, y0)
            xe, ye = min(big.shape[1], x0 + Z * S), min(big.shape[0], y0 + Z * S)
            if xe > xs and ye > ys:
                t[ys - y0:ye - y0, xs - x0:xe - x0] = big[ys:ye, xs:xe]
            t = cv2.resize(t, (168, 168), interpolation=cv2.INTER_AREA)
            cv2.putText(t, f"{k}{'abcd'[i]}", (3, 14), 0, 0.45, (0, 255, 255), 1)
            tiles.append(t)
    per = 8 * 6
    for s in range(0, len(tiles), per):
        part = tiles[s:s + per]
        while len(part) % 8:
            part.append(np.zeros_like(tiles[0]))
        cv2.imwrite(f"{prefix}_{s // per}.jpg", np.vstack([np.hstack(part[i:i + 8]) for i in range(0, len(part), 8)]),
                    [cv2.IMWRITE_JPEG_QUALITY, 88])
    print(len(keys), "labels,", len(tiles), "corners")


def stills(labels_json, out_dir):
    labels = json.load(open(labels_json))
    os.makedirs(out_dir + "/stills", exist_ok=True)
    gt, sizes, tsv = {}, {}, []
    for k, L in labels.items():
        if L.get("reject"):
            continue
        im = still(L["file"])
        orig = cv2.imread(L["file"], cv2.IMREAD_UNCHANGED).shape
        i = f"f_{k}"
        p = f"{out_dir}/stills/{i}.png"
        cv2.imwrite(p, im)
        tsv.append(f"{i}\t{p}")
        gt[i] = dict(set="f", gt=L["gt"])
        sizes[i] = [im.shape[1], im.shape[0], orig[1], orig[0]]
    open(out_dir + "/fresh.tsv", "w").write("\n".join(tsv) + "\n")
    json.dump(dict(rows=gt, focal={}), open(out_dir + "/fresh_gt.json", "w"))
    json.dump(sizes, open(out_dir + "/sizes.json", "w"))
    print(len(tsv), "stills")


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "screen":
        screen(sys.argv[2], sys.argv[3])
    elif cmd == "refine":
        refine(sys.argv[2], sys.argv[3], sys.argv[4])
    elif cmd == "check":
        check(sys.argv[2], sys.argv[3], set(sys.argv[4].split(",")) if len(sys.argv) > 4 else None)
    elif cmd == "stills":
        stills(sys.argv[2], sys.argv[3])
