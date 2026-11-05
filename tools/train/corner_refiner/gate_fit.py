"""Fixed constants for the shipped gate: z-score means/stds and the 10 %-of-good-pages threshold, with and without presence."""
import os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from gate import auc
z = np.load("results/gate_redet.npz"); F, bad, sets = z["F"], z["bad"], z["sets"]
cols = {"presence": 0, "cnn_move": 1, "support": 3, "support_min": 4}
sign = {"presence": -1, "cnn_move": 1, "support": -1, "support_min": -1}
for use in (["cnn_move", "support", "support_min", "presence"], ["cnn_move", "support", "support_min"]):
    mu = {k: float(F[:, cols[k]].mean()) for k in use}; sd = {k: float(F[:, cols[k]].std()) for k in use}
    sc = np.mean([sign[k] * (F[:, cols[k]] - mu[k]) / sd[k] for k in use], 0)
    thr = float(np.quantile(sc[~bad], 0.9))
    print(use, "AUC %.3f" % auc(sc, bad), "thr %.4f" % thr, "catch %.1f %%" % (np.mean(sc[bad] > thr) * 100),
          "m %.1f s %.1f" % (np.mean(sc[bad & (sets == 'm')] > thr) * 100, np.mean(sc[bad & (sets == 's')] > thr) * 100))
    print("  mu", {k: round(v, 5) for k, v in mu.items()}, "sd", {k: round(v, 5) for k, v in sd.items()})
