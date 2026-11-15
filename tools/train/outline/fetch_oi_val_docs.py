"""S9: more fresh photographs of paper for evaluation only: Open Images *validation* images (human-verified labels Document, Paper,
Receipt, Letter, Menu, Handwriting, Brochure, Envelope, Newspaper, Book, Poster, Business card, Notebook), CC BY 2.0 only. No model here
has seen the validation split (every Open Images photo used in training came from the test split). Writes
D:/OpenScannerData/r4_S9/dl_oi_val/{images/*.jpg, meta.jsonl} with attribution."""
import csv, json, os
from concurrent.futures import ThreadPoolExecutor
import requests
OUT = "D:/OpenScannerData/r4_S9/dl_oi_val"
RAW = OUT + "/raw"
META = "https://storage.googleapis.com/openimages/2018_04/validation/validation-images-with-rotation.csv"
LABELS = "https://storage.googleapis.com/openimages/v5/validation-annotations-human-imagelabels.csv"
NAMES = "D:/OpenScannerData/detector/raw/openimages_test/oidv6-class-descriptions.csv"
IMAGE = "https://s3.amazonaws.com/open-images-dataset/validation/{}.jpg"
OK = "https://creativecommons.org/licenses/by/2.0/"
WANT = {"Document", "Paper", "Receipt", "Letter", "Menu", "Handwriting", "Brochure", "Envelope", "Newspaper"}
s = requests.Session()
for url in (META, LABELS):
    p = f"{RAW}/{url.rsplit('/', 1)[1]}"
    if not os.path.exists(p):
        x = s.get(url, timeout=120); x.raise_for_status(); open(p, "wb").write(x.content)
names = {r[0]: r[1] for r in csv.reader(open(NAMES, encoding="utf-8"))}
mids = {m for m, n in names.items() if n in WANT}
hit = {}
for r in csv.DictReader(open(f"{RAW}/validation-annotations-human-imagelabels.csv", encoding="utf-8")):
    if r["Confidence"] == "1" and r["LabelName"] in mids:
        hit.setdefault(r["ImageID"], set()).add(names[r["LabelName"]])
rows = [r for r in csv.DictReader(open(f"{RAW}/validation-images-with-rotation.csv", encoding="utf-8"))
        if r["ImageID"] in hit and r["License"] == OK and r.get("Rotation") in ("", "0.0", "0")]
os.makedirs(f"{OUT}/images", exist_ok=True)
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
