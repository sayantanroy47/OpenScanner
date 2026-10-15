# SPDX-License-Identifier: AGPL-3.0-or-later
"""Real photographs for the page-corner detector (M1 1.3-13), mixed with synth.py's frames by train.py.

Reads the sets prepared by data/fetch_*.py (labels in synth.py's corner order, licences recorded per row;
see docs/research/research_notes/detector-training-data.md) and turns each into a training frame the way the
app sees one: grayscale, the whole frame squashed to SIZE x SIZE.

Three kinds of sample come out:
  page      a photographed page, cropped so all four corners stay in frame, tilted a little, flipped or
            turned a quarter, then lit, blurred, noised and JPEG-damaged like the generated frames
  negative  an Open Images photograph with no page in it
  empty     a crop of a page photograph that leaves the page out: a real desk, floor or wall, which is
            what the app sees between pages and where page_corners_v1 reports pages that are not there

The split is fixed by file, never by frame: SmartDoc's background05 videos and a hash-chosen 8 % of every
other set are held out, so near-identical neighbouring frames cannot sit on both sides (see HOLDOUT).

With OPENSCANNER_CLUTTER=<probability> every kind of sample may also get one to three real objects laid over it
(_clutter): cut from a no-page photograph, shaped like a mug, a pen, a phone, a hand or a cable, with a soft edge and
sometimes a shadow. On a page they go over its corners and edges and onto it, and the label keeps the true
corners, so the model learns to finish a page's outline under whatever lies on it. Negatives get them as often,
so a pasted object is never a sign of a page.
"""
import hashlib
import json
import math
import os
from pathlib import Path

import cv2
import numpy as np

from synth import SIZE, _order

DEFAULT_ROOT = Path("D:/OpenScannerData/detector")
# data/pack.py's single-file copy of the sets on an SSD; used when present (the sets themselves sit on a
# spinning disk, where a training run's random reads stall it).
DEFAULT_CACHE = Path("B:/OpenScannerData/detector-cache")
NEGATIVE_SETS = ("openimages_negatives", "openimages_surfaces")
# How much of the page draws each family of sets gets; a family is a set name or a prefix ending in "__".
PAGE_FAMILIES = (("roboflow__", 0.60), ("mendeley_corners", 0.18), ("smartdoc15_ch1", 0.12), ("cord", 0.10))


def page_sets(root=None):
    """Every prepared set that is not a negative set (the Roboflow projects are one set each)."""
    root = Path(root or DEFAULT_ROOT)
    return tuple(sorted(p.name for p in (root / "sets").iterdir()
                        if (p / "labels.jsonl").exists() and p.name not in NEGATIVE_SETS))


def family_of(source):
    for fam, _ in PAGE_FAMILIES:
        if source == fam or (fam.endswith("__") and source.startswith(fam)):
            return fam
    return None
ASPECTS = [(4, 3), (3, 4), (16, 9), (9, 16), (1, 1), (3, 2), (2, 3)]
WORK = 512  # long edge the photo is decoded at before cropping; the output is SIZE


# Which photographs are kept out of training. "v2b" (the default, so page_corners_v2 stays reproducible): SmartDoc's
# background05 and a hash-chosen 8 % of every other set. "final": every page photograph is trained on except
# background05's *005 documents (one per document type, 6 of its 30) - a clutter check on documents the model never
# saw - and a hash-chosen 3 % of the no-page sets stays out so the false-page rate can still be watched.
HOLDOUT = os.environ.get("OPENSCANNER_HOLDOUT", "v2b")
CLUTTER = float(os.environ.get("OPENSCANNER_CLUTTER", "0"))


def _hash_pct(row):
    return int(hashlib.sha1(row["file"].encode()).hexdigest()[:8], 16) % 100


def held_out(row):
    if HOLDOUT == "final":
        if not row["present"]:
            return _hash_pct(row) < 3
        return row["source"] == "smartdoc15_ch1" and "background05" in row["file"] and "005_frame" in row["file"]
    if row["source"] == "smartdoc15_ch1":
        return "background05" in row["file"]
    return _hash_pct(row) < 8


def load_rows(root, sets, split, cache=DEFAULT_CACHE):
    index = Path(cache) / "real.jsonl" if cache else None
    if index is not None and index.exists():
        pack = str(Path(cache) / "real.bin")
        rows = []
        for line in index.read_text(encoding="utf-8").splitlines():
            r = json.loads(line)
            if r["source"] in sets and held_out(r) == (split == "val"):
                r["pack"] = pack
                rows.append(r)
        return rows
    rows = []
    for s in sets:
        f = Path(root) / "sets" / s / "labels.jsonl"
        for line in f.read_text(encoding="utf-8").splitlines():
            r = json.loads(line)
            if held_out(r) == (split == "val"):
                r["path"] = str(Path(root) / "sets" / s / r["file"])
                rows.append(r)
    return rows


_packs = {}


def _read_gray(row):
    if "pack" in row:  # already grayscale at WORK px
        f = _packs.get(row["pack"])
        if f is None:
            f = _packs[row["pack"]] = open(row["pack"], "rb")
        f.seek(row["offset"])
        return cv2.imdecode(np.frombuffer(f.read(row["length"]), np.uint8), cv2.IMREAD_GRAYSCALE)
    # The prepared images are at most 1024 px, so decoding at half size lands on WORK without a resize.
    g = cv2.imread(row["path"], cv2.IMREAD_REDUCED_GRAYSCALE_2)
    h, w = g.shape
    s = WORK / max(h, w)
    if s < 1:
        g = cv2.resize(g, (round(w * s), round(h * s)), interpolation=cv2.INTER_AREA)
    return g


def _degrade(rng, g):
    """The same kinds of damage synth.py applies after it draws a frame."""
    g = g.astype(np.float32)
    g = g * rng.uniform(0.6, 1.25) + rng.uniform(-30, 30)
    if rng.random() < 0.4:
        ang = rng.uniform(0, 2 * math.pi)
        yy, xx = np.mgrid[0:g.shape[0], 0:g.shape[1]].astype(np.float32)
        t = (xx * math.cos(ang) + yy * math.sin(ang)) / max(g.shape)
        g = g * (1 + rng.uniform(-0.35, 0.35) * t)
    g = np.clip(g, 0, 255).astype(np.uint8)
    if rng.random() < 0.35:
        k = int(rng.integers(1, 4)) * 2 + 1
        if rng.random() < 0.5:
            g = cv2.GaussianBlur(g, (k, k), 0)
        else:
            kernel = np.zeros((k, k), np.float32)
            kernel[k // 2, :] = 1.0 / k
            m = cv2.getRotationMatrix2D((k / 2 - 0.5, k / 2 - 0.5), float(rng.uniform(0, 180)), 1.0)
            g = cv2.filter2D(g, -1, cv2.warpAffine(kernel, m, (k, k)))
    gamma = rng.uniform(0.7, 1.5)
    g = (255.0 * (g.astype(np.float32) / 255.0) ** gamma).astype(np.uint8)
    g = np.clip(g.astype(np.float32) + rng.normal(0, rng.uniform(0, 6), g.shape), 0, 255).astype(np.uint8)
    return g


def _finish(rng, g):
    g = cv2.resize(g, (SIZE, SIZE), interpolation=cv2.INTER_AREA)
    if rng.random() < 0.5:
        ok, enc = cv2.imencode(".jpg", g, [cv2.IMWRITE_JPEG_QUALITY, int(rng.integers(35, 95))])
        g = cv2.imdecode(enc, cv2.IMREAD_GRAYSCALE)
    return g


def _turn(rng, g, pts):
    """A quarter turn (sometimes) and a mirror (sometimes); pts follow the pixels."""
    h, w = g.shape
    k = int(rng.integers(0, 4)) if rng.random() < 0.3 else 0
    for _ in range(k):  # 90 degrees clockwise: (x, y) -> (h - 1 - y, x)
        g = cv2.rotate(g, cv2.ROTATE_90_CLOCKWISE)
        if pts is not None:
            pts = np.stack([h - 1 - pts[:, 1], pts[:, 0]], 1)
        h, w = g.shape
    if rng.random() < 0.5:
        g = g[:, ::-1].copy()
        if pts is not None:
            pts = np.stack([w - 1 - pts[:, 0], pts[:, 1]], 1)
    return g, pts


def _aspect_window(rng, w, h, must=None, min_frac=0.45, aspects=ASPECTS):
    """A crop of a random camera aspect; if must=(x0, y0, x1, y1) it has to contain that box."""
    for i in rng.permutation(len(aspects)):
        aw, ah = aspects[i]
        max_w = min(w, h * aw / ah)  # the largest window of this aspect that fits
        need_w = 0.0
        if must is not None:
            need_w = max(must[2] - must[0], (must[3] - must[1]) * aw / ah) + 2
        if need_w > max_w:
            continue
        cw = rng.uniform(max(min_frac * max_w, need_w), max_w)
        ch = cw * ah / aw
        if must is not None:  # cw covers the box, so these ranges are never empty
            x0 = rng.uniform(max(0.0, must[2] - cw), min(w - cw, must[0]))
            y0 = rng.uniform(max(0.0, must[3] - ch), min(h - ch, must[1]))
        else:
            x0, y0 = rng.uniform(0, w - cw), rng.uniform(0, h - ch)
        return int(x0), int(y0), min(w, int(math.ceil(x0 + cw))), min(h, int(math.ceil(y0 + ch)))
    return 0, 0, w, h


def _object_mask(rng, h, w, cx, cy, size):
    """A filled outline about `size` px across centred near (cx, cy), as float 0..1 with a soft edge."""
    m = np.zeros((h, w), np.uint8)
    kind = rng.integers(0, 5)
    ang = float(rng.uniform(0, 180))
    if kind == 4:  # a cable: a thin smooth curve through (cx, cy) running a long way across the frame
        d = np.array([math.cos(math.radians(ang)), math.sin(math.radians(ang))])
        knots = np.array([cx, cy]) + np.outer(np.linspace(-1, 1, 5), d) * max(h, w) * rng.uniform(0.4, 1.0)
        knots += rng.normal(0, size * 0.6, knots.shape)
        t = np.linspace(0, 1, 64)
        curve = sum(math.comb(4, i) * np.outer(t ** i * (1 - t) ** (4 - i), knots[i]) for i in range(5))  # Bezier
        cv2.polylines(m, [np.int32(curve)], False, 255, max(2, int(min(h, w) * rng.uniform(0.006, 0.015))))
    elif kind == 0:  # a disc: mug, cup seen from above, roll of tape
        axes = (max(2, int(size / 2)), max(2, int(size / 2 * rng.uniform(0.6, 1.0))))
        cv2.ellipse(m, (int(cx), int(cy)), axes, ang, 0, 360, 255, -1)
    elif kind == 1:  # a long bar: pen, pencil, ruler
        rect = ((float(cx), float(cy)), (size * rng.uniform(1.5, 3.0), max(3.0, size * rng.uniform(0.06, 0.15))), ang)
        cv2.fillPoly(m, [np.int32(cv2.boxPoints(rect))], 255)
    elif kind == 2:  # a slab: phone, wallet, stapler
        rect = ((float(cx), float(cy)), (size, size * rng.uniform(0.4, 0.7)), ang)
        cv2.fillPoly(m, [np.int32(cv2.boxPoints(rect))], 255)
    else:  # a blob: hand, cloth, bag
        n = int(rng.integers(8, 15))
        a = np.sort(rng.uniform(0, 2 * math.pi, n))
        r = size / 2 * rng.uniform(0.5, 1.0, n)
        cv2.fillPoly(m, [np.int32(np.stack([cx + r * np.cos(a), cy + r * np.sin(a)], 1))], 255)
    return cv2.GaussianBlur(m, (0, 0), float(rng.uniform(0.6, 2.0))).astype(np.float32) / 255.0


def _texture(rng, src, h, w):
    """An h x w stretch of a no-page photograph, or a plain, lightly shaded surface, to colour an object with."""
    if rng.random() < 0.25:
        yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
        return rng.uniform(20, 235) + rng.uniform(-25, 25) * (xx / w) + rng.uniform(-25, 25) * (yy / h)
    sh, sw = src.shape
    k = max(h / sh, w / sw) * rng.uniform(1.0, 2.0)  # enlarged so the window fits, and to vary the grain
    if k > 1:
        src = cv2.resize(src, (int(math.ceil(sw * k)), int(math.ceil(sh * k))), interpolation=cv2.INTER_LINEAR)
        sh, sw = src.shape
    y0, x0 = int(rng.integers(0, sh - h + 1)), int(rng.integers(0, sw - w + 1))
    return src[y0:y0 + h, x0:x0 + w].astype(np.float32) * rng.uniform(0.6, 1.3) + rng.uniform(-30, 30)


def _clutter(rng, g, pts, src):
    """Lays one to three objects over g (see the module notes); pts, the page corners in g's pixels, stay as they are.

    On a page an object goes over a corner (half the time), across an edge or onto the page, and no more are added
    once they would cover 40 % of the page, so there is always a page left to find.
    """
    h, w = g.shape
    out = g.astype(np.float32)
    if pts is not None:
        page = np.zeros((h, w), np.float32)
        cv2.fillPoly(page, [np.int32(np.round(pts))], 1.0)
        page_area = max(1.0, float(page.sum()))
    covered = np.zeros((h, w), np.float32)
    for _ in range(int(rng.integers(1, 4))):
        size = rng.uniform(0.08, 0.45) * min(h, w)
        if pts is None:
            cx, cy = rng.uniform(0, w), rng.uniform(0, h)
        else:
            u = rng.random()
            if u < 0.5:  # over a corner
                cx, cy = pts[rng.integers(0, 4)] + rng.normal(0, size / 4, 2)
            elif u < 0.8:  # across an edge
                i = int(rng.integers(0, 4))
                cx, cy = pts[i] + rng.uniform(0.15, 0.85) * (pts[(i + 1) % 4] - pts[i]) + rng.normal(0, size / 4, 2)
            else:  # lying on the page
                cx, cy = rng.dirichlet(np.ones(4)) @ pts
        m = _object_mask(rng, h, w, cx, cy, size)
        if pts is not None and (np.maximum(covered, m) * page).sum() > 0.4 * page_area:
            break
        if rng.random() < 0.5:  # a soft shadow beside it
            dx, dy = rng.normal(0, size * 0.08, 2)
            shadow = cv2.warpAffine(m, np.float32([[1, 0, dx], [0, 1, dy]]), (w, h))
            shadow = cv2.GaussianBlur(shadow, (0, 0), float(size * rng.uniform(0.04, 0.12)) + 0.5)
            out *= 1 - rng.uniform(0.15, 0.45) * shadow
        out = out * (1 - m) + _texture(rng, src, h, w) * m
        covered = np.maximum(covered, m)
    return np.clip(out, 0, 255).astype(np.uint8)


def page_sample(rng, row, clutter_src=None):
    g = _read_gray(row)
    h, w = g.shape
    pts = np.array(row["corners"], np.float32).reshape(4, 2) * np.array([w, h], np.float32)
    g, pts = _turn(rng, g, pts)
    h, w = g.shape
    if rng.random() < 0.6:  # a small tilt and a little perspective, corners follow
        c = np.array([w / 2, h / 2], np.float32)
        src = np.array([[0, 0], [w, 0], [w, h], [0, h]], np.float32)
        jitter = rng.normal(0, 0.03, (4, 2)).astype(np.float32) * np.array([w, h], np.float32)
        rot = math.radians(rng.uniform(-12, 12))
        r = np.array([[math.cos(rot), -math.sin(rot)], [math.sin(rot), math.cos(rot)]], np.float32)
        dst = (src - c) @ r.T + c + jitter
        m = cv2.getPerspectiveTransform(src, dst)
        moved = cv2.perspectiveTransform(pts[None], m)[0]
        if (moved[:, 0] >= 0).all() and (moved[:, 0] < w).all() and (moved[:, 1] >= 0).all() and (moved[:, 1] < h).all():
            g = cv2.warpPerspective(g, m, (w, h), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)
            pts = moved
    box = (max(0.0, pts[:, 0].min()), max(0.0, pts[:, 1].min()), min(w, pts[:, 0].max()), min(h, pts[:, 1].max()))
    # A photo its publisher already squashed square keeps square crops: squashed again to SIZE x SIZE it then
    # has the geometry the app gives a camera frame, instead of being squashed twice.
    square = row.get("stretched", False)
    x0, y0, x1, y1 = _aspect_window(rng, w, h, must=box, aspects=[(1, 1)] if square else ASPECTS)
    g = g[y0:y1, x0:x1]
    pts = pts - np.array([x0, y0], np.float32)
    ch, cw = g.shape
    if clutter_src is not None:
        g = _clutter(rng, g, pts, clutter_src)
    g = _finish(rng, _degrade(rng, g))
    corners = np.clip(_order(pts / np.array([cw, ch], np.float32)).reshape(-1), 0.0, 1.0).astype(np.float32)
    return g, corners, np.float32(1.0)


def empty_sample(rng, row, clutter_src=None):
    """A crop of a page photograph that does not touch the page, or None when there is no room."""
    g = _read_gray(row)
    h, w = g.shape
    pts = np.array(row["corners"], np.float32).reshape(4, 2) * np.array([w, h], np.float32)
    bx0, by0, bx1, by1 = pts[:, 0].min(), pts[:, 1].min(), pts[:, 0].max(), pts[:, 1].max()
    margin = 0.02 * max(w, h)
    for _ in range(12):
        x0, y0, x1, y1 = _aspect_window(rng, w, h, min_frac=0.3)
        if x1 < bx0 - margin or x0 > bx1 + margin or y1 < by0 - margin or y0 > by1 + margin:
            crop = g[y0:y1, x0:x1]
            if min(crop.shape) >= 64:
                crop, _ = _turn(rng, crop, None)
                if clutter_src is not None:
                    crop = _clutter(rng, crop, None, clutter_src)
                return _finish(rng, _degrade(rng, crop)), np.zeros(8, np.float32), np.float32(0.0)
    return None


def negative_sample(rng, row, clutter_src=None):
    g = _read_gray(row)
    g, _ = _turn(rng, g, None)
    h, w = g.shape
    x0, y0, x1, y1 = _aspect_window(rng, w, h, min_frac=0.5)
    g = g[y0:y1, x0:x1]
    if clutter_src is not None:
        g = _clutter(rng, g, None, clutter_src)
    return _finish(rng, _degrade(rng, g)), np.zeros(8, np.float32), np.float32(0.0)


class RealData:
    """Draws one real sample from a seed: page 70 %, negative 18 %, empty 12 % (falls back to a negative), each
    with clutter laid over it at the rate `clutter` (default OPENSCANNER_CLUTTER, off)."""

    def __init__(self, root=DEFAULT_ROOT, split="train", cache=DEFAULT_CACHE, clutter=None):
        self.clutter = CLUTTER if clutter is None else clutter
        self.pages = load_rows(root, page_sets(root), split, cache)
        self.negatives = load_rows(root, NEGATIVE_SETS, split, cache)
        by_source = {}
        for r in self.pages:
            by_source.setdefault(r["source"], []).append(r)
        # Weight the sets so SmartDoc's 6,000 near-repeats do not drown Mendeley's variety.
        by_family = {}
        for src, rows in by_source.items():
            fam = family_of(src)
            if fam is not None:
                by_family.setdefault(fam, []).extend(rows)
        self.page_mix = [(by_family[f], wgt) for f, wgt in PAGE_FAMILIES if f in by_family]
        total = sum(wgt for _, wgt in self.page_mix)
        self.page_mix = [(rows, wgt / total) for rows, wgt in self.page_mix]

    def _page_row(self, rng):
        u, acc = rng.random(), 0.0
        for rows, wgt in self.page_mix:
            acc += wgt
            if u <= acc:
                return rows[rng.integers(0, len(rows))]
        return self.page_mix[-1][0][rng.integers(0, len(self.page_mix[-1][0]))]

    def sample(self, seed):
        rng = np.random.default_rng(seed)
        u = rng.random()
        # Whether to add clutter, and what to cut it from, come from a generator of their own, so with clutter off
        # every sample is exactly what it was before clutter existed.
        crng = np.random.default_rng([seed, 2])
        src = None
        if self.clutter > 0 and crng.random() < self.clutter:
            src = _read_gray(self.negatives[crng.integers(0, len(self.negatives))])
        if u < 0.70:
            return page_sample(rng, self._page_row(rng), src)
        if u < 0.82:
            s = empty_sample(rng, self._page_row(rng), src)
            if s is not None:
                return s
        return negative_sample(rng, self.negatives[rng.integers(0, len(self.negatives))], src)


if __name__ == "__main__":
    import sys

    data = RealData(split=sys.argv[2] if len(sys.argv) > 2 else "train")
    print(f"pages {len(data.pages)}, negatives {len(data.negatives)}")
    tiles = []
    for i in range(32):
        g, c, p = data.sample(5000 + i)
        v = cv2.cvtColor(g, cv2.COLOR_GRAY2BGR)
        if p > 0:
            q = (c.reshape(4, 2) * SIZE).astype(np.int32)
            cv2.polylines(v, [q], True, (0, 255, 0), 1)
            cv2.circle(v, tuple(int(x) for x in q[0]), 4, (0, 0, 255), -1)
        tiles.append(v)
    cv2.imwrite(sys.argv[1] if len(sys.argv) > 1 else "real_preview.png",
                np.concatenate([np.concatenate(tiles[i * 8:(i + 1) * 8], 1) for i in range(4)], 0))
