# SPDX-License-Identifier: AGPL-3.0-or-later
"""Synthetic training and evaluation data for the page-corner detector (M1 1.3-13, docs/models.md).

Why synthetic. The public corner datasets (MIDV, SmartDoc) are research-use-only, so weights trained on
them cannot be shipped under an OSI licence (NFR-LEGAL-002). Everything here is generated procedurally from
nothing but this file: backgrounds, paper, print, lighting, shadows, fingers, blur, noise and JPEG
damage. The only external asset used is OpenCV's built-in Hershey vector fonts (BSD-3-Clause) for text strokes.

Every sample is a grayscale 192x192 frame stretched from a random aspect ratio, plus the page's four
corners as fractions of the frame, ordered clockwise from the top-left-most corner, plus a presence flag.
"""
import math
import random

import cv2
import numpy as np

SIZE = 192
FONTS = [
    cv2.FONT_HERSHEY_SIMPLEX,
    cv2.FONT_HERSHEY_DUPLEX,
    cv2.FONT_HERSHEY_COMPLEX,
    cv2.FONT_HERSHEY_TRIPLEX,
    cv2.FONT_HERSHEY_PLAIN,
    cv2.FONT_HERSHEY_SCRIPT_SIMPLEX,
]
ASPECTS = [(4, 3), (3, 4), (16, 9), (9, 16), (1, 1), (3, 2), (2, 3), (4, 3), (3, 4)]


def _noise(rng, w, h, octaves=4):
    out = np.zeros((h, w), np.float32)
    amp, total = 1.0, 0.0
    for o in range(octaves):
        gw = max(2, w // (2 ** (octaves - o + 1)))
        gh = max(2, h // (2 ** (octaves - o + 1)))
        layer = rng.random((gh, gw)).astype(np.float32)
        out += amp * cv2.resize(layer, (w, h), interpolation=cv2.INTER_CUBIC)
        total += amp
        amp *= 0.55
    return out / total


def _color(rng, lo=0, hi=255):
    return rng.integers(lo, hi + 1, 3).astype(np.float32)


def background(rng, w, h):
    kind = rng.integers(0, 7)
    if kind == 0:  # flat with gradient
        c1, c2 = _color(rng), _color(rng)
        ang = rng.uniform(0, 2 * math.pi)
        yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
        t = (xx * math.cos(ang) + yy * math.sin(ang)) / max(w, h)
        t = (t - t.min()) / max(1e-3, t.max() - t.min())
        img = c1 * (1 - t[..., None]) + c2 * t[..., None]
    elif kind == 1:  # noisy texture (table, fabric, carpet)
        base = _color(rng)
        n = _noise(rng, w, h, 5)
        fine = rng.normal(0, rng.uniform(2, 14), (h, w)).astype(np.float32)
        img = base[None, None, :] * (0.55 + 0.9 * n[..., None]) + fine[..., None]
    elif kind == 2:  # wood grain: stretched noise
        base = _color(rng, 60, 200) * np.array([0.8, 0.9, 1.0], np.float32)
        n = _noise(rng, max(8, w // 14), h, 3)
        n = cv2.resize(n, (w, h), interpolation=cv2.INTER_CUBIC)
        img = base[None, None, :] * (0.6 + 0.8 * n[..., None])
        if rng.random() < 0.5:
            img = img.transpose(1, 0, 2)[:h, :w] if h == w else img
    elif kind == 3:  # tiles / stripes / checks
        c1, c2 = _color(rng), _color(rng)
        period = rng.integers(8, max(9, w // 3))
        yy, xx = np.mgrid[0:h, 0:w]
        mode = rng.integers(0, 3)
        if mode == 0:
            m = ((xx // period + yy // period) % 2).astype(np.float32)
        elif mode == 1:
            m = ((xx // period) % 2).astype(np.float32)
        else:
            m = ((yy // period) % 2).astype(np.float32)
        img = c1 * (1 - m[..., None]) + c2 * m[..., None]
    elif kind == 4:  # clutter of random shapes
        img = np.tile(_color(rng), (h, w, 1)).astype(np.float32)
        for _ in range(rng.integers(4, 30)):
            c = tuple(float(v) for v in _color(rng))
            if rng.random() < 0.5:
                p1 = (int(rng.integers(-20, w)), int(rng.integers(-20, h)))
                p2 = (p1[0] + int(rng.integers(8, w // 2)), p1[1] + int(rng.integers(8, h // 2)))
                cv2.rectangle(img, p1, p2, c, -1)
            else:
                cv2.ellipse(
                    img, (int(rng.integers(0, w)), int(rng.integers(0, h))),
                    (int(rng.integers(5, w // 3)), int(rng.integers(5, h // 3))),
                    float(rng.uniform(0, 180)), 0, 360, c, -1,
                )
    elif kind == 5:  # dark desk / low light
        img = np.tile(_color(rng, 5, 70), (h, w, 1)).astype(np.float32)
        img *= (0.7 + 0.6 * _noise(rng, w, h, 3))[..., None]
    else:  # bright surface, e.g. a white desk, which is the hard case for white paper
        img = np.tile(_color(rng, 170, 255), (h, w, 1)).astype(np.float32)
        img *= (0.9 + 0.2 * _noise(rng, w, h, 3))[..., None]
    img = cv2.GaussianBlur(img, (0, 0), float(rng.uniform(0.2, 2.5)))
    return np.clip(img, 0, 255)


def _words(rng, n):
    letters = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    return " ".join(
        "".join(letters[i] for i in rng.integers(0, len(letters), rng.integers(2, 9))) for _ in range(n)
    )


def _paper(rng, w, h):
    kind = rng.random()
    if kind < 0.55:
        base = np.array([rng.uniform(225, 255)] * 3) * rng.uniform(0.96, 1.0, 3)
    elif kind < 0.75:
        base = _color(rng, 170, 250)
    elif kind < 0.9:
        base = np.array([rng.uniform(225, 250), rng.uniform(215, 240), rng.uniform(170, 215)])
    else:
        base = _color(rng, 20, 220)  # coloured or dark stock
    img = np.tile(base.astype(np.float32), (h, w, 1))
    img *= (0.95 + 0.07 * _noise(rng, w, h, 3))[..., None]
    img += rng.standard_normal((h, w, 1), dtype=np.float32) * np.float32(rng.uniform(0.5, 4))
    return img


def document(rng, w, h):
    img = _paper(rng, w, h)
    lum = float(img.mean())
    ink = (rng.uniform(0, 70),) * 3 if lum > 120 else (rng.uniform(190, 255),) * 3
    ink = np.array(ink, np.float32)
    layer = np.zeros((h, w), np.uint8)
    kind = rng.integers(0, 6)
    margin = int(w * rng.uniform(0.05, 0.12))
    if kind in (0, 1, 5):  # text page, lines of Hershey text
        y = margin + int(h * rng.uniform(0, 0.05))
        scale = float(rng.uniform(0.35, 0.9)) * w / 600
        thick = 1 if scale < 0.6 else int(rng.integers(1, 3))
        font = FONTS[rng.integers(0, len(FONTS))]
        while y < h - margin:
            if rng.random() < 0.12:
                y += int(scale * 40)
                continue
            text = _words(rng, int(rng.integers(3, 12)))
            cv2.putText(layer, text, (margin, y), font, scale, 255, thick, cv2.LINE_AA)
            y += int(scale * 38) + 6
        if kind == 5:
            cv2.putText(layer, _words(rng, 3).upper(), (margin, margin + 10), FONTS[0], scale * 2.2, 255, 3, cv2.LINE_AA)
    elif kind == 2:  # table / form
        rows, cols = int(rng.integers(3, 14)), int(rng.integers(2, 6))
        ys = np.linspace(margin, h - margin, rows + 1).astype(int)
        xs = np.linspace(margin, w - margin, cols + 1).astype(int)
        for yv in ys:
            cv2.line(layer, (margin, int(yv)), (w - margin, int(yv)), 255, 1, cv2.LINE_AA)
        for xv in xs:
            cv2.line(layer, (int(xv), margin), (int(xv), h - margin), 255, 1, cv2.LINE_AA)
        for r in range(rows):
            for c in range(cols):
                if rng.random() < 0.7:
                    cv2.putText(layer, _words(rng, 1), (int(xs[c]) + 4, int(ys[r + 1]) - 6), FONTS[0],
                                0.4 * w / 600, 255, 1, cv2.LINE_AA)
    elif kind == 3:  # photo plus caption
        x0, y0 = margin, margin
        pw, ph = w - 2 * margin, int(h * rng.uniform(0.3, 0.6))
        patch = _noise(rng, pw, ph, 5)[..., None] * _color(rng)[None, None, :] / 140.0 * 255.0
        img[y0:y0 + ph, x0:x0 + pw] = np.clip(patch, 0, 255)
        cv2.putText(layer, _words(rng, 5), (margin, y0 + ph + 40), FONTS[1], 0.7 * w / 600, 255, 2, cv2.LINE_AA)
    else:  # sparse blocks: a letter with a few paragraphs
        for _ in range(int(rng.integers(2, 6))):
            x0 = int(rng.integers(margin, w // 2))
            y0 = int(rng.integers(margin, h - margin - 20))
            for line in range(int(rng.integers(2, 8))):
                cv2.line(layer, (x0, y0 + line * 14), (x0 + int(rng.integers(40, w // 2)), y0 + line * 14), 255, 2)
    if rng.random() < 0.4:  # a dark border line, as on printed forms and envelopes
        cv2.rectangle(layer, (4, 4), (w - 5, h - 5), 255, int(rng.integers(1, 4)))
    a = cv2.GaussianBlur(layer, (0, 0), 0.6).astype(np.float32)[..., None] / 255.0
    img = img * (1 - a) + ink[None, None, :] * a
    return np.clip(img, 0, 255)


def book_spread(rng, w, h):
    left = document(rng, w // 2, h)
    right = document(rng, w // 2, h)
    img = np.concatenate([left, right], axis=1)
    xs = np.arange(img.shape[1], dtype=np.float32)
    shade = 1.0 - 0.35 * np.exp(-(((xs - img.shape[1] / 2) / (img.shape[1] * 0.05)) ** 2))
    return img * shade[None, :, None]


def _order(points):
    """Clockwise from the top-left-most corner, which is a function of the quad alone."""
    pts = np.asarray(points, np.float32)
    centre = pts.mean(0)
    angles = np.arctan2(pts[:, 1] - centre[1], pts[:, 0] - centre[0])
    pts = pts[np.argsort(angles)]  # increasing angle is clockwise in image coordinates (y down)
    start = int(np.argmin(pts[:, 0] + pts[:, 1]))
    return np.roll(pts, -start, axis=0)


def _project(rng, doc_w, doc_h, frame_w, frame_h, small):
    """Corners of a tilted page, as pixel coordinates inside the frame, or None if it cannot be placed."""
    aspect_w, aspect_h = doc_w, doc_h
    hw, hh = aspect_w / 2.0, aspect_h / 2.0
    pts = np.array([[-hw, -hh, 0], [hw, -hh, 0], [hw, hh, 0], [-hw, hh, 0]], np.float64)
    wide = rng.random() < 0.9
    pitch = math.radians(rng.normal(0, 14 if wide else 30))
    yaw = math.radians(rng.normal(0, 14 if wide else 30))
    roll = math.radians(rng.normal(0, 10 if wide else 60)) if rng.random() < 0.97 else rng.uniform(0, 2 * math.pi)
    cx, sx = math.cos(pitch), math.sin(pitch)
    cy, sy = math.cos(yaw), math.sin(yaw)
    cz, sz = math.cos(roll), math.sin(roll)
    rx = np.array([[1, 0, 0], [0, cx, -sx], [0, sx, cx]])
    ry = np.array([[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]])
    rz = np.array([[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]])
    rot = rz @ ry @ rx
    cam = (rot @ pts.T).T
    depth = max(aspect_w, aspect_h) * rng.uniform(1.2, 2.6)
    cam[:, 2] += depth
    f = depth
    proj = np.stack([f * cam[:, 0] / cam[:, 2], f * cam[:, 1] / cam[:, 2]], 1)
    span = proj.max(0) - proj.min(0)
    if span.min() < 1e-3:
        return None
    fill = rng.uniform(0.10, 0.30) if small else rng.uniform(0.5, 1.0)
    k = min(frame_w * fill / span[0], frame_h * fill / span[1]) if rng.random() < 0.5 else \
        min(frame_w * 0.99 / span[0], frame_h * 0.99 / span[1]) * fill
    proj = (proj - proj.min(0)) * k
    sp = proj.max(0)
    ox = rng.uniform(0, max(0.0, frame_w - sp[0]))
    oy = rng.uniform(0, max(0.0, frame_h - sp[1]))
    proj += np.array([ox, oy])
    if proj.min() < -1 or proj[:, 0].max() > frame_w + 1 or proj[:, 1].max() > frame_h + 1:
        return None
    return proj.astype(np.float32)


def _skin(rng):
    base = np.array([rng.uniform(120, 235), rng.uniform(85, 190), rng.uniform(60, 160)], np.float32)
    return base[::-1]  # BGR


def sample(seed, raw=False):
    """One training or evaluation sample: (gray uint8 SIZE x SIZE, corners float32 [8] in 0..1, present)."""
    rng = np.random.default_rng(seed)
    aw, ah = ASPECTS[rng.integers(0, len(ASPECTS))]
    long_edge = 384
    fw, fh = (long_edge, int(long_edge * ah / aw)) if aw >= ah else (int(long_edge * aw / ah), long_edge)
    frame = background(rng, fw, fh)
    present = rng.random() > 0.12
    quad = None
    if present:
        for _ in range(12):
            kind = rng.random()
            if kind < 0.12:
                dw, dh = 2 * 280, 280
                doc = book_spread(rng, dw, dh)
            elif kind < 0.22:  # receipt
                dw, dh = 160, int(160 * rng.uniform(2.5, 5.0))
                doc = document(rng, dw, dh)
            elif kind < 0.30:  # card
                dw, dh = 340, 214
                doc = document(rng, dw, dh)
            else:
                dh = 400
                dw = int(dh * rng.choice([0.707, 0.707, 0.773, 1.0, 1.414, 0.65, 0.8]))
                doc = document(rng, dw, dh)
            quad = _project(rng, dw, dh, fw, fh, small=rng.random() < 0.15)
            if quad is not None:
                break
        if quad is None:
            present = False
    if present:
        dh_, dw_ = doc.shape[:2]
        src = np.array([[0, 0], [dw_, 0], [dw_, dh_], [0, dh_]], np.float32)
        homography = cv2.getPerspectiveTransform(src, quad)
        warped = cv2.warpPerspective(doc, homography, (fw, fh), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT)
        mask = cv2.warpPerspective(np.full((dh_, dw_), 255, np.uint8), homography, (fw, fh), flags=cv2.INTER_LINEAR)
        alpha = (mask.astype(np.float32) / 255.0)[..., None]
        if rng.random() < 0.8:  # soft shadow
            shadow = cv2.GaussianBlur(mask, (0, 0), float(rng.uniform(2, 12))).astype(np.float32) / 255.0
            shift = (int(rng.integers(-14, 15)), int(rng.integers(-14, 15)))
            shadow = np.roll(shadow, shift, axis=(1, 0))
            frame *= 1.0 - (rng.uniform(0.1, 0.55) * shadow)[..., None]
        if rng.random() < 0.35:  # glare on the page
            gx, gy = rng.uniform(0, fw), rng.uniform(0, fh)
            yy, xx = np.mgrid[0:fh, 0:fw].astype(np.float32)
            glare = np.exp(-(((xx - gx) / rng.uniform(20, 120)) ** 2 + ((yy - gy) / rng.uniform(20, 120)) ** 2))
            warped = warped + (rng.uniform(40, 200) * glare)[..., None]
        frame = frame * (1 - alpha) + warped * alpha
    # lighting across the whole frame
    ang = rng.uniform(0, 2 * math.pi)
    yy, xx = np.mgrid[0:fh, 0:fw].astype(np.float32)
    t = (xx * math.cos(ang) + yy * math.sin(ang)) / max(fw, fh)
    frame *= (rng.uniform(0.7, 1.15) + rng.uniform(-0.3, 0.3) * t)[..., None]
    if present and rng.random() < 0.25:  # a finger over a page edge
        p = quad[rng.integers(0, 4)] + rng.normal(0, 12, 2)
        cv2.ellipse(frame, (int(p[0]), int(p[1])), (int(rng.integers(14, 40)), int(rng.integers(8, 20))),
                    float(rng.uniform(0, 180)), 0, 360, tuple(float(v) for v in _skin(rng)), -1, cv2.LINE_AA)
    frame = np.clip(frame, 0, 255).astype(np.uint8)
    gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
    if rng.random() < 0.4:
        k = int(rng.integers(1, 5)) * 2 + 1
        if rng.random() < 0.5:
            gray = cv2.GaussianBlur(gray, (k, k), 0)
        else:  # motion blur
            kernel = np.zeros((k, k), np.float32)
            kernel[k // 2, :] = 1.0 / k
            m = cv2.getRotationMatrix2D((k / 2 - 0.5, k / 2 - 0.5), float(rng.uniform(0, 180)), 1.0)
            gray = cv2.filter2D(gray, -1, cv2.warpAffine(kernel, m, (k, k)))
    gamma = rng.uniform(0.7, 1.5)
    gray = (255.0 * (gray.astype(np.float32) / 255.0) ** gamma).astype(np.uint8)
    gray = np.clip(gray.astype(np.float32) + rng.normal(0, rng.uniform(0, 7), gray.shape), 0, 255).astype(np.uint8)
    if not raw:
        gray = cv2.resize(gray, (SIZE, SIZE), interpolation=cv2.INTER_AREA)
    if rng.random() < 0.5:
        ok, enc = cv2.imencode(".jpg", gray, [cv2.IMWRITE_JPEG_QUALITY, int(rng.integers(35, 95))])
        gray = cv2.imdecode(enc, cv2.IMREAD_GRAYSCALE)
    if present:
        corners = _order(quad / np.array([fw, fh], np.float32)).reshape(-1).astype(np.float32)
        corners = np.clip(corners, 0.0, 1.0)
    else:
        corners = np.zeros(8, np.float32)
    return gray, corners, np.float32(1.0 if present else 0.0)


if __name__ == "__main__":
    import sys

    out = sys.argv[1] if len(sys.argv) > 1 else "preview.png"
    tiles = []
    for i in range(32):
        g, c, p = sample(1000 + i)
        v = cv2.cvtColor(g, cv2.COLOR_GRAY2BGR)
        if p > 0:
            pts = (c.reshape(4, 2) * SIZE).astype(np.int32)
            cv2.polylines(v, [pts], True, (0, 255, 0), 1)
            cv2.circle(v, tuple(int(x) for x in pts[0]), 4, (0, 0, 255), -1)
        tiles.append(v)
    rows = [np.concatenate(tiles[i * 8:(i + 1) * 8], axis=1) for i in range(4)]
    cv2.imwrite(out, np.concatenate(rows, axis=0))
