import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Synthetic shadowed pages for SH1: a clean page (real page content from the detector sets, or a procedural page with text,
# tables, stamps, photos and dark printed designs) is lit by a lighting field (gradients, hand / phone / head / arm / blob cast
# shadows with hard to very soft edges, book gutters, tinted shadow light) and shot (exposure, cast, blur, noise, JPEG).
# The target is the lighting itself, per channel, normalised to its brightest part: T = L / p99(L) in (0, 1].
import json, math, numpy as np, cv2, common

# Copies on the SSD (to_ssd.py): content pages at 512 px, and 2,500 Open Images surface photos at 640 px.
CONTENT = common.SSD + '/content'
OI = common.SSD + '/oi/'
FONTS = [cv2.FONT_HERSHEY_SIMPLEX, cv2.FONT_HERSHEY_DUPLEX, cv2.FONT_HERSHEY_COMPLEX, cv2.FONT_HERSHEY_TRIPLEX,
         cv2.FONT_HERSHEY_PLAIN, cv2.FONT_HERSHEY_SCRIPT_SIMPLEX, cv2.FONT_HERSHEY_COMPLEX_SMALL]
WORDS = ("the of and invoice total date amount paid account number reference signature approved please return copy page "
         "customer address order delivery payment due tax net gross item quantity price description notes office summer sale "
         "new free event concert festival open daily menu special offer chapter section figure table results method data").split()
_cache = {}


def _index():
    if 'idx' not in _cache:
        idx = json.load(open(CONTENT + '/index.json'))
        # Every 20th content page is held out for the evaluation pages (evalset.py); training never sees it.
        want = (lambda n: int(n[1:6]) % 20 == 0) if _cache.get('eval') else (lambda n: int(n[1:6]) % 20 != 0)
        _cache['plain'] = [r['name'] for r in idx if r['flat'] >= 0.85 and want(r['name'])]
        _cache['design'] = [r['name'] for r in idx if 0.6 <= r['flat'] < 0.85 and r['paper'] < 0.75 and want(r['name'])]
        _cache['oi'] = json.load(open(OI + 'index.json'))
        _cache['dark'] = [n for n in json.load(open(CONTENT + '/dark.json')) if want(n)] if _o.path.exists(CONTENT + '/dark.json') else []
        _cache['idx'] = True
    return _cache


def oi_photo(rng, w, h):
    c = _index()
    im = None
    for _ in range(5):
        im = cv2.imread(OI + c['oi'][rng.integers(len(c['oi']))])
        if im is not None:
            break
    im = im[..., ::-1]
    H, W = im.shape[:2]
    cw, ch = int(W * rng.uniform(0.4, 1)), int(H * rng.uniform(0.4, 1))
    x, y = rng.integers(0, W - cw + 1), rng.integers(0, H - ch + 1)
    return cv2.resize(np.ascontiguousarray(im[y:y + ch, x:x + cw]), (max(1, w), max(1, h)), interpolation=cv2.INTER_AREA)


def real_page(rng, H, W, design=False, dark=False):
    c = _index()
    pool = c['dark'] if dark and c['dark'] else c['design'] if design and c['design'] else c['plain']
    im = cv2.imread(CONTENT + '/' + pool[rng.integers(len(pool))])[..., ::-1]
    if rng.random() < 0.5:
        im = im[:, ::-1]
    if rng.random() < 0.2:
        im = np.rot90(im, int(rng.integers(1, 4)))
    return cv2.resize(np.ascontiguousarray(im), (W, H), interpolation=cv2.INTER_AREA).astype(np.float32) / 255


def paper_colour(rng):
    r = rng.random()
    if r < 0.6:
        base = rng.uniform(0.9, 1.0)
        return np.float32([base, base * rng.uniform(0.98, 1.0), base * rng.uniform(0.94, 1.0)])
    if r < 0.75:
        return np.float32([rng.uniform(0.85, 0.98), rng.uniform(0.82, 0.95), rng.uniform(0.7, 0.88)])  # cream, recycled
    hsv = np.uint8([[[rng.uniform(0, 180), rng.uniform(25, 90), rng.uniform(215, 250)]]])  # pastel coloured paper
    return cv2.cvtColor(hsv, cv2.COLOR_HSV2RGB)[0, 0].astype(np.float32) / 255


def rand_colour(rng, vmax):
    hsv = np.uint8([[[rng.uniform(0, 180), rng.uniform(0, 255), rng.uniform(5, vmax)]]])
    return cv2.cvtColor(hsv, cv2.COLOR_HSV2RGB)[0, 0].astype(np.float32) / 255


def text_block(img, rng, x0, y0, x1, y1, colour, s):
    font = FONTS[rng.integers(len(FONTS))]
    size = rng.uniform(0.35, 0.8) * s
    th = max(1, int(round(size * rng.uniform(1.2, 2.4))))
    lh = int(max(8, 30 * size * rng.uniform(0.9, 1.4)))
    y = y0 + lh
    while y < y1:
        x = x0 + (int(rng.uniform(0, 40 * s)) if rng.random() < 0.15 else 0)
        while True:
            w = WORDS[rng.integers(len(WORDS))]
            if rng.random() < 0.1:
                w = w.upper()
            (tw, _), _ = cv2.getTextSize(w, font, size, th)
            if x + tw > x1:
                break
            cv2.putText(img, w, (int(x), int(y)), font, size, colour, th, cv2.LINE_AA)
            x += tw + int(10 * size + 4)
        y += lh
        if rng.random() < 0.08:
            y += lh


def procedural_page(rng, H, W):
    s = W / 640
    dark = rng.random() < 0.3
    if dark:  # a flyer, coupon or cover: dark or saturated printed background
        img = np.ones((H, W, 3), np.float32) * rand_colour(rng, 150)
        if rng.random() < 0.5:  # gradient fill
            yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
            a = rng.uniform(0, 2 * math.pi)
            g = np.cos(a) * xx / W + np.sin(a) * yy / H
            other = paper_colour(rng) * rng.uniform(0.2, 1.0)
            t = g - g.min()
            t /= max(1e-6, t.max())
            img = img * (1 - t[..., None]) + other * t[..., None]
        if rng.random() < 0.4:  # a light panel on the dark page
            px, py = int(rng.uniform(0, 0.4) * W), int(rng.uniform(0, 0.5) * H)
            img[py:py + int(rng.uniform(0.2, 0.5) * H), px:px + int(rng.uniform(0.3, 0.6) * W)] = paper_colour(rng)
        tc = tuple(float(v) for v in (paper_colour(rng) if rng.random() < 0.7 else rng.uniform(0, 1, 3)))
    else:
        img = np.ones((H, W, 3), np.float32) * paper_colour(rng)
        tc = tuple(float(v) for v in (np.float32([0.1, 0.1, 0.12]) * rng.uniform(0.3, 1.6) if rng.random() < 0.8 else rng.uniform(0, 0.5, 3)))
    cols = int(rng.integers(1, 3))
    m = int(rng.uniform(0.04, 0.1) * W)
    cw = (W - 2 * m) // cols
    for c in range(cols):
        text_block(img, rng, m + c * cw, int(rng.uniform(0.03, 0.15) * H), m + (c + 1) * cw - int(10 * s), int(rng.uniform(0.6, 0.97) * H), tc, s)
    cv2.putText(img, ' '.join(WORDS[rng.integers(len(WORDS))] for _ in range(int(rng.integers(1, 4)))).upper(),
                (m, int(rng.uniform(0.04, 0.1) * H)), FONTS[rng.integers(4)], rng.uniform(0.8, 2.0) * s, tc, int(rng.uniform(2, 6) * s), cv2.LINE_AA)
    for _ in range(int(rng.integers(0, 5))):
        k = rng.random()
        bw, bh = int(rng.uniform(0.15, 0.7) * W), int(rng.uniform(0.08, 0.45) * H)
        x, y = int(rng.uniform(0, 1) * (W - bw)), int(rng.uniform(0, 1) * (H - bh))
        if k < 0.3:
            img[y:y + bh, x:x + bw] = oi_photo(rng, bw, bh).astype(np.float32) / 255 * rng.uniform(0.5, 1.0)
        elif k < 0.55:  # dark printed design: block with light text
            img[y:y + bh, x:x + bw] = rand_colour(rng, 120)
            if rng.random() < 0.7:
                text_block(img, rng, x + 6, y, x + bw - 6, y + bh - 4, tuple(float(v) for v in paper_colour(rng)), s)
        elif k < 0.7:  # table
            n, mm = int(rng.integers(2, 8)), int(rng.integers(2, 5))
            for i in range(n + 1):
                cv2.line(img, (x, y + i * bh // n), (x + bw, y + i * bh // n), tc, max(1, int(s)))
            for j in range(mm + 1):
                cv2.line(img, (x + j * bw // mm, y), (x + j * bw // mm, y + bh), tc, max(1, int(s)))
            if rng.random() < 0.5:
                img[y:y + bh // n, x:x + bw] *= np.float32(rng.uniform(0.6, 0.95, 3))
        elif k < 0.82:  # stamp
            col = tuple(float(v) for v in rng.uniform(0, 0.8, 3))
            r = int(rng.uniform(0.05, 0.12) * W)
            cv2.circle(img, (x + r, y + r), r, col, max(2, int(4 * s)), cv2.LINE_AA)
            cv2.putText(img, WORDS[rng.integers(len(WORDS))].upper(), (x + r // 3, y + r + 8), FONTS[1], 0.7 * s, col, max(1, int(2 * s)), cv2.LINE_AA)
        elif k < 0.9:  # highlighter
            img[y:y + int(18 * s), x:x + bw] *= np.float32(rng.uniform(0.4, 1.0, 3))
        elif rng.random() < 0.5:  # coloured box
            img[y:y + bh, x:x + bw] *= np.float32(rng.uniform(0.3, 1.0, 3))
        else:  # big dark glyphs
            cv2.putText(img, WORDS[rng.integers(len(WORDS))].upper(), (x, y + bh), FONTS[rng.integers(4)], rng.uniform(2, 5) * s,
                        tuple(float(v) for v in rng.uniform(0, 0.4, 3)), int(rng.uniform(8, 25) * s), cv2.LINE_AA)
    return np.clip(img, 0, 1)


def dark_design_page(rng, H, W):
    """Hard negatives (SH1 round 2): a card, coupon, cover or flyer printed dark over most of the page, with bright margins,
    strips, cut-outs or panels and light text. Under even light none of it is a shadow."""
    s = W / 640
    img = np.ones((H, W, 3), np.float32) * rand_colour(rng, 110)
    if rng.random() < 0.5:  # texture: paper grain, halftone or a dark photo
        if rng.random() < 0.5:
            img = img * (1 + rng.normal(0, rng.uniform(0.02, 0.08), (H, W, 1)).astype(np.float32))
        else:
            img = img * 0.5 + oi_photo(rng, W, H).astype(np.float32) / 255 * rng.uniform(0.1, 0.4)
    light = paper_colour(rng)
    for _ in range(int(rng.integers(1, 5))):
        k = rng.random()
        if k < 0.35:  # a bright margin or strip along an edge
            side = rng.integers(4); f = rng.uniform(0.03, 0.3)
            sl = [(slice(0, int(f * H)), slice(None)), (slice(None), slice(W - int(f * W), W)),
                  (slice(H - int(f * H), H), slice(None)), (slice(None), slice(0, int(f * W)))][side]
            img[sl] = light
        elif k < 0.6:  # a bright cut-out or panel with sharp edges
            x, y = int(rng.uniform(0, 0.7) * W), int(rng.uniform(0, 0.7) * H)
            w, h = int(rng.uniform(0.1, 0.5) * W), int(rng.uniform(0.1, 0.5) * H)
            if rng.random() < 0.5:
                img[y:y + h, x:x + w] = light if rng.random() < 0.6 else rand_colour(rng, 255)
            else:
                cv2.ellipse(img, (x + w // 2, y + h // 2), (max(1, w // 2), max(1, h // 2)), rng.uniform(0, 180), 0, 360,
                            tuple(float(v) for v in light), -1, cv2.LINE_AA)
        elif k < 0.8:  # a photo
            x, y = int(rng.uniform(0, 0.6) * W), int(rng.uniform(0, 0.6) * H)
            w, h = int(rng.uniform(0.15, 0.4) * W), int(rng.uniform(0.15, 0.4) * H)
            img[y:y + h, x:x + w] = oi_photo(rng, w, h).astype(np.float32) / 255
        else:  # a big light word
            cv2.putText(img, WORDS[rng.integers(len(WORDS))].upper(), (int(rng.uniform(0, 0.4) * W), int(rng.uniform(0.2, 0.9) * H)),
                        FONTS[rng.integers(4)], rng.uniform(1.5, 4) * s, tuple(float(v) for v in light), int(rng.uniform(3, 12) * s), cv2.LINE_AA)
    text_block(img, rng, int(0.06 * W), int(rng.uniform(0.05, 0.5) * H), int(0.94 * W), int(rng.uniform(0.6, 0.95) * H),
               tuple(float(v) for v in (light if rng.random() < 0.7 else rand_colour(rng, 255))), s)
    return np.clip(img, 0, 1)


def content(rng, H, W, mix=(0.35, 0.55), hard=False):
    if hard:
        r = rng.random()
        if r < 0.45:
            return dark_design_page(rng, H, W)
        if r < 0.65 and _index()['dark']:
            return real_page(rng, H, W, dark=True)
        if r < 0.85:
            return real_page(rng, H, W, design=True)
        img = procedural_page(rng, H, W)
        return img
    r = rng.random()
    if r < mix[0]:
        img = real_page(rng, H, W)
    elif r < mix[1]:
        img = real_page(rng, H, W, design=True)
    else:
        img = procedural_page(rng, H, W)
    if r < mix[1] and rng.random() < 0.3:  # paste a dark design or photo onto a real page
        bw, bh = int(rng.uniform(0.2, 0.6) * W), int(rng.uniform(0.1, 0.4) * H)
        x, y = int(rng.uniform(0, 1) * (W - bw)), int(rng.uniform(0, 1) * (H - bh))
        if rng.random() < 0.5:
            img[y:y + bh, x:x + bw] = oi_photo(rng, bw, bh).astype(np.float32) / 255 * rng.uniform(0.4, 1.0)
        else:
            img[y:y + bh, x:x + bw] = rand_colour(rng, 130)
            text_block(img, rng, x + 6, y, x + bw - 6, y + bh - 4, tuple(float(v) for v in paper_colour(rng)), W / 640)
    return img


# ------------------------------------------------------------------ lighting
def occluder(rng, H, W):
    m = np.zeros((H, W), np.float32)
    D = math.hypot(H, W)
    kind = ['hand', 'phone', 'head', 'arm', 'blob', 'hand', 'phone_hand'][rng.integers(7)]
    side = rng.integers(4)
    t = rng.uniform(0.1, 0.9)
    ex, ey = [(t * W, 0), (W, t * H), (t * W, H), (0, t * H)][side]
    ang = [math.pi / 2, math.pi, -math.pi / 2, 0][side] + rng.uniform(-0.6, 0.6)
    dx, dy = math.cos(ang), math.sin(ang)
    depth = rng.uniform(0.1, 0.6) * D
    cx, cy = ex + dx * depth, ey + dy * depth
    sc = rng.uniform(0.6, 1.6) * D / 2900 * 2.0
    if kind in ('hand', 'phone_hand'):
        cv2.ellipse(m, (int(cx), int(cy)), (int(260 * sc), int(330 * sc)), math.degrees(ang) + 90, 0, 360, 1, -1)
        cv2.line(m, (int(ex - dx * 200), int(ey - dy * 200)), (int(cx), int(cy)), 1, max(1, int(330 * sc)))  # wrist
        for k in range(4):
            fa = ang + (k - 1.5) * rng.uniform(0.12, 0.25)
            ln = rng.uniform(350, 600) * sc
            bx = cx + dx * 250 * sc + (k - 1.5) * 110 * sc * -dy
            by = cy + dy * 250 * sc + (k - 1.5) * 110 * sc * dx
            cv2.line(m, (int(bx), int(by)), (int(bx + math.cos(fa) * ln), int(by + math.sin(fa) * ln)), 1, max(1, int(rng.uniform(80, 120) * sc)))
        ta = ang + (1 if rng.random() < 0.5 else -1) * rng.uniform(0.8, 1.3)
        cv2.line(m, (int(cx), int(cy)), (int(cx + math.cos(ta) * 450 * sc), int(cy + math.sin(ta) * 450 * sc)), 1, max(1, int(120 * sc)))
    if kind in ('phone', 'phone_hand'):
        pw, ph = rng.uniform(600, 900) * sc, rng.uniform(1200, 1800) * sc
        pc = (cx + dx * ph * 0.3, cy + dy * ph * 0.3)
        box = cv2.boxPoints(((pc[0], pc[1]), (pw, ph), math.degrees(ang) + 90 + rng.uniform(-20, 20)))
        cv2.fillPoly(m, [box.astype(np.int32)], 1)
        cv2.line(m, (int(ex - dx * 100), int(ey - dy * 100)), (int(pc[0]), int(pc[1])), 1, max(1, int(pw * 0.8)))
    if kind == 'head':
        cv2.ellipse(m, (int(ex + dx * 0.15 * D), int(ey + dy * 0.15 * D)), (int(0.22 * D), int(0.3 * D)), math.degrees(ang), 0, 360, 1, -1)
        cv2.ellipse(m, (int(ex), int(ey)), (int(0.5 * D), int(0.2 * D)), math.degrees(ang) + 90, 0, 360, 1, -1)
    if kind == 'arm':
        cv2.line(m, (int(ex - dx * 50), int(ey - dy * 50)), (int(cx), int(cy)), 1, max(1, int(rng.uniform(0.02, 0.15) * D)))
    if kind == 'blob':
        n = int(rng.integers(5, 12))
        r0 = rng.uniform(0.08, 0.35) * D
        pts = [(cx + math.cos(a) * r0 * rng.uniform(0.5, 1.3), cy + math.sin(a) * r0 * rng.uniform(0.5, 1.3))
               for a in np.linspace(0, 2 * math.pi, n, endpoint=False)]
        cv2.fillPoly(m, [np.int32(pts)], 1)
    return m


def penumbra(m, rng, D):
    sig = math.exp(rng.uniform(math.log(0.0015), math.log(0.06))) * D
    soft = cv2.GaussianBlur(m, (0, 0), sig)
    if rng.random() < 0.4:  # softer away from the contact point
        soft2 = cv2.GaussianBlur(m, (0, 0), sig * rng.uniform(2, 5))
        H, W = m.shape
        yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
        a = rng.uniform(0, 2 * math.pi)
        g = np.cos(a) * xx / W + np.sin(a) * yy / H
        g = (g - g.min()) / max(1e-6, g.max() - g.min())
        soft = soft * (1 - g) + soft2 * g
    return soft


def lighting(rng, H, W, shadow_p=0.8):
    D = math.hypot(H, W)
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    xn, yn = xx / W, yy / H
    a = rng.uniform(0, 2 * math.pi)
    ramp = np.cos(a) * (xn - 0.5) + np.sin(a) * (yn - 0.5)
    L = 1 - rng.uniform(0, 0.45) * (ramp - ramp.min()) / max(1e-6, ramp.max() - ramp.min())
    vx, vy = rng.uniform(0.2, 0.8), rng.uniform(0.2, 0.8)
    L *= 1 - rng.uniform(0, 0.3) * np.clip(((xn - vx) ** 2 + (yn - vy) ** 2) / 0.5, 0, 1)
    for _ in range(int(rng.integers(0, 3))):  # large soft blobs
        bx, by, br = rng.uniform(0, 1), rng.uniform(0, 1), rng.uniform(0.2, 0.6)
        L *= 1 + rng.uniform(-0.12, 0.12) * np.exp(-((xn - bx) ** 2 + (yn - by) ** 2) / br ** 2)
    L = np.repeat(L[..., None], 3, -1)
    kinds = []
    if rng.random() < shadow_p:
        n = 1 if rng.random() < 0.6 else int(rng.integers(2, 4))
        for _ in range(n):
            tint = np.float32([1, 1, 1]) + np.float32([-1, -0.3, 1]) * rng.uniform(0, 0.12)
            if rng.random() < 0.25:  # book gutter or page-edge darkening
                kinds.append('gutter')
                vertical = rng.random() < 0.75
                u, v_ = (xn, yn) if vertical else (yn, xn)
                x0 = [rng.uniform(0.35, 0.65), rng.uniform(-0.05, 0.08), rng.uniform(0.92, 1.05)][rng.integers(3)]
                x0 = x0 + rng.uniform(-0.05, 0.05) * (v_ - 0.5) ** 2 * 4
                w = rng.uniform(0.015, 0.2)
                p = rng.uniform(1, 2.5)
                d = rng.uniform(0.25, 0.88)
                m = np.exp(-(np.abs(u - x0) / w) ** p)
            else:
                kinds.append('cast')
                m = penumbra(occluder(rng, H, W), rng, D)
                d = 1 - rng.uniform(0.15, 0.85)
            shade = (1 - d) * tint
            L *= 1 - m[..., None] * (1 - shade)
    return L.astype(np.float32), kinds


def shoot(rng, page, L):
    """page, L in [0,1] floats (H, W, 3) -> uint8 photo."""
    e = rng.uniform(0.75, 1.15)
    cast = np.float32([rng.uniform(0.9, 1.08), 1, rng.uniform(0.82, 1.05)])
    im = page * L * e * cast
    sig = rng.uniform(0, 1.2)
    if sig > 0.3:
        im = cv2.GaussianBlur(im, (0, 0), sig)
    im = im * 255 + rng.normal(0, rng.uniform(1, 5), im.shape).astype(np.float32)
    im = np.clip(im, 0, 255).astype(np.uint8)
    ok, enc = cv2.imencode('.jpg', im[..., ::-1], [cv2.IMWRITE_JPEG_QUALITY, int(rng.integers(50, 96))])
    return np.ascontiguousarray(cv2.imdecode(enc, 1)[..., ::-1])


def target_of(L):
    T = L / np.maximum(np.percentile(L.reshape(-1, 3), 99, axis=0), 1e-3)
    return np.clip(T, 0.03, 1).astype(np.float32)


def border(rng, img, wmask):
    """A loose crop: a strip of table or black on one or two edges; the loss ignores it."""
    H, W = img.shape[:2]
    for _ in range(int(rng.integers(1, 3))):
        side = rng.integers(4)
        f = rng.uniform(0.01, 0.06)
        fill = oi_photo(rng, W, H) if rng.random() < 0.6 else np.zeros((H, W, 3), np.uint8)
        sl = [(slice(0, max(1, int(f * H))), slice(None)), (slice(None), slice(W - max(1, int(f * W)), W)),
              (slice(H - max(1, int(f * H)), H), slice(None)), (slice(None), slice(0, max(1, int(f * W))))][side]
        img[sl] = fill[sl]
        wmask[sl] = 0
    return img, wmask


def sample(rng, size=384, render=640, shadow_p=0.8, hard=False):
    asp = math.exp(rng.uniform(math.log(0.6), math.log(1.6)))
    H, W = (render, int(render / asp)) if asp >= 1 else (int(render * asp), render)
    page = content(rng, H, W, hard=hard)
    L, kinds = lighting(rng, H, W, shadow_p)
    photo = shoot(rng, page, L)
    wmask = np.ones((H, W), np.float32)
    if rng.random() < 0.3:
        photo, wmask = border(rng, photo, wmask)
    x = cv2.resize(photo, (size, size), interpolation=cv2.INTER_AREA)
    t = target_of(cv2.resize(L, (size, size), interpolation=cv2.INTER_AREA))
    w = cv2.resize(wmask, (size, size), interpolation=cv2.INTER_NEAREST)
    return x, t, w, kinds
