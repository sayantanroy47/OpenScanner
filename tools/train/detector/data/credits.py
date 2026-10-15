# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes the attribution for a detector trained on the prepared sets (CC BY needs it; docs/models.md).

Outputs, from the same labels.jsonl rows the training read:
  <assets>/<model>.credits.tsv   shipped beside the model: one line per photograph for sets licensed per photo
                                 (Open Images: author, title, link, licence), one line per set otherwise
  tools/licenses/vendored.json   one Licences-screen entry per set (group "training-data"), replacing the previous
                                 training-data entries and keeping every other entry as it was

Usage: python credits.py <model id, e.g. page_corners_v2> <assets dir>
Then run tools/licenses/generate-licenses.ps1 so the Licences screen picks the entries up.
"""
import json
import sys
from pathlib import Path

from common import ROOT

REPO = Path(__file__).resolve().parents[4]
VENDORED = REPO / "tools" / "licenses" / "vendored.json"
LICENCES = {
    "CC-BY-4.0": ("CC-BY-4.0", "Creative Commons Attribution 4.0 International", "https://creativecommons.org/licenses/by/4.0/"),
    "CC-BY-2.0": ("CC-BY-2.0", "Creative Commons Attribution 2.0 Generic", "https://creativecommons.org/licenses/by/2.0/"),
    "MIT": ("MIT", "MIT License", "https://opensource.org/license/mit"),
    "PD": (None, "Public Domain (as published on Roboflow Universe)", "https://creativecommons.org/publicdomain/zero/1.0/"),
}
SETS = {  # title and home of the sets that are not one-per-project Roboflow sets
    "smartdoc15_ch1": ("SmartDoc 2015 Challenge 1 (Burie, Chazalon, Coustaty et al., ICDAR 2015)", "https://doi.org/10.5281/zenodo.1230217"),
    "mendeley_corners": ("A New Image Dataset for Document Corner Localization (S. Dizaj, Mendeley Data)", "https://doi.org/10.17632/x3nm4cxr83.3"),
    "cord": ("CORD: A Consolidated Receipt Dataset (Park et al., NAVER Clova)", "https://github.com/clovaai/cord"),
    "openimages_negatives": ("Open Images (Google), photographs with no page in them", "https://storage.googleapis.com/openimages/web/index.html"),
    "openimages_surfaces": ("Open Images (Google), desks, tables and floors with no page on them", "https://storage.googleapis.com/openimages/web/index.html"),
}
PER_PHOTO = ("openimages_negatives", "openimages_surfaces")  # each photograph under its own Flickr licence


def main():
    model, assets = sys.argv[1], Path(sys.argv[2])
    sets = sorted(p for p in (ROOT / "sets").iterdir() if (p / "labels.jsonl").exists())
    lines = ["# Photographs used to train " + model + ". One line per photograph where the licence is per photograph,",
             "# one per set otherwise. Columns: set, licence, count, attribution, link."]
    entries = []
    for d in sets:
        rows = [json.loads(line) for line in (d / "labels.jsonl").read_text(encoding="utf-8").splitlines()]
        licence = rows[0]["licence"]
        if d.name in SETS:
            title, home = SETS[d.name]
        else:  # roboflow__<workspace>__<project>
            _, workspace, project = d.name.split("__")
            title = f"{project} by {workspace} (Roboflow Universe)"
            home = rows[0]["origin"]
        if d.name in PER_PHOTO:
            for r in rows:
                lines.append("\t".join([d.name, r["licence"], "1", r["attribution"], r["origin"]]))
        else:
            lines.append("\t".join([d.name, licence, str(len(rows)), rows[0]["attribution"], home]))
        lid, lname, lurl = LICENCES[licence]
        entries.append({
            "group": "training-data",
            "name": d.name,
            "version": model,
            "title": f"{title}, {len(rows)} photographs used to train the page detector",
            "scm": home,
            "licences": [{"id": lid, "name": lname, "url": lurl}],
        })
    out = assets / f"{model}.credits.tsv"
    out.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    kept = [e for e in json.loads(VENDORED.read_text(encoding="utf-8")) if e.get("group") != "training-data"]
    VENDORED.write_text(json.dumps(kept + entries, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
    print(f"{out}: {len(lines) - 2} lines; {VENDORED}: {len(kept)} kept + {len(entries)} training-data entries")


if __name__ == "__main__":
    main()
