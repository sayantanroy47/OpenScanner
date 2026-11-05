"""12 hard held-out pages, straightened before (shipped: detector + QuadRefiner, +-8 % aspect) and after (S1: corner model +
narrow QuadRefiner, +-25 % aspect). Green: where the labelled page edge lands in the output (a perfect scan is the frame)."""
import os, sys, json
import numpy as np
import cv2
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib

B, A = "qr", "redet+cnnk+qr:qband=0.03,grow=0.15"


def warp(img, q, clamp, gt):
    h, w = img.shape[:2]
    a = s1lib.app_aspect(q, w, h, clamp)
    Q = q * [w, h]
    ow = (np.linalg.norm(Q[1] - Q[0]) + np.linalg.norm(Q[2] - Q[3])) / 2
    oh = ow / a
    sc = 300 / max(ow, oh)
    ow, oh = ow * sc, oh * sc
    H = s1lib.homography_to_rect(Q, ow, oh)
    out = cv2.warpPerspective(img, H, (int(round(ow)), int(round(oh))), borderValue=(255, 255, 255))
    G = gt * [w, h]
    shift = min(range(4), key=lambda k: np.linalg.norm(np.roll(G, -k, axis=0) - Q, axis=1).sum())
    g = s1lib.apply_h(H, np.roll(G, -shift, axis=0))
    out = cv2.copyMakeBorder(out, 20, 20, 20, 20, cv2.BORDER_CONSTANT, value=(60, 60, 60))
    cv2.polylines(out, [np.int32(g + 20)], True, (0, 200, 0), 1, cv2.LINE_AA)
    return out


def main():
    b = {r["id"]: r for r in json.load(open("results/hold_c108.json"))["rows"]}
    a = {r["id"]: r for r in json.load(open("results/redet.json"))["rows"]}
    by = {s["id"]: s for s in s1lib.samples()}
    cand = [i for i in b if B in b[i] and b[i][B]["tilt"] > 2 and b[i][B]["corner"] < 10]
    cand.sort(key=lambda i: -(b[i][B]["tilt"] - a[i][A]["tilt"]))
    ms = [i for i in cand if i.startswith("m")][:6]
    ss = [i for i in cand if i.startswith("s")][:6]
    rows = []
    for i in ms + ss:
        s = by[i]
        img = cv2.cvtColor(s1lib.still(s)[0], cv2.COLOR_GRAY2BGR)
        tiles = []
        for res, v, clamp, tag in ((b, B, 1.08, "before"), (a, A, 1.25, "after")):
            t = warp(img, np.array(res[i][v]["q"]), clamp, s["gt"])
            canvas = np.full((360, 360, 3), 40, np.uint8)
            canvas[:min(360, t.shape[0]), :min(360, t.shape[1])] = t[:360, :360]
            cv2.putText(canvas, f"{tag}: tilt {res[i][v]['tilt']:.1f} deg, aspect {res[i][v].get('aspect', 0):.1f}%",
                        (4, 352), cv2.FONT_HERSHEY_SIMPLEX, 0.42, (0, 255, 255), 1)
            tiles.append(canvas)
        orig = cv2.resize(img, (360, int(360 * img.shape[0] / img.shape[1]))) if img.shape[1] >= img.shape[0] else cv2.resize(img, (int(360 * img.shape[1] / img.shape[0]), 360))
        o = np.full((360, 360, 3), 40, np.uint8)
        o[:orig.shape[0], :orig.shape[1]] = orig
        cv2.putText(o, i[:30], (4, 14), cv2.FONT_HERSHEY_SIMPLEX, 0.42, (0, 255, 255), 1)
        rows.append(np.hstack([o] + tiles))
    half = len(rows) // 2
    sheet = np.hstack([np.vstack(rows[:half]), np.vstack(rows[half:])])
    cv2.imwrite("contact_sheet_12_hard.png", sheet)
    print(sheet.shape, ms + ss)


if __name__ == "__main__":
    main()
