"""S8: grid of stills with the label (green) and the final outline (red; magenta when flagged doubtful), worst first.
python -I s8grid.py <harness.jsonl> <rows.json> <out prefix> <set m|s> <min corner> <max corner> [--per 48]"""
import json, sys
import numpy as np, cv2
GT = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
PATHS = dict(l.rstrip("\n").split("\t") for l in open("D:/OpenScannerData/r4_S8/sets/heldout.tsv") if l.strip())
recs = {json.loads(l)["id"]: json.loads(l) for l in open(sys.argv[1]) if l.strip()}
rows = json.load(open(sys.argv[2]))
st, lo, hi = sys.argv[4], float(sys.argv[5]), float(sys.argv[6])
per = int(sys.argv[sys.argv.index("--per") + 1]) if "--per" in sys.argv else 48
ids = sorted([k for k, v in rows.items() if v["set"] == st and v["wrong"] and lo < v.get("corner", 999) <= hi],
             key=lambda k: -rows[k].get("corner", 999))
T = 250
for s0 in range(0, len(ids), per):
    tiles = []
    for k in ids[s0:s0 + per]:
        im = cv2.imread(PATHS[k]); h, w = im.shape[:2]
        cv2.polylines(im, [(np.array(GT[k]["gt"]).reshape(4, 2) * [w, h]).astype(np.int32)], True, (0, 255, 0), 5)
        r = recs[k]
        if r.get("final"):
            cv2.polylines(im, [(np.array(r["final"]).reshape(4, 2) * [w, h]).astype(np.int32)], True,
                          (255, 0, 255) if r.get("doubtful") else (0, 0, 255), 4)
        sc = T / max(h, w); im = cv2.resize(im, (int(w * sc), int(h * sc)), interpolation=cv2.INTER_AREA)
        t = np.full((T, T, 3), 255, np.uint8); t[:im.shape[0], :im.shape[1]] = im
        lab = k.split("_")[-1] if st == "m" else k[12:14] + k.split("_")[2][-6:] + k[-4:]
        cv2.putText(t, f"{lab} {rows[k].get('corner', 0):.0f}", (3, T - 6), 0, 0.55, (0, 0, 0), 3)
        cv2.putText(t, f"{lab} {rows[k].get('corner', 0):.0f}", (3, T - 6), 0, 0.55, (255, 255, 255), 1)
        tiles.append(cv2.copyMakeBorder(t, 1, 1, 1, 1, cv2.BORDER_CONSTANT))
    while len(tiles) % 8: tiles.append(np.full_like(tiles[0], 255))
    sheet = np.vstack([np.hstack(tiles[i:i + 8]) for i in range(0, len(tiles), 8)])
    cv2.imwrite(f"{sys.argv[3]}_{s0 // per}.jpg", sheet, [cv2.IMWRITE_JPEG_QUALITY, 80])
print(len(ids))
