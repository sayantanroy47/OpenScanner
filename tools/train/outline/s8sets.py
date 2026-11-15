"""S8: manifests for the still-chain harness. Held-out photos (S1's split: SmartDoc *005, a hashed 30 % of Mendeley), decoded as
the app decodes a still (S7's PNGs at 1280), and held-out no-page photos (the 3 % hash split v3 and page_mask_v1 never trained on).
Writes D:/OpenScannerData/r4_S8/sets/{heldout.tsv, heldout_gt.json, neg.tsv}."""
import hashlib, json, os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "corner_refiner"))
import s1lib

OUT = "D:/OpenScannerData/r4_S8/sets"
STILLS = "D:/OpenScannerData/s7_stills"
os.makedirs(OUT, exist_ok=True)
gt, lines = {}, []
for s in s1lib.samples():
    if not s1lib.holdout(s):
        continue
    p = os.path.join(STILLS, s["id"] + ".png")
    if not os.path.exists(p):
        print("missing", s["id"]); continue
    lines.append(f"{s['id']}\t{p}")
    gt[s["id"]] = dict(set=s["set"], gt=s["gt"].tolist())
open(os.path.join(OUT, "heldout.tsv"), "w").write("\n".join(lines) + "\n")
foc = json.load(open(os.path.join(s1lib.CACHE, "focal.json")))
asp = json.load(open(os.path.join(s1lib.CACHE, "truth_aspect.json")))
for k, v in gt.items():
    v["aspect"] = asp.get(k)
json.dump(dict(rows=gt, focal=foc), open(os.path.join(OUT, "heldout_gt.json"), "w"))
neg = []
for name in ("openimages_negatives", "openimages_surfaces"):
    root = f"D:/OpenScannerData/detector/sets/{name}"
    for line in open(os.path.join(root, "labels.jsonl"), encoding="utf-8"):
        r = json.loads(line)
        if int(hashlib.sha1(r["file"].encode()).hexdigest()[:8], 16) % 100 < 3:
            neg.append(f"n_{name[11:14]}_{os.path.basename(r['file'])[:-4]}\t{root}/{r['file']}")
open(os.path.join(OUT, "neg.tsv"), "w").write("\n".join(neg) + "\n")
print(len(lines), "held-out,", len(neg), "negatives")
