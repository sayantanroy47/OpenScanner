"""S4: paired comparison of two s4chain result files on the same photographs (S1's metrics; no page counted as failed).
python -I compare.py <base> <cand> [more cands...]"""
import os, sys, pickle, json
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(r"C:/Users/Sayantan/AppData/Local/Temp/claude/B--Github-Projects-OpenScanner-OpenScanner/5515221f-7c5c-49ef-ac53-66d1267a299c/scratchpad/audit", "S3-work"))
import numpy as np
from s3lib import paired


def load(n):
    return pickle.load(open(os.path.join(HERE, "results", n + ".pkl"), "rb"))


def summary(rows):
    n = len(rows)
    ok = [r["m"] for r in rows if r["m"] is not None]
    c = np.array([m["corner"] for m in ok]); t = np.array([m["tilt"] for m in ok])
    a = np.array([m["aspect"] for m in ok if "aspect" in m])
    k = np.array([m["keystone"] for m in ok])
    fail = n - len(ok)
    return dict(n=n, nopage=100 * fail / n, c50=float(np.median(c)), c90=float(np.percentile(c, 90)),
                t1=100 * (np.sum(t > 1) + fail) / n, t2=100 * (np.sum(t > 2) + fail) / n, t4=100 * (np.sum(t > 4) + fail) / n,
                wrong=100 * (np.sum(c > 8) + fail) / n, a50=float(np.median(a)) if len(a) else None,
                a90=float(np.percentile(a, 90)) if len(a) else None, ks50=float(np.median(k)))


def table(base, cands, out=None):
    B = load(base)
    res = {}
    for cand in cands:
        C = load(cand)
        for st in "ms":
            ids = sorted(k for k in B if B[k]["set"] == st and k in C)
            a = [B[k]["m"] for k in ids]; b = [C[k]["m"] for k in ids]
            sa, sb = summary([B[k] for k in ids]), summary([C[k] for k in ids])
            cis = {}
            for key, th in (("tilt", 1), ("tilt", 2), ("tilt", 4), ("corner", 8)):
                cis[f"{key}>{th}"] = [round(v, 2) for v in paired(a, b, key, th)]
            res[f"{cand}/{st}"] = dict(base=sa, cand=sb, ci=cis)
            print(f"== {base} -> {cand}  set {st} (n={len(ids)})")
            for nm, s in ((base, sa), (cand, sb)):
                print(f"  {nm:>22} nopage {s['nopage']:.1f} corner {s['c50']:.2f}/{s['c90']:.2f} >1 {s['t1']:.1f} >2 {s['t2']:.1f} >4 {s['t4']:.1f} wrong {s['wrong']:.1f} aspect {s['a50']:.2f}/{s['a90']:.2f} keystone {s['ks50']:.2f}")
            for k2, v in cis.items():
                print(f"     {k2}: {v[0]:.1f} -> {v[1]:.1f}  CI [{v[2]:+.1f}, {v[3]:+.1f}]  fixed {v[4]} broken {v[5]}")
    if out:
        json.dump(res, open(os.path.join(HERE, "results", out), "w"), indent=1)
    return res


if __name__ == "__main__":
    table(sys.argv[1], sys.argv[2:], out=f"cmp_{sys.argv[1]}__{'_'.join(sys.argv[2:])}.json"[:120])
