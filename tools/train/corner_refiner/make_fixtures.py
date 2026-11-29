"""Parity fixtures for MlCornerRefinerTest: 640-px stills of held-out photographs, the detector's quad, the Python answer."""
import os, sys, json
import numpy as np
import cv2
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib, cnnref

OUT = r"B:/Github Projects/OpenScanner/OpenScanner/engine/imaging/ml/src/test/resources/corner_refiner"
PICK = ["s_background01_letter005_frame_0001", "s_background02_tax005_frame_0145", "m_mendeley_152", "m_mendeley_568"]


def main():
    os.makedirs(OUT, exist_ok=True)
    by = {s["id"]: s for s in s1lib.samples()}
    base = np.load(os.path.join(s1lib.CACHE, "base.npz"))
    det = {i: base["det"][k] for k, i in enumerate(base["ids"])}
    picks = [p for p in PICK if p in by]
    hold = [s["id"] for s in s1lib.samples() if s1lib.holdout(s)]
    for extra in hold:
        if len(picks) >= 4:
            break
        if extra not in picks:
            picks.append(extra)
    lines = ["# Held-out frames: SmartDoc ch1 (Burie, Chazalon, Coustaty et al., ICDAR 2015, CC BY 4.0) and the Mendeley corner set",
             "# (S. Dizaj, Mendeley Data v3, doi:10.17632/x3nm4cxr83.3, CC BY 4.0), shrunk to 640 px grey. Columns: file, detector quad",
             "# (TL TR BR BL x,y fractions), the Python refiner's quad (tools/train/corner_refiner/cnnref.py refine_k), the labelled quad.",
             "file," + ",".join(f"in{i}" for i in range(8)) + "," + ",".join(f"py{i}" for i in range(8)) + "," + ",".join(f"gt{i}" for i in range(8))]
    for k, pid in enumerate(picks):
        s = by[pid]
        img = s1lib.shrink(s1lib.still(s)[0], 640)
        q = det[pid]
        out, _ = cnnref.refine_k(img, q)
        name = f"still_{k}.png"
        cv2.imwrite(os.path.join(OUT, name), img)
        before = np.abs(q - s["gt"]).max() * 640
        after = np.abs(out - s["gt"]).max() * 640
        print(pid, img.shape, f"max err before {before:.1f}px after {after:.1f}px")
        lines.append(",".join([name] + [f"{v:.7f}" for v in q.ravel()] + [f"{v:.7f}" for v in out.ravel()] + [f"{v:.7f}" for v in s["gt"].ravel()]))
    open(os.path.join(OUT, "labels.csv"), "w", newline="\n").write("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
