import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# The owner's contact sheet: rows are shadowed pages (hand, person, phone, book gutter, plus synthetic hand/gutter pages and the
# dark printed designs that must not wash out); columns: Original | current Auto | new Auto (learned lighting first).
# Usage: sheet.py <model> <out.jpg> <variant: learn|learn+cur>
import numpy as np, cv2, common, fx, labels, autonew, light, eval_synth

ROWS = ['p040', 'p130', 'p184', 'p290', 'p314', 'p468', 'p045', 'p518', 'p430', 'p420', 'p294']
SYN = ['cast_00', 'cast_03', 'gutter_01', 'design_shadow_02', 'design_none_00', 's6_hand', 's6_gutter']
TH = 520


def tile(im, text):
    s = TH / im.shape[0]
    t = np.ascontiguousarray(cv2.resize(im, (max(1, int(im.shape[1] * s)), TH), interpolation=cv2.INTER_AREA))
    cv2.rectangle(t, (0, 0), (min(t.shape[1], 12 * len(text) + 8), 26), (255, 255, 255), -1)
    cv2.putText(t, text, (4, 19), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (200, 0, 0), 2, cv2.LINE_AA)
    return t


if __name__ == '__main__':
    mp, out, variant = _s.argv[1], _s.argv[2], _s.argv[3] if len(_s.argv) > 3 else 'learn'
    model = light.load_model(mp)
    if _o.environ.get('SH1_GUARD'):
        light.GUARD = float(_o.environ['SH1_GUARD'])
    lib = fx.Lib(light.DLL_SH1)
    nat = light.NativeLight(lib)
    rows_ = _s.argv[4].split(',') if len(_s.argv) > 4 else ROWS
    syn_ = [] if len(_s.argv) > 4 else SYN
    data = {k: r for k, l, r in labels.load_set() if k in rows_}
    items = [(k, data[k]) for k in rows_ if k in data]
    for n, g, page, L, cap, flat in (eval_synth.pages() if syn_ else []):
        if n in syn_:
            items.append((n, cap))
    rows = []
    for key, rgb in items:
        rgb = np.ascontiguousarray(rgb)
        s = 1600 / max(rgb.shape[:2])
        if s > 1:
            rgb = np.ascontiguousarray(cv2.resize(rgb, None, fx=s, fy=s, interpolation=cv2.INTER_CUBIC))
        lk = autonew.auto_new(rgb)
        cur = light.look(lib, rgb, lk, shadow='cur')
        has = any(x[0] == 'shadows' for x in fx.plan_of(lk, {}))
        cols = [tile(rgb, f'{key} original'), tile(cur, f'current Auto ({lk})')]
        for v in variant.split(','):
            new = light.look(lib, rgb, lk, shadow=v, model=model, native=nat) if has else cur
            cols.append(tile(new, 'new Auto' if ',' not in variant else v))
        gap = np.full((TH, 8, 3), 255, np.uint8)
        row = np.hstack([c for col in cols for c in (col, gap)][:-1])
        rows.append(row)
    W = max(r.shape[1] for r in rows)
    sheet = np.vstack([np.hstack([r, np.full((TH, W - r.shape[1], 3), 255, np.uint8)]) for r in rows])
    cv2.imwrite(out, sheet[..., ::-1], [cv2.IMWRITE_JPEG_QUALITY, 82])
    print(out, sheet.shape)
