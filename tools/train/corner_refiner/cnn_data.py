"""Approach 2 data: a 224-px crop around every labelled corner, at the 640-px scale of the still, mirrored so every corner
looks like a top-left one (page body towards bottom-right), with the shipped detector's own offset for that corner.

Split (fixed by photograph): train = Mendeley outside the 30 % hash holdout + SmartDoc documents 001-004 + CORD receipts;
test = s1lib.holdout(): SmartDoc *005 documents and 30 % of Mendeley. Writes D:/OpenScannerData/s1_cache/corners_{train,test}.npz
"""
import json, os, sys
import numpy as np
import cv2
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib

SCALE_EDGE = 640
CROP = 224
FLIPS = [(False, False), (True, False), (True, True), (False, True)]   # TL, TR, BR, BL -> TL-like


def canon(img, i):
    fx, fy = FLIPS[i]
    if fx:
        img = img[:, ::-1]
    if fy:
        img = img[::-1, :]
    return img


def crops_for(img640, gt, det):
    h, w = img640.shape
    pad = CROP
    big = cv2.copyMakeBorder(img640, pad, pad, pad, pad, cv2.BORDER_REPLICATE)
    out, offs = [], []
    for i in range(4):
        gx, gy = gt[i, 0] * w, gt[i, 1] * h
        cx, cy = int(round(gx)), int(round(gy))
        c = big[cy + pad - CROP // 2: cy + pad + CROP // 2, cx + pad - CROP // 2: cx + pad + CROP // 2]
        # sub-pixel remainder of the label in the crop
        rx, ry = gx - cx, gy - cy
        d = np.array([det[i, 0] * w - gx, det[i, 1] * h - gy])
        fx, fy = FLIPS[i]
        c = canon(c, i)
        if fx:
            rx, d[0] = -rx, -d[0]
        if fy:
            ry, d[1] = -ry, -d[1]
        out.append(np.ascontiguousarray(c))
        offs.append([rx, ry, d[0], d[1]])
    return out, offs


def main():
    base = np.load(os.path.join(s1lib.CACHE, "base.npz"))
    det = {i: base["det"][k] for k, i in enumerate(base["ids"])}
    data = s1lib.samples("ms")
    split = {"train": ([], [], []), "test": ([], [], [])}
    for s in data:
        test = s1lib.holdout(s)
        st, fw, fh = s1lib.still(s)
        img = s1lib.shrink(st, SCALE_EDGE)
        d = det.get(s["id"])
        if d is None:
            continue
        cs, offs = crops_for(img, s["gt"], d)
        dst = split["test" if test else "train"]
        dst[0].extend(cs); dst[1].extend(offs); dst[2].extend([s["id"]] * 4)
    # CORD receipts: train only, no detector run cached for them -> offsets drawn at random in training
    root = "D:/OpenScannerData/detector/sets/cord"
    for line in open(os.path.join(root, "labels.jsonl")):
        r = json.loads(line)
        if not r.get("present"):
            continue
        g = cv2.imread(os.path.join(root, r["file"]), cv2.IMREAD_GRAYSCALE)
        img = s1lib.shrink(g, SCALE_EDGE)
        gt = np.array(r["corners"]).reshape(4, 2)
        cs, offs = crops_for(img, gt, gt)
        for o in offs:
            o[2] = o[3] = np.nan
        split["train"][0].extend(cs); split["train"][1].extend(offs); split["train"][2].extend(["c_" + r["file"]] * 4)
    for k, (cs, offs, ids) in split.items():
        np.savez_compressed(os.path.join(s1lib.CACHE, f"corners_{k}.npz"), crops=np.array(cs, np.uint8),
                            offs=np.array(offs, np.float32), ids=np.array(ids))
        print(k, len(cs))


if __name__ == "__main__":
    main()
