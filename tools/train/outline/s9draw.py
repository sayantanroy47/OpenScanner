"""S9: crops of stills with the chain's steps drawn (green label, blue placed, yellow fitted, red final). args: jsonl out.jpg id..."""
import json, sys
import cv2, numpy as np
recs = {json.loads(l)["id"]: json.loads(l) for l in open(sys.argv[1]) if l.strip()}
gt = json.load(open("D:/OpenScannerData/r4_S8/sets/heldout_gt.json"))["rows"]
paths = dict(l.rstrip("\n").split("\t") for l in open("D:/OpenScannerData/r4_S8/sets/heldout.tsv") if l.strip())
tiles = []
for k in sys.argv[3:]:
    im = cv2.imread(paths[k]); h, w = im.shape[:2]; r = recs[k]
    for key, col in (("placed", (255, 0, 0)), ("fitted", (0, 255, 255)), ("final", (0, 0, 255))):
        if r.get(key):
            cv2.polylines(im, [np.int32(np.array(r[key]).reshape(4, 2) * [w, h])], True, col, 1, cv2.LINE_AA)
    g = np.array(gt[k]["gt"]).reshape(4, 2) * [w, h]
    cv2.polylines(im, [np.int32(g)], True, (0, 255, 0), 1, cv2.LINE_AA)
    x0, y0 = np.maximum(g.min(0) - 30, 0).astype(int); x1, y1 = np.minimum(g.max(0) + 30, [w, h]).astype(int)
    c = im[y0:y1, x0:x1]; s = 480 / max(c.shape[:2]); c = cv2.resize(c, None, fx=s, fy=s, interpolation=cv2.INTER_NEAREST)
    t = np.zeros((480, 480, 3), np.uint8); t[:c.shape[0], :c.shape[1]] = c; cv2.putText(t, k[-28:], (4, 470), 0, 0.45, (255, 255, 255), 1)
    tiles.append(t)
while len(tiles) % 4: tiles.append(np.zeros_like(tiles[0]))
cv2.imwrite(sys.argv[2], np.vstack([np.hstack(tiles[i:i + 4]) for i in range(0, len(tiles), 4)]), [cv2.IMWRITE_JPEG_QUALITY, 85])
