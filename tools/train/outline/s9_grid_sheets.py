"""S9: candidate photos with a 10 % grid (labels 0-10 along the edges), 4 x 3 per sheet, for accepting and placing rough corners by eye.
args: ids_file out_prefix ; ids like v12 / t340 / r55 resolved through the screen index files."""
import os, sys
import cv2, numpy as np
R = "D:/OpenScannerData/r4_S9/screen"
idx = {}
for f, d in (("val_index.tsv", "D:/OpenScannerData/r4_S9/dl_oi_val/images"), ("test_index.tsv", "D:/OpenScannerData/r4_S8/dl_oi_docs/images"),
             ("train_index.tsv", "D:/OpenScannerData/r4_S9/dl_oi_train/images")):
    if os.path.exists(f"{R}/{f}"):
        for l in open(f"{R}/{f}"):
            k, name = l.split()
            idx[k] = f"{d}/{name}.jpg"
ids = open(sys.argv[1]).read().split()
T = 400
for s in range(0, len(ids), 12):
    tiles = []
    for k in ids[s:s + 12]:
        im = cv2.imread(idx[k], cv2.IMREAD_REDUCED_COLOR_2)
        h, w = im.shape[:2]; f = (T - 30) / max(h, w)
        im = cv2.resize(im, None, fx=f, fy=f, interpolation=cv2.INTER_AREA); h, w = im.shape[:2]
        t = np.full((T, T, 3), 30, np.uint8); ox, oy = 22, 22
        t[oy:oy + h, ox:ox + w] = im
        for i in range(11):
            x = ox + round(i * w / 10); y = oy + round(i * h / 10)
            cv2.line(t, (x, oy), (x, oy + h), (0, 255, 255) if i % 5 == 0 else (0, 200, 0), 1)
            cv2.line(t, (ox, y), (ox + w, y), (0, 255, 255) if i % 5 == 0 else (0, 200, 0), 1)
            cv2.putText(t, str(i), (x - 4, 14), 0, 0.38, (255, 255, 255), 1); cv2.putText(t, str(i), (2, y + 4), 0, 0.38, (255, 255, 255), 1)
        cv2.putText(t, k, (ox + 4, T - 4), 0, 0.5, (0, 0, 255), 2)
        tiles.append(t)
    while len(tiles) % 4: tiles.append(np.zeros((T, T, 3), np.uint8))
    cv2.imwrite(f"{sys.argv[2]}_{s // 12}.jpg", np.vstack([np.hstack(tiles[i:i + 4]) for i in range(0, len(tiles), 4)]), [cv2.IMWRITE_JPEG_QUALITY, 85])
print(len(ids), "ids")
