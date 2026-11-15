"""S8: fresh Open Images photos (no labels): each photo with the chain's outline (red; magenta when flagged) beside the page as the
app would straighten it, for a by-eye pass/fail. python -I s8oisheet.py <harness.jsonl> <list.tsv> <out.jpg>"""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np, cv2
from s8score import estimate_aspect, H
recs = {json.loads(l)["id"]: json.loads(l) for l in open(sys.argv[1]) if l.strip()}
paths = dict(l.rstrip("\n").split("\t") for l in open(sys.argv[2]) if l.strip())
T = 240; tiles = []
for k, p in paths.items():
    im = cv2.imread(p); h, w = im.shape[:2]; r = recs.get(k, {})
    vis = im.copy(); out = np.full((T, T, 3), 255, np.uint8)
    if r.get("final"):
        q = np.array(r["final"]).reshape(4, 2) * [w, h]
        cv2.polylines(vis, [q.astype(np.int32)], True, (255, 0, 255) if r.get("doubtful") else (0, 0, 255), max(2, w // 300))
        a = estimate_aspect(q / [w, h], w, h)
        ow, oh = (T, int(T / a)) if a >= 1 else (int(T * a), T)
        out[:oh, :ow] = cv2.warpPerspective(im, H(q, [[0, 0], [ow, 0], [ow, oh], [0, oh]]), (ow, oh))[:T, :T]
    s = T / max(h, w); vis = cv2.resize(vis, (int(w * s), int(h * s)), interpolation=cv2.INTER_AREA)
    left = np.full((T, T, 3), 255, np.uint8); left[:vis.shape[0], :vis.shape[1]] = vis
    t = np.hstack([left, out]); cv2.putText(t, k.split("_")[1], (3, T - 6), 0, 0.5, (0, 0, 0), 2)
    tiles.append(cv2.copyMakeBorder(t, 1, 1, 1, 1, cv2.BORDER_CONSTANT))
while len(tiles) % 4: tiles.append(np.full_like(tiles[0], 255))
cv2.imwrite(sys.argv[3], np.vstack([np.hstack(tiles[i:i + 4]) for i in range(0, len(tiles), 4)]), [cv2.IMWRITE_JPEG_QUALITY, 80])
