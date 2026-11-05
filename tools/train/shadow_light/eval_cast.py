import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# SH1 round 2: colour casts, blobs, rims and grain, today vs shipped (v0) vs candidates, on the synthetic set (ground truth)
# and S6's real pages. Paper chroma = mean |a*| and |b*| over paper pixels; blob = 98th percentile of the mean chroma of
# 32-px paper blocks; rim = mean signed L* (output - reference) on paper 3..40 px outside large dark objects (synthetic);
# grain = std of the output's fine luminance detail (Y - Gaussian(2 px)) on paper inside the shadow (synthetic).
# Usage: eval_cast.py <model> <out json> <modes,> [real|synth|both]
import json, numpy as np, cv2, common, fx, labels, autonew, light, relight2, eval_synth

mp, outp, modes = _s.argv[1], _s.argv[2], _s.argv[3].split(',')
which = _s.argv[4] if len(_s.argv) > 4 else 'both'
model = light.load_model(mp)
lib = fx.Lib(light.DLL_SH1)


def lab(im):
    return cv2.cvtColor(im, cv2.COLOR_RGB2LAB).astype(np.float32) * [100 / 255, 1, 1] - [0, 128, 128]


def chroma_stats(out, paper):
    lo = lab(out)
    a, b = np.abs(lo[..., 1]), np.abs(lo[..., 2])
    r = dict(pa=float(a[paper].mean()), pb=float(b[paper].mean()))
    c = np.hypot(lo[..., 1], lo[..., 2])
    h, w = paper.shape
    bl = []
    for y in range(0, h - 31, 32):
        for x in range(0, w - 31, 32):
            m = paper[y:y + 32, x:x + 32]
            if m.mean() > 0.5:
                bl.append(c[y:y + 32, x:x + 32][m].mean())
    r['blob'] = float(np.percentile(bl, 98)) if bl else float('nan')
    return r


def real_paper(rgb):
    y = rgb.astype(np.float32) @ np.float32([.299, .587, .114])
    k = max(15, min(y.shape) // 25) | 1
    bg = cv2.blur(cv2.erode(cv2.dilate(y, np.ones((k, k))), np.ones((k, k))), (k, k))
    ink = ((y < 0.85 * bg) | (bg < 40)).astype(np.uint8)
    return cv2.dilate(ink, np.ones((7, 7), np.uint8)) == 0


rows = []
if which in ('synth', 'both'):
    for n, g, page, L, cap, flat in eval_synth.pages():
        m = eval_synth.masks(page, L)
        ref = light.look(lib, flat, 'magic_color', shadow='none')
        y = page @ np.float32([.299, .587, .114])
        dark = cv2.morphologyEx((y < 0.35).astype(np.uint8), cv2.MORPH_OPEN, np.ones((15, 15), np.uint8))
        ring = (cv2.dilate(dark, np.ones((81, 81), np.uint8)) > 0) & (cv2.dilate(dark, np.ones((7, 7), np.uint8)) == 0) & m['paper']
        r = dict(name=n, group=g, kind='synth')
        for md in modes:
            out = relight2.look(lib, cap, 'magic_color', md, model)
            st = eval_synth.metrics(out, ref, m)
            st.update(chroma_stats(out, m['paper']))
            lr, lo = lab(ref), lab(out)
            st['rim'] = float((lo[..., 0] - lr[..., 0])[ring].mean()) if ring.sum() > 500 else float('nan')
            st['rim_abs'] = float(np.abs(lo[..., 0] - lr[..., 0])[ring].mean()) if ring.sum() > 500 else float('nan')
            yo = out.astype(np.float32) @ np.float32([.299, .587, .114])
            hf = yo - cv2.GaussianBlur(yo, (0, 0), 2)
            sp = m['paper'] & m['shadow']
            st['grain'] = float(hf[sp].std()) if sp.sum() > 500 else float('nan')
            r[md] = st
        rows.append(r)
        print(n.ljust(18), '  '.join(f"{md}: sh {r[md]['dE_shadow']:5.1f} flat {r[md]['flat']:5.1f} pa {r[md]['pa']:4.1f} pb {r[md]['pb']:4.1f} blob {r[md]['blob']:5.1f} rim {r[md]['rim']:5.1f} grain {r[md]['grain']:4.1f}" for md in modes), flush=True)
if which in ('real', 'both'):
    keep = set(_s.argv[5].split(',')) if len(_s.argv) > 5 else None
    for key, lbl, rgb in labels.load_set():
        if key.startswith('wb_synth') or (keep and key not in keep):
            continue
        s = 1600 / max(rgb.shape[:2])
        rgb = np.ascontiguousarray(cv2.resize(rgb, None, fx=s, fy=s, interpolation=cv2.INTER_CUBIC) if s > 1 else rgb)
        lk = autonew.auto_new(rgb)
        if lk not in ('magic_color', 'lighten'):
            continue
        T = model(light.lighting_input(rgb))
        if not light.has_shadow(T, 0.75):
            continue  # the model does not run: every mode is today's output
        paper = real_paper(rgb)
        r = dict(name=key, group=lbl, kind='real', shadowed=key in ('p040', 'p130', 'p184', 'p290', 'p280', 'p314', 'p468', 'p518', 'p045'))
        outs = {md: relight2.look(lib, rgb, lk, md, model) for md in modes}
        lc = lab(outs['cur'])
        for md in modes:
            st = chroma_stats(outs[md], paper)
            yo = outs[md].astype(np.float32) @ np.float32([.299, .587, .114])
            b = np.array([np.percentile(yo[a:a + 64, c:c + 64], 90) for a in range(0, yo.shape[0] - 63, 64) for c in range(0, yo.shape[1] - 63, 64)])
            st['flat'] = float(b[b > 128].std()) if (b > 128).sum() > 3 else float('nan')
            st['dE_cur'] = float(np.sqrt(((lab(outs[md]) - lc) ** 2).sum(-1)).mean())
            r[md] = st
        rows.append(r)
        print(key.ljust(14), lbl.ljust(8), '  '.join(f"{md}: pa {r[md]['pa']:4.1f} pb {r[md]['pb']:4.1f} blob {r[md]['blob']:5.1f} flat {r[md]['flat']:5.1f} dE {r[md]['dE_cur']:4.1f}" for md in modes), flush=True)
json.dump(rows, open(outp, 'w'), indent=1)
keys_s = ['dE_all', 'dE_shadow', 'dE_edge', 'dE_dark', 'dE_col', 'flat', 'pa', 'pb', 'blob', 'rim', 'rim_abs', 'grain']
keys_r = ['pa', 'pb', 'blob', 'flat', 'dE_cur']
for kind, keys in (('synth', keys_s), ('real', keys_r)):
    sets = [('all', lambda r: True)] + ([('shadowed', lambda r: r['shadowed']), ('model-ran unshadowed', lambda r: not r['shadowed'])] if kind == 'real' else
                                         [(g, (lambda gg: lambda r: r['group'] == gg)(g)) for g in sorted(set(r['group'] for r in rows if r['kind'] == 'synth'))])
    for nm, f in sets:
        sel = [r for r in rows if r['kind'] == kind and f(r)]
        if not sel:
            continue
        for md in modes:
            print(f'{kind} {nm:22s} n={len(sel):2d} {md:6s}', ' '.join(f"{k}={np.nanmean([r[md][k] for r in sel]):5.2f}" for k in keys))
