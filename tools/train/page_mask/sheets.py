"""S4: before/after contact sheets for the decision board.

python -I sheets.py six <before-spec> <after-spec>      -> six_before_after.jpg (the six D2 photographs)
python -I sheets.py hard <before.pkl> <after.pkl>       -> hard24_before_after.jpg (24 held-out photographs where either chain is worst)
Each row: the photo with the outlines (red = before, green = after, thin blue = the label), the page straightened before, after.
"""
import os, sys, pickle
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import numpy as np
import cv2
import s4chain as C
from s3lib import s1lib, score_row

ROW_H = 300


def colour(s):
    im = cv2.imread(s["path"], cv2.IMREAD_REDUCED_COLOR_2 if s["set"] == "m" else cv2.IMREAD_COLOR)
    return s1lib.shrink(im, 1400)


def warp(im, q):
    h, w = im.shape[:2]
    Q = q * [w, h]
    asp = s1lib.app_aspect(q, w, h, 1.25)
    ow = (np.linalg.norm(Q[1] - Q[0]) + np.linalg.norm(Q[2] - Q[3])) / 2
    oh = ow / asp
    sc = ROW_H / oh
    ow, oh = max(8, int(ow * sc)), ROW_H
    M = cv2.getPerspectiveTransform(Q.astype(np.float32), np.float32([[0, 0], [ow, 0], [ow, oh], [0, oh]]))
    out = cv2.warpPerspective(im, M, (ow, oh), flags=cv2.INTER_AREA, borderMode=cv2.BORDER_CONSTANT)
    if ow > 2 * ROW_H:
        out = cv2.resize(out, (2 * ROW_H, int(oh * 2 * ROW_H / ow)))
        pad = np.zeros((ROW_H, 2 * ROW_H, 3), np.uint8)
        pad[:out.shape[0]] = out
        out = pad
    return out


def label(img, text, y=22, scale=0.6):
    cv2.putText(img, text, (6, y), cv2.FONT_HERSHEY_SIMPLEX, scale, (0, 0, 0), 4, cv2.LINE_AA)
    cv2.putText(img, text, (6, y), cv2.FONT_HERSHEY_SIMPLEX, scale, (255, 255, 255), 1, cv2.LINE_AA)


def row(s, qb, qa, mb, ma, name):
    im = colour(s)
    h, w = im.shape[:2]
    sc = ROW_H / h
    pic = cv2.resize(im, (int(w * sc), ROW_H), interpolation=cv2.INTER_AREA)
    P = lambda q: np.int32(np.round(q * [pic.shape[1], pic.shape[0]]))
    cv2.polylines(pic, [P(s["gt"])], True, (255, 160, 0), 1, cv2.LINE_AA)
    if qb is not None:
        cv2.polylines(pic, [P(qb)], True, (0, 0, 255), 2, cv2.LINE_AA)
    if qa is not None:
        cv2.polylines(pic, [P(qa)], True, (0, 220, 0), 2, cv2.LINE_AA)
    label(pic, name)
    tiles = [pic]
    for q, m, tag in ((qb, mb, "before"), (qa, ma, "after")):
        if q is None:
            t = np.full((ROW_H, ROW_H, 3), 40, np.uint8)
            label(t, tag + ": no page")
        else:
            t = warp(im, q)
            label(t, f"{tag}: tilt {m['tilt']:.1f} deg, corner {m['corner']:.1f}%")
        tiles.append(t)
    sep = np.full((ROW_H, 6, 3), 255, np.uint8)
    out = tiles[0]
    for t in tiles[1:]:
        out = np.concatenate([out, sep, t], 1)
    return out


def stack(rows, path, title):
    W = max(r.shape[1] for r in rows)
    rows = [np.concatenate([r, np.full((r.shape[0], W - r.shape[1], 3), 255, np.uint8)], 1) for r in rows]
    head = np.full((40, W, 3), 255, np.uint8)
    cv2.putText(head, title, (8, 27), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 0, 0), 2, cv2.LINE_AA)
    gap = np.full((6, W, 3), 255, np.uint8)
    parts = [head]
    for r in rows:
        parts += [r, gap]
    cv2.imwrite(path, np.concatenate(parts, 0), [cv2.IMWRITE_JPEG_QUALITY, 85])
    print("wrote", path)


def main():
    mode = sys.argv[1]
    if mode == "six":
        b, a = C.make_det(sys.argv[2]), C.make_det(sys.argv[3])
        S = {s["id"]: s for s in s1lib.samples("m")}
        rows = []
        for n in (25, 50, 77, 400, 600, 812):
            s = S[f"m_mendeley_{n}"]
            rb, ra = C.chain_one(b, s), C.chain_one(a, s)
            print(n, "before", None if rb["m"] is None else {k: round(v, 2) for k, v in rb["m"].items()},
                  "after", None if ra["m"] is None else {k: round(v, 2) for k, v in ra["m"].items()}, "rescued", rb["sw"], ra["sw"])
            rows.append(row(s, rb["q"], ra["q"], rb["m"], ra["m"], f"({n})"))
        stack(rows, os.path.join(HERE, "six_before_after.jpg"),
              "D2's six photos: red = today's chain, green = S4 chain, blue = label. Then the page straightened by each.")
    else:
        B = pickle.load(open(os.path.join(HERE, "results", sys.argv[2] + ".pkl"), "rb"))
        A = pickle.load(open(os.path.join(HERE, "results", sys.argv[3] + ".pkl"), "rb"))
        S = {s["id"]: s for s in s1lib.samples()}
        worst = lambda r: 100.0 if r["m"] is None else r["m"]["corner"]
        ids = sorted(B, key=lambda k: -max(worst(B[k]), worst(A[k])))[:24]
        rows = [row(S[k], B[k]["q"], A[k]["q"], B[k]["m"], A[k]["m"], k.replace("m_mendeley_", "M").replace("s_", "")[:28]) for k in ids]
        stack(rows, os.path.join(HERE, "hard24_before_after.jpg"),
              "24 hardest held-out photos (worst of either chain): red = before, green = after, blue = label")


if __name__ == "__main__":
    main()
