"""S9: downloads a fixed random sample of candidates.tsv (Open Images train, CC BY 2.0) for evaluation only; meta.jsonl keeps attribution."""
import json, os, random
from concurrent.futures import ThreadPoolExecutor
import requests
OUT = "D:/OpenScannerData/r4_S9/dl_oi_train"
IMAGE = "https://s3.amazonaws.com/open-images-dataset/train/{}.jpg"
QUOTA = {"Document": 431, "Receipt": 1000, "Letter": 800, "Paper": 600, "Menu": 300}
rows = [l.rstrip("\n").split("\t") for l in open(f"{OUT}/candidates.tsv", encoding="utf-8")]
random.Random(9).shuffle(rows)
pick, seen = [], set()
for lab, n in QUOTA.items():
    got = [r for r in rows if lab in r[1].split(",") and r[0] not in seen][:n]
    seen.update(r[0] for r in got); pick += got
os.makedirs(f"{OUT}/images", exist_ok=True)
s = requests.Session()
def get(r):
    p = f"{OUT}/images/{r[0]}.jpg"
    if os.path.exists(p): return r, True
    for url in (IMAGE.format(r[0]), r[2]):  # the CVDF copy, else the photographer's original on Flickr
        try:
            x = s.get(url, timeout=60)
            if x.status_code != 200 or not x.content.startswith(bytes([255, 216])): continue
            open(p, "wb").write(x.content); return r, True
        except requests.RequestException:
            continue
    return r, False
ok = 0
with open(f"{OUT}/meta.jsonl", "w", encoding="utf-8") as m, ThreadPoolExecutor(8) as pool:
    for r, good in pool.map(get, pick):
        if good:
            ok += 1
            m.write(json.dumps(dict(id=r[0], labels=r[1].split(","), licence="CC-BY-2.0", attribution=r[3])) + "\n")
print(len(pick), "picked,", ok, "downloaded")
