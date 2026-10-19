# SPDX-License-Identifier: AGPL-3.0-or-later
"""No-page photographs from the Open Images test set (Google), each image under its own Flickr licence.

Only images whose listed licence is CC BY 2.0 are taken, and images labelled with anything that looks
like a page (paper, books, posters, screens, signs...) are left out. Each row keeps the author, title and
licence URL, because CC BY needs attribution per image and Google does not warrant the listed licence.

--theme surfaces writes a second set, openimages_surfaces: only images labelled with a surface a page is put down
on (desks, tables, floors, beds, worktops) or the things around it (mugs, pens), and none of the photos already in
openimages_negatives. These are the scenes the detector most often calls a page when there is none.
"""
import argparse
import csv
import json
import random
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import cv2
import numpy as np
import requests

from common import ROOT, Writer, download, raw_dir

META = "https://storage.googleapis.com/openimages/2018_04/test/test-images-with-rotation.csv"
LABELS = "https://storage.googleapis.com/openimages/v5/test-annotations-human-imagelabels.csv"
CLASSES = "https://storage.googleapis.com/openimages/v6/oidv6-class-descriptions.csv"
IMAGE = "https://s3.amazonaws.com/open-images-dataset/test/{}.jpg"
OK_LICENCE = "https://creativecommons.org/licenses/by/2.0/"
# Anything a page detector could reasonably call a page, or that holds one.
PAGE_LIKE = {
    "Book", "Paper", "Poster", "Whiteboard", "Blackboard", "Envelope", "Letter", "Document", "Menu",
    "Newspaper", "Magazine", "Notebook", "Calendar", "Picture frame", "Billboard", "Signage", "Sign",
    "Traffic sign", "Street sign", "Banner", "Laptop", "Computer monitor", "Television", "Tablet computer",
    "Mobile phone", "Display device", "Computer keyboard", "Box", "Cardboard", "Paper towel", "Toilet paper",
    "Ticket", "Label", "Receipt", "Text", "Handwriting", "Font", "Map", "Painting", "Photograph", "Card",
    "Business card", "Playing card", "Window", "Door", "Tile", "Flag", "Screenshot", "Brochure",
}
SURFACES = {
    "Desk", "Table", "Countertop", "Kitchen", "Coffee table", "Tablecloth", "Office supplies", "Wood", "Hardwood",
    "Floor", "Flooring", "Laminate flooring", "Wood stain", "Plywood", "Kitchen & dining room table", "Furniture",
    "Cutting board", "Bed", "Couch", "Carpet", "Textile", "Linens", "Room", "Interior design", "Pen", "Mug",
    "Coffee cup", "Tableware", "Plate", "Office chair", "Nightstand", "End table", "Shelf", "Drawer",
    "Chest of drawers", "Bench", "Glass", "Lamp", "Concrete", "Granite",
}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--count", type=int, default=12000)
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--workers", type=int, default=12)
    ap.add_argument("--theme", choices=("any", "surfaces"), default="any")
    args = ap.parse_args()
    raw = raw_dir("openimages_test")
    meta = download(META, raw / "test-images-with-rotation.csv")
    labels = download(LABELS, raw / "test-annotations-human-imagelabels.csv")
    classes = download(CLASSES, raw / "oidv6-class-descriptions.csv")

    names = {r[0]: r[1] for r in csv.reader(open(classes, encoding="utf-8"))}
    bad_mids = {m for m, n in names.items() if n in PAGE_LIKE}
    surface_mids = {m for m, n in names.items() if n in SURFACES}
    excluded, surfaces = set(), set()
    with open(labels, encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if r["Confidence"] == "1" and r["LabelName"] in bad_mids:
                excluded.add(r["ImageID"])
            if r["Confidence"] == "1" and r["LabelName"] in surface_mids:
                surfaces.add(r["ImageID"])
    # Photographs found by eye to show paper their labels do not mention (see the file's header).
    paper = Path(__file__).with_name("openimages_paper_in_view.txt").read_text(encoding="utf-8").splitlines()
    excluded |= {line for line in paper if line and not line.startswith("#")}
    if args.theme == "surfaces":
        taken = ROOT / "sets" / "openimages_negatives" / "labels.jsonl"  # rows' files are images/oi_<ImageID>.jpg
        excluded |= {json.loads(line)["file"][len("images/oi_"):-len(".jpg")]
                     for line in taken.read_text(encoding="utf-8").splitlines()}
    with open(meta, encoding="utf-8") as f:
        rows = [r for r in csv.DictReader(f)
                if r["License"] == OK_LICENCE and r["ImageID"] not in excluded and r.get("Rotation") in ("", "0.0", "0")
                and (args.theme == "any" or r["ImageID"] in surfaces)]
    random.Random(args.seed).shuffle(rows)
    print(f"openimages: {len(rows)} candidates after licence and page-like filters ({len(excluded)} excluded by label)")

    name = "openimages_negatives" if args.theme == "any" else "openimages_surfaces"
    out = Writer(name)
    kept = failed = 0
    session = requests.Session()
    kept = sum(1 for r in rows if out.has("oi_" + r["ImageID"]))
    todo = [r for r in rows if not out.has("oi_" + r["ImageID"])]

    def fetch(r):
        try:
            resp = session.get(IMAGE.format(r["ImageID"]), timeout=30)
            resp.raise_for_status()
            return r, resp.content
        except requests.RequestException:
            return r, None

    with ThreadPoolExecutor(args.workers) as pool:
        for start in range(0, len(todo), 256):
            if kept >= args.count:
                break
            for r, data in pool.map(fetch, todo[start:start + 256]):
                if kept >= args.count:
                    break
                img = cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR) if data else None
                if img is None:
                    failed += 1
                    continue
                attribution = f"\"{r['Title']}\" by {r['Author']} ({r['OriginalLandingURL']}), {r['License']}, resized"
                out.add("oi_" + r["ImageID"], img, None, "CC-BY-2.0", attribution, r["OriginalLandingURL"])
                kept += 1
                if kept % 500 == 0:
                    print(f"openimages: {kept}", flush=True)
    out.close()
    print(f"{name}: kept {kept}, failed {failed}")


if __name__ == "__main__":
    main()
