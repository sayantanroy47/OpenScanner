"""S8: the page-mask host-test fixtures' golden numbers (MlPageMaskTest, labels.csv) for the shipped mask, from the Python reference of
the judge (tools/train/page_mask/judge_ref.py: the Kotlin box shrink, MaskQuad, the soft Dice), on the fixtures' own 640-px stills.
python -I s8fixtures.py <mask.onnx> <fixtures dir>"""
import os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "page_mask"))
import cv2
import judge_ref as J

J.SEG = sys.argv[1]
J.V3 = os.path.join(HERE, "..", "..", "..", "engine/imaging/ml/src/main/assets/models/detector/page_corners_v3.onnx")
d = sys.argv[2]
lines = open(os.path.join(d, "labels.csv"), encoding="utf-8").read().splitlines()
head = [l for l in lines if l.startswith("#")]
head[1] = "# Golden numbers from tools/train/outline/s8fixtures.py (judge_ref.py's judge) for page_mask_v2. Columns: file, presence, fit quad (8), head quad (8), regressor quad (8), dice fit, dice head, dice reg, pick"
rows = [l for l in lines if not l.startswith("#")]
judge = J.Judge()
f8 = lambda q: ",".join("" if q is None else "%.6f" % v for v in (q.ravel() if q is not None else [None] * 8))
out = head + [rows[0]]
for r in rows[1:]:
    if not r.strip():
        continue
    name = r.split(",")[0]
    img = cv2.imread(os.path.join(d, name), cv2.IMREAD_GRAYSCALE)
    x = judge(img)
    dc = x["dice"]
    out.append(",".join([name, "%.6f" % x["p"], f8(x["fit"]), f8(x["head"]), f8(x["reg"]),
                         "%.6f" % dc["fit"] if "fit" in dc else "", "%.6f" % dc["head"] if "head" in dc else "",
                         "%.6f" % dc["reg"] if "reg" in dc else "", x["pick"] or ""]))
    print(name, x["pick"], {k: round(v, 4) for k, v in dc.items()})
open(os.path.join(d, "labels.csv"), "w", newline="\n", encoding="utf-8").write("\n".join(out) + "\n")
