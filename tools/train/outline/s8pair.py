"""S8: paired comparison of two scored runs (rows.json): pages that got better / worse on wrong, tilt > 2, tilt > 4, per set."""
import json, sys
a, b = json.load(open(sys.argv[1])), json.load(open(sys.argv[2]))
for st in sorted({v["set"] for v in a.values()}):
    K = [k for k in a if a[k]["set"] == st and k in b]
    out = []
    for name, f in (("wrong", lambda r: r["wrong"]), ("tilt>2", lambda r: r.get("tilt", 99) > 2), ("tilt>4", lambda r: r.get("tilt", 99) > 4)):
        better = sum(f(a[k]) and not f(b[k]) for k in K); worse = sum(not f(a[k]) and f(b[k]) for k in K)
        out.append(f"{name}: {better} better / {worse} worse")
    print(st, len(K), " | ".join(out))
