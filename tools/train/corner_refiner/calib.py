"""The camera's focal length per picture size, recovered from the labelled corners (median over many pages), and each
page's true shape from its labelled corners with that focal: the ground truth for the aspect-ratio error.
SmartDoc's pages are all A4 (the challenge's documents), which checks the method: the recovered shapes must sit on 1:1.414.
Writes D:/OpenScannerData/s1_cache/truth_aspect.json and focal.json."""
import os, sys, json, collections
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib

PAPERS = {"A4": 210 / 297, "Letter": 8.5 / 11, "Legal": 8.5 / 14, "A5": 148 / 210, "ID-1": 53.98 / 85.6, "B5": 176 / 250}


def main():
    data = s1lib.samples()
    groups = collections.defaultdict(list)
    info = {}
    for s in data:
        _, fw, fh = s1lib.still(s)
        a, f, simple = s1lib.zhang_he(s["gt"], fw, fh)
        key = f"{s['set']}:{max(fw, fh)}x{min(fw, fh)}"
        info[s["id"]] = (key, fw, fh)
        if f is not None:
            # only pages seen at a real slant say much about f
            groups[key].append(f / max(fw, fh))
    focal = {}
    for k, v in groups.items():
        if len(v) < 15:
            continue
        v = np.array(v)
        med = float(np.median(v))
        good = v[np.abs(v / med - 1) < 0.5]
        focal[k] = float(np.median(good))
        print(f"{k}: {len(v)} pages with a focal, median f = {focal[k]:.3f} x long edge (IQR {np.percentile(good,25):.3f}-{np.percentile(good,75):.3f})")
    truth = {}
    near = collections.Counter()
    for s in data:
        key, fw, fh = info[s["id"]]
        if key not in focal:
            continue
        a, _, simple = s1lib.zhang_he(s["gt"], fw, fh, f=focal[key] * max(fw, fh))
        if s["set"] == "s":
            truth[s["id"]] = s1lib.A4 if a < 1 else 1 / s1lib.A4
            near["s:" + ("A4" if abs(min(a, 1 / a) / s1lib.A4 - 1) < 0.03 else "off")] += 1
        else:
            r = min(a, 1 / a)
            best = min(PAPERS, key=lambda n: abs(r / PAPERS[n] - 1))
            near["m:" + (best if abs(r / PAPERS[best] - 1) < 0.03 else "other")] += 1
            truth[s["id"]] = a
    print(near)
    json.dump(truth, open(os.path.join(s1lib.CACHE, "truth_aspect.json"), "w"))
    json.dump(focal, open(os.path.join(s1lib.CACHE, "focal.json"), "w"))


if __name__ == "__main__":
    main()
