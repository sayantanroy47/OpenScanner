import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Ground-truth check on the held-out synthetic pages (evalset.py) and S6's four pages (synth.py).
# The reference is the same look, without its shadow step, on the same page shot under flat light with the same camera noise:
# the look as it would come out if there had been no shadow. Per page and method:
#   dE_all / dE_shadow / dE_lit / dE_edge (ring along the shadow's edge: halos) / dE_dark (inside dark printed designs) /
#   dE_col (coloured marks and photos), lift_dark (L* gained inside dark designs: > 0 is washing out),
#   flat (std of output luma on bare paper; reference's own value in flat_ref).
# Usage: eval_synth.py <model .pt|.onnx> [look] [out json]
import json, numpy as np, cv2, common, fx, light, synth

EV = common.DATA + '/eval'


def lab(im):
    return cv2.cvtColor(im, cv2.COLOR_RGB2LAB).astype(np.float32) * [100 / 255, 1, 1] - [0, 128, 128]


def masks(page, L):
    """page float 0-1 (h, w, 3) clean, L lighting (h, w, 3)."""
    h, w = page.shape[:2]
    y = page @ np.float32([.299, .587, .114])
    T = L @ np.float32([.299, .587, .114])
    T = T / np.percentile(T, 99)
    hi = np.percentile(y, 90)
    content = (y < hi - 0.08).astype(np.uint8)
    k = max(3, w // 200) | 1
    paper = (cv2.dilate(content, np.ones((k, k), np.uint8)) == 0)
    sh = (T < 0.8).astype(np.uint8)
    e = max(5, w // 100) | 1
    edge = (cv2.dilate(sh, np.ones((e, e), np.uint8)) > 0) & (cv2.erode(sh, np.ones((e, e), np.uint8)) == 0)
    dark = cv2.erode((y < 0.35).astype(np.uint8), np.ones((7, 7), np.uint8)) > 0
    hsv = cv2.cvtColor((page * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)
    col = (hsv[..., 1] > 80) & (hsv[..., 2] > 60)
    return dict(paper=paper, shadow=sh > 0, lit=T > 0.95, edge=edge, dark=dark, col=col)


def metrics(out, ref, m):
    lo, lr = lab(out), lab(ref)
    de = np.sqrt(((lo - lr) ** 2).sum(-1))
    r = {}
    for k in ('shadow', 'lit', 'edge', 'dark', 'col'):
        r['dE_' + k] = float(de[m[k]].mean()) if m[k].sum() > 500 else float('nan')
    r['dE_all'] = float(de.mean())
    r['lift_dark'] = float((lo[..., 0] - lr[..., 0])[m['dark']].mean()) if m['dark'].sum() > 500 else float('nan')
    y = out.astype(np.float32) @ np.float32([.299, .587, .114])
    yr = ref.astype(np.float32) @ np.float32([.299, .587, .114])
    r['flat'] = float(y[m['paper']].std()) if m['paper'].sum() > 500 else float('nan')
    r['flat_ref'] = float(yr[m['paper']].std()) if m['paper'].sum() > 500 else float('nan')
    return r


def pages():
    for e in json.load(open(EV + '/index.json')):
        n = e['name']
        page = cv2.imread(f'{EV}/{n}_page.png')[..., ::-1].astype(np.float32) / 255
        cap = np.ascontiguousarray(cv2.imread(f'{EV}/{n}_cap.png')[..., ::-1])
        flat = np.ascontiguousarray(cv2.imread(f'{EV}/{n}_flat.png')[..., ::-1])
        L = cv2.resize(np.load(f'{EV}/{n}_L.npy').astype(np.float32), (page.shape[1], page.shape[0]), interpolation=cv2.INTER_LINEAR)
        yield n, e['group'], page, L, cap, flat
    # S6's four pages: same lighting model as S6 measured (msynth.py)
    for i, (kind, pk) in enumerate([('hand', 'p420'), ('gutter', 'p294'), ('both', 'p256'), ('none', 'p270')]):
        import labels
        if i == 0:
            data = {k: r for k, l, r in labels.load_set()}
        page, text, col = synth.clean_page(1700, 2400, seed=i, photo=data[pk])
        L = synth.lighting(page.shape[1], page.shape[0], i, kind)
        cap = synth.capture(page, L, i)
        flat = synth.capture(page, np.ones_like(L) * L.max(axis=(0, 1)), i)
        yield f's6_{kind}', 's6', page.astype(np.float32) / 255, L, cap, flat


if __name__ == '__main__':
    mp = _s.argv[1]
    lk = _s.argv[2] if len(_s.argv) > 2 else 'magic_color'
    outp = _s.argv[3] if len(_s.argv) > 3 else None
    model = light.load_model(mp)
    if _o.environ.get('SH1_GUARD'):
        light.GUARD = float(_o.environ['SH1_GUARD'])
    lib = fx.Lib(common.DLL_CUR)
    methods = ['orig', 'cur', 'learn', 'learn+cur']
    rows = []
    for n, g, page, L, cap, flat in pages():
        m = masks(page, L)
        ref = light.look(lib, flat, lk, shadow='none')
        r = dict(name=n, group=g)
        Ts = []
        for meth in methods:
            out = cap if meth == 'orig' else light.look(lib, cap, lk, shadow=meth, model=model, out_T=Ts if meth == 'learn' else None)
            r[meth] = metrics(out, ref, m)
        r['t_p2'] = light.low_light(Ts[0]) if Ts else None
        rows.append(r)
        print(n.ljust(18), '  '.join(f"{meth}: sh {r[meth]['dE_shadow']:5.1f} dk {r[meth]['dE_dark']:5.1f} lift {r[meth]['lift_dark']:5.1f} flat {r[meth]['flat']:5.1f}" for meth in methods[1:]), flush=True)
    keys = ['dE_all', 'dE_shadow', 'dE_lit', 'dE_edge', 'dE_dark', 'dE_col', 'lift_dark', 'flat', 'flat_ref']
    print('\nmeans by group (look', lk + ')')
    summary = {}
    for g in sorted(set(r['group'] for r in rows)) + ['ALL']:
        sel = [r for r in rows if g == 'ALL' or r['group'] == g]
        for meth in methods:
            vals = {k: float(np.nanmean([r[meth][k] for r in sel])) if any(np.isfinite(r[meth][k]) for r in sel) else float('nan') for k in keys}
            summary[f'{g}/{meth}'] = vals
            print(f'{g:14s} {meth:10s}', ' '.join(f'{k}={v:5.1f}' for k, v in vals.items()))
    if outp:
        json.dump(dict(rows=rows, summary=summary), open(outp, 'w'), indent=1)
