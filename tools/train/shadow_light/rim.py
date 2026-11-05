import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Glow beside dark objects, with no reference: median output luminance of paper 3-30 px outside a large dark object minus
# the median of paper 60-150 px outside it (> 0: a bright rim). Synthetic pages with dark objects (design_* and S6's).
import numpy as np, cv2, common, fx, light, relight2, eval_synth
model = light.load_model('runs/r5_a0.onnx'); lib = fx.Lib(light.DLL_SH1)
res = {}
for n, g, page, L, cap, flat in eval_synth.pages():
    if not (n.startswith('design') or n.startswith('s6')):
        continue
    m = eval_synth.masks(page, L)
    y = page @ np.float32([.299, .587, .114])
    dark = cv2.morphologyEx((y < 0.35).astype(np.uint8), cv2.MORPH_OPEN, np.ones((15, 15), np.uint8))
    if dark.sum() < 5000:
        continue
    d = lambda k: cv2.dilate(dark, np.ones((k, k), np.uint8)) > 0
    near = d(61) & ~d(7) & m['paper']
    far = d(301) & ~d(121) & m['paper']
    row = []
    for md in ('cur', 'v0', 'ncap'):
        o = relight2.look(lib, cap, 'magic_color', md, model).astype(np.float32) @ np.float32([.299, .587, .114])
        glow = float(np.median(o[near]) - np.median(o[far])) if near.sum() > 500 and far.sum() > 500 else float('nan')
        res.setdefault(md, []).append(glow); row.append(f'{md} {glow:5.1f}')
    print(n.ljust(18), '  '.join(row), flush=True)
print('MEAN', '  '.join(f'{k} {np.nanmean(v):.2f} max {np.nanmax(v):.1f}' for k, v in res.items()))
