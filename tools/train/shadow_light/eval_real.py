import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Real pages (S6's labelled set, warped by their corners, no ground truth). Auto picks the look as shipped (S6 autonew.py).
# For every page whose look has a Shadows step, the look is run with: 'none' (no shadow step), 'cur' (today's pass), 'learn'
# (the model, then the rest of the look) and 'learn+cur' (the model, then today's pass).
# Per page: paper (median of 64-px block p90 luma), flat (std of those blocks over paper blocks: shadows left), dark_lift
# (mean luma gained, against 'none', by pixels 'none' renders darker than 80: dark printed areas washing out), dE_cur (mean
# CIEDE76 between this method and today's output: how much the page changed).
# Usage: eval_real.py <model> <out json> [ids...]
import json, numpy as np, cv2, common, fx, labels, autonew, light

SHADOWED = ['p040', 'p130', 'p184', 'p290', 'p280', 'p314', 'p468', 'p518', 'p045']
DARK = ['p430', 'p420', 'p294']  # S6's dark printed designs that option B washed out


def lab(im):
    return cv2.cvtColor(im, cv2.COLOR_RGB2LAB).astype(np.float32) * [100 / 255, 1, 1] - [0, 128, 128]


def blocks(y, s=64):
    h, w = y.shape
    return np.array([np.percentile(y[a:a + s, b:b + s], 90) for a in range(0, h - s + 1, s) for b in range(0, w - s + 1, s)])


def prepare(rgb):
    s = 1600 / max(rgb.shape[:2])
    return np.ascontiguousarray(cv2.resize(rgb, None, fx=s, fy=s, interpolation=cv2.INTER_CUBIC) if s > 1 else rgb)


if __name__ == '__main__':
    mp, outp = _s.argv[1], _s.argv[2]
    only = set(_s.argv[3:])
    model = light.load_model(mp)
    if _o.environ.get('SH1_GUARD'):
        light.GUARD = float(_o.environ['SH1_GUARD'])
    lib = fx.Lib(light.DLL_SH1)
    nat = light.NativeLight(lib)
    rows = []
    for key, lbl, rgb in labels.load_set():
        if only and key not in only:
            continue
        if key.startswith('wb_synth'):
            continue
        rgb = prepare(rgb)
        lk = autonew.auto_new(rgb)
        if not any(s[0] == 'shadows' for s in fx.plan_of(lk, {})):
            rows.append(dict(key=key, label=lbl, look=lk))
            continue
        outs = {}
        Ts = []
        for meth in ('none', 'cur', 'learn', 'learn+cur'):
            outs[meth] = light.look(lib, rgb, lk, shadow=meth, model=model, native=nat, out_T=Ts if meth == 'learn' else None)
        ys = {k: v.astype(np.float32) @ np.float32([.299, .587, .114]) for k, v in outs.items()}
        darkm = ys['none'] < 80
        lc = lab(outs['cur'])
        r = dict(key=key, label=lbl, look=lk, shadowed=key in SHADOWED, dark_design=key in DARK, t_p2=light.low_light(Ts[0]))
        for k in ('cur', 'learn', 'learn+cur', 'none'):
            b = blocks(ys[k])
            r[k] = dict(paper=float(np.median(b)), flat=float(b[b > 128].std()) if (b > 128).sum() > 3 else float('nan'),
                        dark_lift=float((ys[k] - ys['none'])[darkm].mean()) if darkm.sum() > 2000 else float('nan'),
                        dE_cur=float(np.sqrt(((lab(outs[k]) - lc) ** 2).sum(-1)).mean()))
        rows.append(r)
        print(f"{key:13s} {lbl:8s} {lk:12s} " + '  '.join(f"{k}: flat {r[k]['flat']:5.1f} lift {r[k]['dark_lift']:5.1f} dE {r[k]['dE_cur']:4.1f}" for k in ('cur', 'learn', 'learn+cur')), flush=True)
    json.dump(rows, open(outp, 'w'), indent=1)
    full = [r for r in rows if 'cur' in r]
    for name, sel in (('shadowed', [r for r in full if r['shadowed']]), ('dark designs', [r for r in full if r['dark_design']]),
                      ('unshadowed docs', [r for r in full if not r['shadowed'] and r['label'] == 'doc']),
                      ('colour', [r for r in full if r['label'] == 'colour']), ('receipt', [r for r in full if r['label'] == 'receipt']),
                      ('all', full)):
        if not sel:
            continue
        print(f"MEAN {name:16s} n={len(sel):3d} " + '  '.join(
            f"{k}: flat {np.nanmean([r[k]['flat'] for r in sel]):5.2f} lift {np.nanmean([r[k]['dark_lift'] for r in sel]):5.2f} dE {np.nanmean([r[k]['dE_cur'] for r in sel]):4.2f} paper {np.nanmean([r[k]['paper'] for r in sel]):5.1f}"
            for k in ('none', 'cur', 'learn', 'learn+cur')))
