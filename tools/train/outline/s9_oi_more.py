"""S9: Open Images test+validation photos with other page-like labels (Poster, Flyer, Diploma, Calendar, Map, Book, Banknote, Cash,
Passport, Identity document, Ticket, Greeting card, Postcard, Label, Magazine, Sheet music), CC BY 2.0, upright, for evaluation only.
Skips every image already in a training set (openimages_negatives / openimages_surfaces) or in S8's / S9's earlier downloads."""
import csv, glob, json, os
from concurrent.futures import ThreadPoolExecutor
import requests
OUT = "D:/OpenScannerData/r4_S9/dl_oi_more"
NAMES = "D:/OpenScannerData/detector/raw/openimages_test/oidv6-class-descriptions.csv"
WANT = {"Poster", "Flyer", "Diploma", "Calendar", "Map", "Book", "Banknote", "Cash", "Passport", "Identity document", "Ticket",
        "Greeting card", "Postcard", "Label", "Magazine", "Sheet music"}
SPLITS = [("test", "D:/OpenScannerData/detector/raw/openimages_test/test-annotations-human-imagelabels.csv",
           "D:/OpenScannerData/detector/raw/openimages_test/test-images-with-rotation.csv"),
          ("validation", "D:/OpenScannerData/r4_S9/dl_oi_val/raw/validation-annotations-human-imagelabels.csv",
           "D:/OpenScannerData/r4_S9/dl_oi_val/raw/validation-images-with-rotation.csv")]
OK = "https://creativecommons.org/licenses/by/2.0/"
names = {r[0]: r[1] for r in csv.reader(open(NAMES, encoding="utf-8"))}
mids = {m for m, n in names.items() if n in WANT}
used = set()
for s in ("openimages_negatives", "openimages_surfaces"):
    for l in open(f"D:/OpenScannerData/detector/sets/{s}/labels.jsonl", encoding="utf-8"):
        used.add(os.path.basename(json.loads(l)["file"]).split(".")[0].split("_")[-1])
for d in ("D:/OpenScannerData/r4_S8/dl_oi_docs/images", "D:/OpenScannerData/r4_S9/dl_oi_val/images"):
    used.update(os.path.basename(f)[:-4] for f in glob.glob(d + "/*.jpg"))
rows = []
for split, lab, meta in SPLITS:
    hit = {}
    for r in csv.DictReader(open(lab, encoding="utf-8")):
        if r["Confidence"] == "1" and r["LabelName"] in mids:
            hit.setdefault(r["ImageID"], set()).add(names[r["LabelName"]])
    rows += [(split, r, hit[r["ImageID"]]) for r in csv.DictReader(open(meta, encoding="utf-8"))
             if r["ImageID"] in hit and r["ImageID"] not in used and r["License"] == OK and r.get("Rotation") in ("", "0.0", "0")]
print(len(used), "ids excluded;", len(rows), "candidates")
os.makedirs(f"{OUT}/images", exist_ok=True)
s = requests.Session()
def get(x):
    split, r, _ = x
    p = f"{OUT}/images/{r['ImageID']}.jpg"
    if os.path.exists(p): return x, True
    try:
        y = s.get(f"https://s3.amazonaws.com/open-images-dataset/{split}/{r['ImageID']}.jpg", timeout=30)
        if y.status_code != 200 or not y.content.startswith(bytes([255, 216])): return x, False
        open(p, "wb").write(y.content); return x, True
    except requests.RequestException:
        return x, False
ok = 0
with open(f"{OUT}/meta.jsonl", "w", encoding="utf-8") as m, ThreadPoolExecutor(8) as pool:
    for (split, r, labs), good in pool.map(get, rows):
        if good:
            ok += 1
            m.write(json.dumps(dict(id=r["ImageID"], split=split, labels=sorted(labs), licence="CC-BY-2.0",
                                    attribution=f"\"{r['Title']}\" by {r['Author']} ({r['OriginalLandingURL']})")) + "\n")
print(ok, "downloaded")
