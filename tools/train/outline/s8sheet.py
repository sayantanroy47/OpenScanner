"""S8: contact sheets. Each tile: the still with the label (green) and the app's final outline (red, doubtful = dashed look via
magenta), and beside it the page as the app straightens it with the label's edges drawn in green (a perfect scan shows them
on the frame). python -I s8sheet.py <harness.jsonl> <rows.json> <out.jpg> <id,id,...|@file> [--cols 4] [--title text]"""
import json, sys
import numpy as np, cv2
sys.path.insert(0, __import__("os").path.dirname(__file__))
from s8score import estimate_aspect, H, apply

GT = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
PATHS = dict(l.rstrip("\n").split("\t") for l in open("D:/OpenScannerData/r4_S8/sets/heldout.tsv") if l.strip())


def tile(rec, row, k, size=360):
    img = cv2.imread(PATHS[k])
    h, w = img.shape[:2]
    g = np.array(GT[k]["gt"]).reshape(4, 2) * [w, h]
    vis = img.copy()
    cv2.polylines(vis, [g.astype(np.int32)], True, (0, 220, 0), 3)
    out = np.full((size, size, 3), 255, np.uint8)
    if rec.get("usable") and rec.get("final"):
        q = np.array(rec["final"]).reshape(4, 2)
        cv2.polylines(vis, [(q * [w, h]).astype(np.int32)], True, (255, 0, 255) if rec.get("doubtful") else (0, 0, 255), 3)
        a = estimate_aspect(q, w, h)
        ow, oh = (size, int(size / a)) if a >= 1 else (int(size * a), size)
        M = H(q * [w, h], [[0, 0], [ow, 0], [ow, oh], [0, oh]])
        warped = cv2.warpPerspective(img, M, (ow, oh), borderValue=(255, 255, 255))
        gg = apply(M, g)
        cv2.polylines(warped, [gg.astype(np.int32)], True, (0, 200, 0), 1)
        out[:oh, :ow] = warped[:size, :size]
    sc = size / max(h, w)
    vis = cv2.resize(vis, (int(w * sc), int(h * sc)), interpolation=cv2.INTER_AREA)
    left = np.full((size, size, 3), 255, np.uint8)
    left[:vis.shape[0], :vis.shape[1]] = vis
    t = np.hstack([left, out])
    label = k.replace("m_mendeley_", "M").replace("s_background", "S")[:28]
    if row:
        label += f" c{row.get('corner', 0):.1f} t{row.get('tilt', 0):.1f}"
    cv2.putText(t, label, (4, size - 8), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (0, 0, 0), 2)
    cv2.putText(t, label, (4, size - 8), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1)
    return cv2.copyMakeBorder(t, 2, 2, 2, 2, cv2.BORDER_CONSTANT, value=(80, 80, 80))


def main():
    recs = {json.loads(l)["id"]: json.loads(l) for l in open(sys.argv[1]) if l.strip()}
    rows = json.load(open(sys.argv[2]))
    ids = open(sys.argv[4][1:]).read().split() if sys.argv[4].startswith("@") else sys.argv[4].split(",")
    cols = int(sys.argv[sys.argv.index("--cols") + 1]) if "--cols" in sys.argv else 3
    tiles = [tile(recs[k], rows.get(k), k) for k in ids if k in recs]
    while len(tiles) % cols:
        tiles.append(np.full_like(tiles[0], 255))
    sheet = np.vstack([np.hstack(tiles[i:i + cols]) for i in range(0, len(tiles), cols)])
    if sheet.shape[1] > 2000:
        sc = 2000 / sheet.shape[1]
        sheet = cv2.resize(sheet, (2000, int(sheet.shape[0] * sc)), interpolation=cv2.INTER_AREA)
    cv2.imwrite(sys.argv[3], sheet, [cv2.IMWRITE_JPEG_QUALITY, 85])


if __name__ == "__main__":
    main()
