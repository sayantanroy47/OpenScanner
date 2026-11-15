"""S9: Open Images *train* images with human-verified paper labels, CC BY 2.0, upright; the train split was never used by any model
here (all Open Images photos used in training came from the test split). Writes candidates.tsv (id, labels, url, attribution)."""
import csv, sys
RAW = "D:/OpenScannerData/r4_S9/dl_oi_train/raw"
NAMES = "D:/OpenScannerData/detector/raw/openimages_test/oidv6-class-descriptions.csv"
WANT = {"Document", "Paper", "Receipt", "Letter", "Menu", "Handwriting", "Brochure", "Envelope", "Newspaper"}
names = {r[0]: r[1] for r in csv.reader(open(NAMES, encoding="utf-8"))}
mids = {m for m, n in names.items() if n in WANT}
hit = {}
with open(f"{RAW}/oidv6-train-annotations-human-imagelabels.csv", encoding="utf-8") as f:
    for r in csv.reader(f):
        if r[2] in mids and r[3] == "1":
            hit.setdefault(r[0], set()).add(names[r[2]])
print(len(hit), "labelled images", file=sys.stderr)
OK = "https://creativecommons.org/licenses/by/2.0/"
n = 0
with open(f"{RAW}/oidv6-train-images-with-labels-with-rotation.csv", encoding="utf-8") as f, \
        open("D:/OpenScannerData/r4_S9/dl_oi_train/candidates.tsv", "w", encoding="utf-8") as out:
    rd = csv.DictReader(f)
    for r in rd:
        if r["ImageID"] in hit and r["License"] == OK and r.get("Rotation") in ("", "0.0", "0"):
            att = f"\"{r['Title']}\" by {r['Author']} ({r['OriginalLandingURL']})".replace("\t", " ")
            out.write("\t".join([r["ImageID"], ",".join(sorted(hit[r["ImageID"]])), r["OriginalURL"], att]) + "\n")
            n += 1
print(n, "candidates", file=sys.stderr)
