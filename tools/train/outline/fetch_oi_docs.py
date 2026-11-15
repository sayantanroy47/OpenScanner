"""S8: fresh photographs of paper for evaluation only: Open Images *test* images (human-verified labels Document, Paper, Receipt,
Letter, Menu, Handwriting, Brochure, Envelope, Newspaper), CC BY 2.0 only, none of them used by any model here (the negatives
excluded every page-like label). Writes D:/OpenScannerData/r4_S8/dl_oi_docs/{images/*.jpg, meta.jsonl} with attribution."""
import csv, json, os, sys
from concurrent.futures import ThreadPoolExecutor
import requests
RAW = "D:/OpenScannerData/detector/raw/openimages_test"
OUT = "D:/OpenScannerData/r4_S8/dl_oi_docs"
IMAGE = "https://s3.amazonaws.com/open-images-dataset/test/{}.jpg"
OK = "https://creativecommons.org/licenses/by/2.0/"
WANT = {"Document", "Paper", "Receipt", "Letter", "Menu", "Handwriting", "Brochure", "Envelope", "Newspaper"}
names = {r[0]: r[1] for r in csv.reader(open(f"{RAW}/oidv6-class-descriptions.csv", encoding="utf-8"))}
mids = {m for m, n in names.items() if n in WANT}
hit = {}
for r in csv.DictReader(open(f"{RAW}/test-annotations-human-imagelabels.csv", encoding="utf-8")):
    if r["Confidence"] == "1" and r["LabelName"] in mids:
        hit.setdefault(r["ImageID"], set()).add(names[r["LabelName"]])
rows = [r for r in csv.DictReader(open(f"{RAW}/test-images-with-rotation.csv", encoding="utf-8"))
        if r["ImageID"] in hit and r["License"] == OK and r.get("Rotation") in ("", "0.0", "0")]
os.makedirs(f"{OUT}/images", exist_ok=True)
s = requests.Session()
def get(r):
    p = f"{OUT}/images/{r['ImageID']}.jpg"
    if os.path.exists(p):
        return r, True
    try:
        x = s.get(IMAGE.format(r["ImageID"]), timeout=30); x.raise_for_status()
        if not x.content.startswith(b"\xff\xd8"):
            return r, False
        open(p, "wb").write(x.content); return r, True
    except requests.RequestException:
        return r, False
ok = 0
with open(f"{OUT}/meta.jsonl", "w", encoding="utf-8") as m, ThreadPoolExecutor(8) as pool:
    for r, good in pool.map(get, rows):
        if good:
            ok += 1
            m.write(json.dumps(dict(id=r["ImageID"], labels=sorted(hit[r["ImageID"]]), licence="CC-BY-2.0",
                                    attribution=f"\"{r['Title']}\" by {r['Author']} ({r['OriginalLandingURL']})")) + "\n")
print(len(rows), "candidates,", ok, "downloaded")
