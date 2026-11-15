"""S9: numbered thumbnail sheets (8 x 6) of a folder of photos, for picking single whole sheets by eye. args: img_dir out_prefix tag"""
import glob, os, sys
import cv2, numpy as np
files = sorted(glob.glob(os.path.join(sys.argv[1], "*.jpg")))
pre, tag = sys.argv[2], sys.argv[3]
T, C, R = 200, 8, 6
idx = []
for s in range(0, len(files), C * R):
    tiles = []
    for j, f in enumerate(files[s:s + C * R]):
        im = cv2.imread(f, cv2.IMREAD_REDUCED_COLOR_4)
        if im is None:
            im = np.zeros((T, T, 3), np.uint8)
        k = T / max(im.shape[:2]); im = cv2.resize(im, None, fx=k, fy=k, interpolation=cv2.INTER_AREA)
        t = np.full((T, T, 3), 40, np.uint8); t[:im.shape[0], :im.shape[1]] = im
        n = s + j
        cv2.rectangle(t, (0, 0), (44, 18), (0, 0, 0), -1); cv2.putText(t, str(n), (2, 14), 0, 0.5, (0, 255, 255), 1)
        tiles.append(t); idx.append(f"{tag}{n}\t{os.path.basename(f)[:-4]}")
    while len(tiles) % C: tiles.append(np.zeros((T, T, 3), np.uint8))
    rows = [np.hstack(tiles[i:i + C]) for i in range(0, len(tiles), C)]
    cv2.imwrite(f"{pre}_{s // (C * R)}.jpg", np.vstack(rows), [cv2.IMWRITE_JPEG_QUALITY, 80])
open(pre + "_index.tsv", "w").write("\n".join(idx) + "\n")
print(len(files), "photos")
