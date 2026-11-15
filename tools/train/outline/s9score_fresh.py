"""S9: end-to-end metrics on the hand-checked fresh photos (set "f"), same rules as s8score. <harness.jsonl> [--rows out.json]"""
import json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from s8score import score
G = "D:/OpenScannerData/r4_S9/fresh/set"
gt = json.load(open(f"{G}/fresh_gt.json")); sizes = json.load(open(f"{G}/sizes.json"))
rows = [json.loads(l) for l in open(sys.argv[1]) if l.strip()]
for r in rows:
    r["w"], r["h"], r["fw"], r["fh"] = sizes[r["id"]]
sc = score(rows, gt, "none")
R = list(sc.values()); n = len(R)
F = [r for r in R if not r["none"]]
c = np.array([r["corner"] for r in F]); t = np.array([r["tilt"] for r in F])
print(f"fresh n={n} none={n - len(F)} WRONG {np.mean([r['wrong'] for r in R]) * 100:.1f}% | corner p50 {np.percentile(c, 50):.2f} "
      f"p90 {np.percentile(c, 90):.2f} >2% {np.mean(c > 2) * 100:.1f} >8% {np.mean(c > 8) * 100:.1f} | tilt >2 {np.mean(t > 2) * 100:.1f} "
      f">4 {np.mean(t > 4) * 100:.1f} | flagged of wrong {np.mean([r['doubtful'] for r in R if r['wrong']]) * 100:.0f}%")
if "--rows" in sys.argv:
    json.dump(sc, open(sys.argv[sys.argv.index("--rows") + 1], "w"))
