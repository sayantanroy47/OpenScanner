import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Side-by-side of relight prototypes on given pages. Usage: proto_sheet.py <model> <out.jpg> <modes,> <keys,> [crop]
import numpy as np, cv2, common, fx, labels, autonew, light, relight2, eval_synth

mp, out, modes, keys = _s.argv[1], _s.argv[2], _s.argv[3].split(','), _s.argv[4].split(',')
model = light.load_model(mp)
lib = fx.Lib(light.DLL_SH1)
data = {k: r for k, l, r in labels.load_set() if k in keys}
items = [(k, data[k]) for k in keys if k in data]
syn = [k for k in keys if k not in data]
if syn:
    for n, g, page, L, cap, flat in eval_synth.pages():
        if n in syn:
            items.append((n, cap))
TH = 520
rows = []
for key, rgb in items:
    rgb = np.ascontiguousarray(rgb)
    s = 1600 / max(rgb.shape[:2])
    if s > 1:
        rgb = np.ascontiguousarray(cv2.resize(rgb, None, fx=s, fy=s, interpolation=cv2.INTER_CUBIC))
    lk = autonew.auto_new(rgb)
    cols = [rgb] + [relight2.look(lib, rgb, lk, m, model) for m in modes]
    names = ['original'] + modes
    tiles = []
    for im, nm in zip(cols, names):
        sc = TH / im.shape[0]
        t = np.ascontiguousarray(cv2.resize(im, (int(im.shape[1] * sc), TH), interpolation=cv2.INTER_AREA))
        cv2.putText(t, f'{key} {nm}', (4, 20), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 0, 0), 2)
        tiles += [t, np.full((TH, 6, 3), 255, np.uint8)]
    rows.append(np.hstack(tiles[:-1]))
Wd = max(r.shape[1] for r in rows)
sheet = np.vstack([np.hstack([r, np.full((TH, Wd - r.shape[1], 3), 255, np.uint8)]) for r in rows])
sc = min(1.0, 1900 / sheet.shape[1])
cv2.imwrite(out, cv2.resize(sheet, None, fx=sc, fy=sc, interpolation=cv2.INTER_AREA)[..., ::-1], [cv2.IMWRITE_JPEG_QUALITY, 88])
print(out)
