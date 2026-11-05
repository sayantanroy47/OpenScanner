"""Extracts every 6th SmartDoc ch1 frame at full 1920x1080 from frames.tar.gz, with its corner label (fractions)."""
import json, os, tarfile
SETS = "D:/OpenScannerData/detector/sets/smartdoc15_ch1/labels.jsonl"
TAR = "D:/OpenScannerData/detector/raw/smartdoc15_ch1/frames.tar.gz"
OUT = "D:/OpenScannerData/s1_cache/smartdoc"
STEP = 6

def main():
    os.makedirs(OUT, exist_ok=True)
    rows = [json.loads(l) for l in open(SETS)]
    want = {}
    for r in rows:
        if not r.get("present"):
            continue
        # images/smartdoc_background01_datasheet001_frame_0001.jpg
        stem = os.path.basename(r["file"])[len("smartdoc_"):-4]
        bg, doc, _, num = stem.split("_")
        if int(num) % STEP != 1:
            continue
        want[f"{bg}/{doc}/frame_{num}.jpeg"] = (stem, r["corners"])
    print("wanted", len(want), flush=True)
    labels = []
    with tarfile.open(TAR, "r|gz") as tf:
        for m in tf:
            if m.name in want:
                stem, c = want[m.name]
                data = tf.extractfile(m).read()
                with open(os.path.join(OUT, stem + ".jpg"), "wb") as f:
                    f.write(data)
                labels.append({"file": stem + ".jpg", "corners": c})
    with open(os.path.join(OUT, "labels.jsonl"), "w") as f:
        for l in labels:
            f.write(json.dumps(l) + "\n")
    print("extracted", len(labels))

main()
