import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Full-size synthetic evaluation pages with ground truth, from content the training never saw (every 20th content page, and
# procedural pages from other seeds). Each page is shot twice with the same camera noise: once under its lighting (cap) and
# once under flat light (flat). Groups: cast (hand/phone/head/arm on text pages), gutter, design_shadow (a cast shadow on a page
# with dark printed designs or photos), design_none (dark designs, no shadow, only a mild gradient: the wash-out check),
# text_none (text pages, no shadow).
import os, json, numpy as np, cv2, gen, common

OUT = common.DATA + '/eval'
gen._cache['eval'] = True


def dark_share(page):
    y = page @ np.float32([.299, .587, .114])
    return float((y < 0.35).mean())


def make(group, seed, long_side=2000):
    rng = np.random.default_rng(seed)
    while True:
        asp = float(np.exp(rng.uniform(np.log(1.25), np.log(1.5))))
        H, W = long_side, int(long_side / asp)
        if group in ('design_shadow', 'design_none'):
            page = gen.content(rng, H, W, mix=(0.0, 0.5))
            if dark_share(page) < 0.12:
                continue
        else:
            page = gen.content(rng, H, W, mix=(0.5, 0.5))
            if dark_share(page) > 0.25:
                continue
        if group.endswith('none'):
            L, kinds = gen.lighting(rng, H, W, 0.0)
            L = 1 - (1 - L) * 0.5  # a mild gradient only
        else:
            L, kinds = gen.lighting(rng, H, W, 1.0)
            want = 'gutter' if group == 'gutter' else 'cast'
            if kinds[0] != want or len(kinds) > 1:
                continue
        s2 = int(rng.integers(1 << 30))
        cap = gen.shoot(np.random.default_rng(s2), page, L)
        flat = gen.shoot(np.random.default_rng(s2), page, np.ones_like(L))
        return page, L, cap, flat, kinds


if __name__ == '__main__':
    os.makedirs(OUT, exist_ok=True)
    plan = [('cast', 10), ('gutter', 6), ('design_shadow', 8), ('design_none', 10), ('text_none', 6)]
    index = []
    for g, n in plan:
        for k in range(n):
            seed = 900_000 + 1000 * len(index) + k
            page, L, cap, flat, kinds = make(g, seed)
            name = f'{g}_{k:02d}'
            cv2.imwrite(f'{OUT}/{name}_page.png', (page * 255 + 0.5).astype(np.uint8)[..., ::-1])
            cv2.imwrite(f'{OUT}/{name}_cap.png', cap[..., ::-1])
            cv2.imwrite(f'{OUT}/{name}_flat.png', flat[..., ::-1])
            np.save(f'{OUT}/{name}_L.npy', cv2.resize(L, (L.shape[1] // 4, L.shape[0] // 4), interpolation=cv2.INTER_AREA).astype(np.float16))
            index.append(dict(name=name, group=g, kinds=kinds))
            print(name, kinds, flush=True)
    json.dump(index, open(f'{OUT}/index.json', 'w'), indent=1)
