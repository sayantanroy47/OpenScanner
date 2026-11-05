"""Which evidence is worth a phone's time: fan + model views, colour evidence, with only outlines that show a weak side rescued, at
most N offers, and fewer features. Five folds on the training split."""
import sys, os, pickle
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from s3lib import *
from select_fit import *
import evidence as E, fan as F

res = load("v3")
fan = pickle.load(open(os.path.join(CACHE, "fan_v3.pkl"), "rb"))
S = {s["id"]: s for s in s1lib.samples()}
for i, a in fan.items():
    res[i]["cands"] = [c for c in res[i]["cands"] if "ml_crop" in c["src"]] + a["rows"]
# coarse score of each offer: side support of the outline as offered
cf = os.path.join(CACHE, "coarse.pkl")
if os.path.exists(cf):
    coarse = pickle.load(open(cf, "rb"))
else:
    coarse = {}
    for i, r in res.items():
        if not r["ok"] or i not in fan or not r["cands"]:
            continue
        if min(fan[i]["cursup"]) >= F.WEAK:
            continue
        st = s1lib.shrink(s1lib.still(S[i])[0], 640)
        H, W = st.shape
        g = cv2.GaussianBlur(st.astype(np.float32), (0, 0), 1.2)
        v = []
        for c in r["cands"]:
            P = np.asarray(c["q0"]) * [W, H]
            s = F.side_support(g, P)
            v.append(sum(s) + min(s))
        coarse[i] = v
    pickle.dump(coarse, open(cf, "wb"))

tr = [i for i, r in res.items() if not r["held"]]
ids = np.array(tr); fold = np.random.default_rng(0).integers(0, 5, len(ids))
FEATS = {"all": list(range(12)), "no hist": [0, 1, 2, 3, 6, 7, 8, 9, 10, 11], "no hist pol inmar": [0, 1, 2, 3, 8, 9, 10, 11],
         "sup axis foc area border": [0, 1, 8, 9, 10, 11], "sup de axis foc area": [0, 1, 3, 8, 9, 10]}
SRC = {"fan", "ml_crop"}


def trimmed(r, i, N):
    c = r["cands"]
    if i not in coarse or coarse[i] is None:
        return []
    o = np.argsort(-np.array(coarse[i]))[:N]
    return [c[k] for k in o]


def fitw(ids_, idx, N):
    Fs = np.array([np.array(res[i]["cur"]["fC"])[idx] for i in ids_ if res[i]["ok"]])
    sd = Fs.std(0) + 1e-6
    X, y = [], []
    for i in ids_:
        r = res[i]
        if not r["ok"]:
            continue
        ec = r["cur"]["m"]["corner"]; fc = np.array(r["cur"]["fC"])[idx]
        for c in (trimmed(r, i, N) if i in coarse else r["cands"]):
            if far(c["q"], r["cur"]["q"]) < 0.015:
                continue
            e = c["m"]["corner"]
            if ec > 8 and e <= 5:
                X.append(np.array(c["fC"])[idx] - fc); y.append(1)
            elif ec <= 5 and e > max(8, ec + 3):
                X.append(np.array(c["fC"])[idx] - fc); y.append(0)
    return logistic(np.array(X) / sd, np.array(y)), sd


def pick(i, idx, w, sd, m, N):
    r = res[i]
    if not r["ok"]:
        return None, False
    cur = r["cur"]
    if i not in coarse:
        return cur["m"], False
    fc = np.array(cur["fC"])[idx] / sd
    best, bs = None, m
    for c in trimmed(r, i, N):
        if far(c["q"], cur["q"]) < 0.015:
            continue
        s = float(w @ (np.array(c["fC"])[idx] / sd - fc))
        if s > bs:
            best, bs = c, s
    return (best or cur)["m"], best is not None


if __name__ == "__main__":
    print("doubtful pages", len(coarse), "of", len(fan))
    if len(sys.argv) > 1:
        for i, r in res.items():
            if not r["ok"]:
                continue
            r["cur"]["fC"] = r["cur"]["fL"]
            for c in r["cands"]:
                c["fC"] = c["fL"]
    for name, idx in FEATS.items():
        if len(sys.argv) > 1 and name != "sup axis foc area border":
            continue
        for N in (3, 9):
            for m in (1.0, 2.0, 3.0, 4.0):
                got = {}
                for f in range(5):
                    a = list(ids[fold != f]); b = list(ids[fold == f])
                    w, sd = fitw(a, idx, N)
                    for i in b:
                        got[i] = pick(i, idx, w, sd, m, N)
                line = f"{name:>26} N={N} m={m}: "
                for st in "ms":
                    I = [i for i in tr if res[i]["ok"] and res[i]["set"] == st]
                    d = stats([got[i][0] for i in I], st)
                    fx, br = net(res, I, got)
                    line += f"{st} >2 {d['t2']:.1f} >4 {d['t4']:.1f} wrong {d['wrong']:.1f} (+{fx}/-{br}) n{sum(got[i][1] for i in I)} | "
                print(line, flush=True)
