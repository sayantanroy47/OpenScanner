import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Pre-renders the training set once: x_<n>.jpg (the 384x384 squashed photo, q95) and t_<n>.png (8-bit: the lighting target
# log-coded, q = 255 * ln T / ln 0.03, RGB) and w_<n>.png (8-bit loss weight, only when a border strip was added).
# Usage: pregen.py <out dir> <first> <count> [hard]
import os, numpy as np, cv2, multiprocessing as mp, gen


def job(a):
    out, n, hard = a
    rng = np.random.default_rng(1_000_003 * n + 17)
    # hard: the round-2 hard negatives (dark printed pages, 60 % of them under even light)
    x, t, w, kinds = gen.sample(rng, shadow_p=0.4, hard=True) if hard else gen.sample(rng)
    cv2.imwrite(f'{out}/x_{n:06d}.jpg', x[..., ::-1], [cv2.IMWRITE_JPEG_QUALITY, 95])
    q = np.round(255 * np.log(np.clip(t, 0.03, 1)) / np.log(0.03))
    cv2.imwrite(f'{out}/t_{n:06d}.png', np.clip(q, 0, 255).astype(np.uint8)[..., ::-1])
    if w.min() < 1:
        cv2.imwrite(f'{out}/w_{n:06d}.png', (w * 255).astype(np.uint8))
    return ','.join(kinds)


if __name__ == '__main__':
    out, first, count = _s.argv[1], int(_s.argv[2]), int(_s.argv[3])
    hard = len(_s.argv) > 4 and _s.argv[4] == 'hard'
    os.makedirs(out, exist_ok=True)
    with mp.Pool(7) as p:
        kinds = list(p.imap(job, [(out, n, hard) for n in range(first, first + count)], chunksize=16))
    with open(f'{out}/kinds_{first}.txt', 'w') as f:
        f.write('\n'.join(kinds))
    print('done', count)
