# SPDX-License-Identifier: AGPL-3.0-or-later
"""Composited training frames for page_corners_v4 (S9, round 4): real page pictures laid onto real no-page photographs.

Why. page_corners_v3's misses on held-out photos are the wrong object on notice boards and shelves, flown corners on patterned
rugs and cloths, stacks, and small far-away pages (S8). The real photo sets have few of those, and every one of them carries its
labeller's error. Here a page cut out of a training photograph (perspective-rectified from its label, cut a little inside it so no
table comes along) is laid onto an Open Images photograph of a desk, floor, bed or anything else, under a random camera pose, at
any size from a twentieth of the frame to all of it. The label is the cut's own outline, exact by construction.

Hard cases drawn on purpose:
  small      the page fills 2-12 % of the frame half as often as anything else
  busy       the background is a textured photograph (rug, cloth, shelf, foliage), never a plain table
  rivals     1-3 other page pictures nearby, smaller than the target or cut by the frame: a notice board, a desk of papers;
             the label stays the one whole, largest, most central page
  stack      another page slid under the target, offset and turned; the label stays the top page
  clutter    real.py's objects over corners and edges (OPENSCANNER_CLUTTER rate)
Then real.py's lighting, blur, noise and JPEG damage, and the 192 x 192 squash every sample gets.

Sources (training split only, `held_out_s2`): page pictures from Mendeley corners (CC BY 4.0, less S1's held-out 30 %), SmartDoc ch1
(CC BY 4.0, every *005 document held out), CORD (CC BY 4.0) and the 32 credited Roboflow projects (CC BY 4.0 / MIT / PD);
backgrounds and rivals' fill from Open Images negatives and surfaces (CC BY 2.0, less a hash 3 %). No new data.

Usage: python -I composite.py <out dir> [--chunks 24] [--seed-base 50000000] [--procs 2]   (chunk files as pregen.py writes them)
       python -I composite.py --preview out.png
"""
import argparse
import hashlib
import math
import os
import sys
import time
from multiprocessing import get_context
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import cv2
import numpy as np

import real
from real import DEFAULT_CACHE, DEFAULT_ROOT, NEGATIVE_SETS, _clutter, _degrade, _finish, _read_gray, load_rows, page_sets
from synth import SIZE, _order

CHUNK = 4096
FRAME_LONG = 384
PAGE_LONG = 320
CUT_IN = 0.012  # the cut lies this share of the page inside its label, so no table comes along with a loose label
LIBRARY = Path("D:/OpenScannerData/r4_S9/comp_library.npz")
CLUTTER = float(os.environ.get("OPENSCANNER_CLUTTER", "0.35"))
ASPECTS = [(4, 3), (3, 4), (16, 9), (9, 16), (1, 1), (3, 2), (2, 3)]


def _hash(text):
    return int(hashlib.sha1(text.encode()).hexdigest()[:8], 16) % 100


def held_out_s2(row):
    """S2's fair split: S1's evaluation photographs (SmartDoc *005, Mendeley's hash 30 %) and 3 % of the no-page photos stay out."""
    if not row["present"]:
        return real._hash_pct(row) < 3
    if row["source"] == "smartdoc15_ch1":
        return "005_frame" in row["file"]
    if row["source"] == "mendeley_corners":
        return _hash("m_" + Path(row["file"]).stem) < 30
    return False


def label_ok(corners):
    """The label audit: a convex outline that covers a real part of the photo, no side under 8 % of its opposite, no sliver."""
    q = np.asarray(corners, np.float64).reshape(4, 2)
    def turn(a, b, c):
        return (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
    cross = [turn(q[i], q[(i + 1) % 4], q[(i + 2) % 4]) for i in range(4)]
    if not (all(c > 1e-6 for c in cross) or all(c < -1e-6 for c in cross)):
        return False
    area = 0.5 * abs(np.dot(q[:, 0], np.roll(q[:, 1], 1)) - np.dot(q[:, 1], np.roll(q[:, 0], 1)))
    sides = [np.linalg.norm(q[(i + 1) % 4] - q[i]) for i in range(4)]
    if area < 0.02 or min(sides) < 0.03:
        return False
    if min(sides[0], sides[2]) < 0.4 * max(sides[0], sides[2]) or min(sides[1], sides[3]) < 0.4 * max(sides[1], sides[3]):
        return False
    return True


def build_library(out=LIBRARY):
    """Every usable training page, rectified and cut CUT_IN inside its label, at most PAGE_LONG px; SmartDoc thinned to 1 in 12."""
    rows = [r for r in _all_rows() if r["present"] and not held_out_s2(r)]
    kept, shapes, blobs, meta = 0, [], [], []
    dropped = 0
    for i, r in enumerate(rows):
        if r["source"] == "smartdoc15_ch1" and _hash(r["file"]) % 12:
            continue
        if not label_ok(r["corners"]):
            dropped += 1
            continue
        g = _read_gray(r)
        h, w = g.shape
        q = np.array(r["corners"], np.float64).reshape(4, 2) * [w, h]
        q = _order(q).astype(np.float64)
        c = q.mean(0)
        q = c + (q - c) * (1 - 2 * CUT_IN)
        pw = (np.linalg.norm(q[1] - q[0]) + np.linalg.norm(q[2] - q[3])) / 2
        ph = (np.linalg.norm(q[3] - q[0]) + np.linalg.norm(q[2] - q[1])) / 2
        if min(pw, ph) < 40:
            dropped += 1
            continue
        s = min(1.0, PAGE_LONG / max(pw, ph))
        ow, oh = max(8, int(round(pw * s))), max(8, int(round(ph * s)))
        m = cv2.getPerspectiveTransform(np.float32(q), np.float32([[0, 0], [ow, 0], [ow, oh], [0, oh]]))
        page = cv2.warpPerspective(g, m, (ow, oh), flags=cv2.INTER_AREA if s < 1 else cv2.INTER_LINEAR,
                                   borderMode=cv2.BORDER_REPLICATE)
        blobs.append(page.reshape(-1))
        shapes.append((oh, ow))
        meta.append(f"{r['source']}\t{r['file']}")
        kept += 1
    offsets = np.cumsum([0] + [b.size for b in blobs])
    np.savez(out, data=np.concatenate(blobs), shapes=np.array(shapes, np.int32), offsets=offsets, meta=np.array(meta))
    print(f"library: {kept} pages, {dropped} labels failed the audit or too small, {offsets[-1] / 1e6:.0f} MB")


def _all_rows():
    """Every row of the packed sets (both of real.py's splits); the S2 split is applied by the caller."""
    import json
    pack = str(Path(DEFAULT_CACHE) / "real.bin")
    out = []
    for line in (Path(DEFAULT_CACHE) / "real.jsonl").read_text(encoding="utf-8").splitlines():
        r = json.loads(line)
        r["pack"] = pack
        out.append(r)
    return out


class Library:
    def __init__(self, path=LIBRARY):
        z = np.load(path)
        self.data, self.shapes, self.offsets = z["data"], z["shapes"], z["offsets"]

    def __len__(self):
        return len(self.shapes)

    def page(self, i):
        h, w = self.shapes[i]
        return self.data[self.offsets[i]:self.offsets[i] + h * w].reshape(h, w)


def _pose(rng, pw, ph, fw, fh, fill):
    """Corners of a page pw x ph under a random camera pose, filling `fill` of the frame's span; None if it does not fit."""
    hw, hh = pw / 2.0, ph / 2.0
    pts = np.array([[-hw, -hh, 0], [hw, -hh, 0], [hw, hh, 0], [-hw, hh, 0]], np.float64)
    steep = rng.random() < 0.25
    pitch = math.radians(rng.normal(0, 30 if steep else 14))
    yaw = math.radians(rng.normal(0, 30 if steep else 14))
    roll = math.radians(rng.normal(0, 12)) if rng.random() < 0.8 else rng.uniform(0, 2 * math.pi)
    cx, sx, cy, sy, cz, sz = math.cos(pitch), math.sin(pitch), math.cos(yaw), math.sin(yaw), math.cos(roll), math.sin(roll)
    rot = np.array([[cz, -sz, 0], [sz, cz, 0], [0, 0, 1]]) @ np.array([[cy, 0, sy], [0, 1, 0], [-sy, 0, cy]]) @ \
        np.array([[1, 0, 0], [0, cx, -sx], [0, sx, cx]])
    cam = pts @ rot.T
    depth = max(pw, ph) * rng.uniform(1.2, 2.6)
    cam[:, 2] += depth
    proj = np.stack([depth * cam[:, 0] / cam[:, 2], depth * cam[:, 1] / cam[:, 2]], 1)
    span = proj.max(0) - proj.min(0)
    if span.min() < 1e-3:
        return None
    k = min(fw * fill / span[0], fh * fill / span[1])
    proj = (proj - proj.min(0)) * k
    sp = proj.max(0)
    if sp[0] > fw - 2 or sp[1] > fh - 2:
        return None
    proj += np.array([rng.uniform(1, fw - sp[0] - 1), rng.uniform(1, fh - sp[1] - 1)])
    return proj.astype(np.float32)


def _paste(frame, page, quad, rng, shade, shadow):
    """Lays `page` onto `frame` (float32 gray) at `quad` with an anti-aliased edge, its own light and an optional shadow."""
    fh, fw = frame.shape
    ph, pw = page.shape
    src = np.float32([[0, 0], [pw, 0], [pw, ph], [0, ph]])
    m = cv2.getPerspectiveTransform(src, np.float32(quad))
    warped = cv2.warpPerspective(page.astype(np.float32), m, (fw, fh), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
    up = 4  # the page's coverage drawn at 4x and shrunk: a sub-pixel edge, as a lens gives it
    big = np.zeros((fh * up, fw * up), np.uint8)
    cv2.fillPoly(big, [np.int32(np.round(np.float32(quad) * up))], 255, lineType=cv2.LINE_8)
    alpha = cv2.resize(big, (fw, fh), interpolation=cv2.INTER_AREA).astype(np.float32) / 255.0
    if shadow:
        sh = cv2.GaussianBlur(alpha, (0, 0), float(rng.uniform(1.0, 8.0)))
        sh = np.roll(sh, (int(rng.integers(-6, 7)), int(rng.integers(-6, 7))), axis=(0, 1))
        frame *= 1.0 - rng.uniform(0.1, 0.5) * sh * (1 - alpha)
    yy, xx = np.mgrid[0:fh, 0:fw].astype(np.float32)
    ang = rng.uniform(0, 2 * math.pi)
    t = (xx * math.cos(ang) + yy * math.sin(ang)) / max(fw, fh)
    warped = warped * (shade + rng.uniform(-0.15, 0.15) * t)
    return frame * (1 - alpha) + warped * alpha


def _background(rng, negatives, fw, fh):
    g = _read_gray(negatives[rng.integers(0, len(negatives))]).astype(np.float32)
    h, w = g.shape
    a = fw / fh
    cw = min(w, h * a) * rng.uniform(0.5, 1.0)
    ch = cw / a
    x0, y0 = rng.uniform(0, w - cw), rng.uniform(0, h - ch)
    crop = g[int(y0):int(y0 + ch), int(x0):int(x0 + cw)]
    if rng.random() < 0.5:
        crop = crop[:, ::-1]
    return cv2.resize(crop, (fw, fh), interpolation=cv2.INTER_AREA if crop.shape[1] > fw else cv2.INTER_LINEAR)


def _fill(rng):
    """How much of the frame's span the page takes: small pages (2-12 % of the frame) a third of the time."""
    u = rng.random()
    if u < 0.33:
        return rng.uniform(0.18, 0.4)
    if u < 0.6:
        return rng.uniform(0.4, 0.7)
    return rng.uniform(0.7, 0.98)


def sample(rng, lib, negatives):
    aw, ah = ASPECTS[rng.integers(0, len(ASPECTS))]
    fw, fh = (FRAME_LONG, int(FRAME_LONG * ah / aw)) if aw >= ah else (int(FRAME_LONG * aw / ah), FRAME_LONG)
    frame = _background(rng, negatives, fw, fh)
    page = None
    for _ in range(12):
        page = lib.page(int(rng.integers(0, len(lib))))
        if rng.random() < 0.5:
            page = cv2.rotate(page, cv2.ROTATE_180)
        fill = _fill(rng)
        quad = _pose(rng, page.shape[1], page.shape[0], fw, fh, fill)
        if quad is not None:
            break
    else:
        return None
    bg_level = float(np.median(frame))
    paper = float(np.percentile(page, 90))
    # Paper is usually among the lighter things in view; now and then it is in shade, or matched to a bright surface.
    shade = rng.uniform(0.75, 1.1) if rng.random() < 0.85 else rng.uniform(0.5, 0.75)
    if rng.random() < 0.3:
        shade *= max(0.6, min(1.3, (bg_level + 40) / max(paper, 1)))
    target_span = (quad.max(0) - quad.min(0)).max()
    # Rivals: other pages on the board or desk, smaller than the target, or cut by the frame's edge.
    if rng.random() < 0.4:
        for _ in range(int(rng.integers(1, 4))):
            other = lib.page(int(rng.integers(0, len(lib))))
            oq = _pose(rng, other.shape[1], other.shape[0], fw, fh, rng.uniform(0.2, 0.75) * target_span / max(fw, fh) + 0.05)
            if oq is None:
                continue
            if rng.random() < 0.5:  # pushed partly out of the frame
                oq = oq + (rng.choice([-1, 1], 2) * rng.uniform(0.2, 0.6, 2) * (oq.max(0) - oq.min(0))).astype(np.float32)
            if _overlap(oq, quad) > 0.02:
                continue
            frame = _paste(frame, other, oq, rng, rng.uniform(0.5, 1.1), rng.random() < 0.6)
    if rng.random() < 0.15:  # a stack: another sheet under the target, offset and turned
        other = lib.page(int(rng.integers(0, len(lib))))
        c = quad.mean(0)
        a = math.radians(rng.uniform(-25, 25))
        r = np.float32([[math.cos(a), -math.sin(a)], [math.sin(a), math.cos(a)]])
        under = (quad - c) @ r.T * rng.uniform(0.9, 1.1) + c + rng.normal(0, 0.06 * target_span, 2)
        frame = _paste(frame, other, under.astype(np.float32), rng, rng.uniform(0.5, 1.0), True)
    frame = _paste(frame, page, quad, rng, shade, rng.random() < 0.7)
    g = np.clip(frame, 0, 255).astype(np.uint8)
    if CLUTTER > 0 and rng.random() < CLUTTER:
        src = _read_gray(negatives[rng.integers(0, len(negatives))])
        g = _clutter(rng, g, quad, src)
    g = _finish(rng, _degrade(rng, g))
    corners = np.clip(_order(quad / np.array([fw, fh], np.float32)).reshape(-1), 0, 1).astype(np.float32)
    return g, corners, np.float32(1.0)


def negative(rng, negatives):
    """A no-page frame with the same look as `sample`: 1-3 rectangles cut from other no-page photographs (a framed picture, a screen,
    a window, a box's face) laid on an Open Images photograph under a camera pose, with shadow, sometimes a dark border. So a pasted
    quadrilateral on such a photograph is not by itself a page: paper is."""
    aw, ah = ASPECTS[rng.integers(0, len(ASPECTS))]
    fw, fh = (FRAME_LONG, int(FRAME_LONG * ah / aw)) if aw >= ah else (int(FRAME_LONG * aw / ah), FRAME_LONG)
    frame = _background(rng, negatives, fw, fh)
    for _ in range(int(rng.integers(1, 4))):
        src = _read_gray(negatives[rng.integers(0, len(negatives))])
        h, w = src.shape
        a = rng.uniform(0.6, 1.6)
        cw = int(min(w, h * a) * rng.uniform(0.4, 1.0)); ch = int(cw / a)
        if cw < 16 or ch < 16 or ch > h:
            continue
        x0, y0 = int(rng.integers(0, w - cw + 1)), int(rng.integers(0, h - ch + 1))
        pic = src[y0:y0 + ch, x0:x0 + cw].astype(np.float32)
        if rng.random() < 0.5:  # a frame or a bezel round it
            b = max(2, int(min(cw, ch) * rng.uniform(0.03, 0.12)))
            pic = cv2.copyMakeBorder(pic, b, b, b, b, cv2.BORDER_CONSTANT, value=float(rng.uniform(0, 90)))
        quad = _pose(rng, pic.shape[1], pic.shape[0], fw, fh, _fill(rng))
        if quad is None:
            continue
        frame = _paste(frame, pic, quad, rng, rng.uniform(0.6, 1.1), rng.random() < 0.6)
    g = np.clip(frame, 0, 255).astype(np.uint8)
    if CLUTTER > 0 and rng.random() < CLUTTER:
        g = _clutter(rng, g, None, _read_gray(negatives[rng.integers(0, len(negatives))]))
    return _finish(rng, _degrade(rng, g)), np.zeros(8, np.float32), np.float32(0.0)


def _overlap(a, b):
    """How much of b's area a covers, roughly (on a 64 x 64 raster of their joint box)."""
    lo = np.minimum(a.min(0), b.min(0))
    hi = np.maximum(a.max(0), b.max(0))
    s = 63.0 / max(1e-6, float((hi - lo).max()))
    ma = np.zeros((64, 64), np.uint8)
    mb = np.zeros((64, 64), np.uint8)
    cv2.fillPoly(ma, [np.int32((a - lo) * s)], 1)
    cv2.fillPoly(mb, [np.int32((b - lo) * s)], 1)
    return float((ma & mb).sum()) / max(1.0, float(mb.sum()))


_state = {}


def _init():
    try:
        import psutil
        psutil.Process().nice(psutil.BELOW_NORMAL_PRIORITY_CLASS)
    except (ImportError, OSError, AttributeError):
        pass
    cv2.setNumThreads(1)
    _state["lib"] = Library()
    _state["neg"] = [r for r in _all_rows() if not r["present"] and not held_out_s2(r)]


NEGATIVES_ONLY = os.environ.get("OPENSCANNER_COMP_NEG") == "1"


def draw(seed):
    rng = np.random.default_rng(seed)
    if NEGATIVES_ONLY:
        return negative(rng, _state["neg"])
    for _ in range(4):
        s = sample(rng, _state["lib"], _state["neg"])
        if s is not None:
            return s
    raise RuntimeError(f"seed {seed}: no page could be placed")


def make_chunk(job):
    out, k, base = job
    if (Path(out) / f"chunk_{k:04d}_p.npy").exists():
        return k, "skipped"
    xs = np.empty((CHUNK, SIZE, SIZE), np.uint8)
    cs = np.empty((CHUNK, 8), np.float32)
    ps = np.empty((CHUNK,), np.float32)
    for j in range(CHUNK):
        xs[j], cs[j], ps[j] = draw(base + k * CHUNK + j)
    for name, arr in (("x", xs), ("c", cs), ("p", ps)):
        tmp = Path(out) / f"chunk_{k:04d}_{name}.tmp.npy"
        np.save(tmp, arr)
        os.replace(tmp, Path(out) / f"chunk_{k:04d}_{name}.npy")
    return k, "done"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out", nargs="?")
    ap.add_argument("--chunks", type=int, default=24)
    ap.add_argument("--seed-base", type=int, default=50_000_000)
    ap.add_argument("--procs", type=int, default=2)
    ap.add_argument("--library", action="store_true", help="build the page library and stop")
    ap.add_argument("--preview", default=None)
    a = ap.parse_args()
    if a.library or not LIBRARY.exists():
        build_library()
        if a.library:
            return
    if a.preview:
        _init()
        tiles = []
        for i in range(48):
            g, c, p = draw(a.seed_base + i)
            v = cv2.cvtColor(g, cv2.COLOR_GRAY2BGR)
            cv2.polylines(v, [(c.reshape(4, 2) * SIZE).astype(np.int32)], True, (0, 255, 0), 1)
            tiles.append(v)
        cv2.imwrite(a.preview, np.concatenate([np.concatenate(tiles[i * 8:(i + 1) * 8], 1) for i in range(6)], 0))
        return
    os.makedirs(a.out, exist_ok=True)
    t0 = time.time()
    with get_context("spawn").Pool(a.procs, initializer=_init) as pool:
        for k, msg in pool.imap_unordered(make_chunk, [(a.out, k, a.seed_base) for k in range(a.chunks)]):
            print(f"chunk {k}: {msg} ({time.time() - t0:.0f}s)", flush=True)


if __name__ == "__main__":
    main()
