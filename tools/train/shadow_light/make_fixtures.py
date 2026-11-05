import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Host-test fixtures for MlShadowLightTest: three model inputs drawn here (no photographs, so no third-party pixels), each
# 384 x 384 (already the squashed page, so the model's input is the PNG / 255 exactly), and the Python reference answer:
# the lighting averaged over an 8 x 8 grid of 48-pixel cells, per channel. Usage: make_fixtures.py <model.onnx> <out dir>
import os, math, numpy as np, cv2, gen, light

S = 384


def text_page(rng, dark=False):
    img = np.ones((S, S, 3), np.float32) * (np.float32([0.95, 0.94, 0.92]))
    if dark:
        img[:] = np.float32([0.16, 0.17, 0.2])
        img[:int(0.12 * S)] = np.float32([0.93, 0.92, 0.9])  # a bright strip along the top: a coupon's margin
        cv2.circle(img, (int(0.7 * S), int(0.6 * S)), int(0.12 * S), (0.93, 0.92, 0.9), -1, cv2.LINE_AA)
        colour = (0.9, 0.88, 0.85)
    else:
        colour = (0.1, 0.1, 0.12)
    gen.text_block(img, rng, 20, int(0.15 * S), S - 20, S - 20, colour, 0.6)
    return img


def shoot(page, L, seed):
    rng = np.random.default_rng(seed)
    im = page * L * 255 + rng.normal(0, 2, page.shape).astype(np.float32)
    return np.clip(im + 0.5, 0, 255).astype(np.uint8)


if __name__ == '__main__':
    model = light.OnnxModel(_s.argv[1])
    out = _s.argv[2]
    os.makedirs(out, exist_ok=True)
    rng = np.random.default_rng(7)
    yy, xx = np.mgrid[0:S, 0:S].astype(np.float32)
    # 1. a hand-shaped shadow (a palm and four fingers from the left edge), 35 % of the light
    m = np.zeros((S, S), np.float32)
    cv2.ellipse(m, (60, 200), (70, 55), 0, 0, 360, 1, -1)
    for k in range(4):
        cv2.line(m, (100, 165 + 23 * k), (200, 150 + 30 * k), 1, 16)
    cv2.line(m, (0, 200), (60, 200), 1, 80)
    m = cv2.GaussianBlur(m, (0, 0), 3)
    L_hand = np.repeat((1 - 0.65 * m)[..., None], 3, -1)
    # 2. a book gutter down the middle, 30 % of the light at its deepest
    L_gut = np.repeat((1 - 0.7 * np.exp(-((xx - S / 2) / 25) ** 2))[..., None], 3, -1)
    # 3. a dark printed coupon under even light
    L_even = np.ones((S, S, 3), np.float32)
    rows = []
    for name, page, L in (('hand', text_page(rng), L_hand), ('gutter', text_page(rng), L_gut), ('dark_coupon', text_page(rng, True), L_even)):
        im = shoot(page, L, len(rows))
        cv2.imwrite(f'{out}/{name}.png', im[..., ::-1])
        x = (im.astype(np.float32) / np.float32(255)).transpose(2, 0, 1).copy()
        T = model(x)
        grid = T.reshape(3, 8, 48, 8, 48).mean((2, 4))
        rows.append([name] + [f'{v:.6f}' for v in grid.ravel()])
        print(name, 'min cell', grid.min(), 'max cell', grid.max())
    with open(f'{out}/lighting.csv', 'w') as f:
        f.write('# Python reference (tools/train/shadow_light/make_fixtures.py): shadow_light_v1 on each PNG / 255; the lighting\n')
        f.write('# averaged over an 8 x 8 grid of 48-pixel cells, channel-major (R row by row, then G, then B).\n')
        for r in rows:
            f.write(','.join(r) + '\n')
