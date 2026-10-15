# SPDX-License-Identifier: AGPL-3.0-or-later
"""Shared pieces for the real-photo training sets (M1 1.3-13, docs/research/research_notes/detector-training-data.md).

Every fetcher writes the same layout under the data root (default D:/OpenScannerData/detector, or
$OPENSCANNER_DETECTOR_DATA, never inside the repository):

    raw/<source>/...            what was downloaded, untouched
    sets/<source>/images/*.jpg  re-encoded, long edge at most 1024 px
    sets/<source>/labels.jsonl  one line per image (see Writer.add)

Corners are fractions of the image, ordered exactly as synth.py orders them (clockwise from the
top-left-most corner), so a real row and a generated one mean the same thing to the trainer.
"""
import hashlib
import json
import os
import subprocess
import sys
import time
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from synth import _order  # noqa: E402  the one definition of corner order

MAX_SIDE = 1024
ROOT = Path(os.environ.get("OPENSCANNER_DETECTOR_DATA", "D:/OpenScannerData/detector"))


def raw_dir(source):
    d = ROOT / "raw" / source
    d.mkdir(parents=True, exist_ok=True)
    return d


def get_json(url):
    return json.loads(subprocess.run(["curl", "-sfL", url], capture_output=True, check=True).stdout)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def download(url, dest, sha256=None, retries=4):
    """Fetch url to dest with curl (resuming a partial file), and check sha256 when the publisher gives one.

    curl rather than requests: Mendeley's front end challenges python-requests but serves curl.
    """
    dest = Path(dest)
    if dest.exists() and (sha256 is None or sha256_file(dest) == sha256):
        return dest
    part = dest.with_suffix(dest.suffix + ".part")
    for attempt in range(retries):
        r = subprocess.run(["curl", "-sfL", "--retry", "3", "-C", "-", "-o", str(part), url])
        if r.returncode in (0, 33):  # 33: server cannot resume, file already complete
            break
        if attempt == retries - 1:
            raise OSError(f"curl {url} failed with {r.returncode}")
        time.sleep(2 ** attempt)
    part.replace(dest)
    if sha256 is not None and sha256_file(dest) != sha256:
        dest.unlink()
        raise ValueError(f"{url}: checksum mismatch")
    return dest


def ordered_fractions(points_px, w, h):
    """Four (x, y) pixel points -> 8 floats in 0..1 in synth.py's order."""
    p = np.asarray(points_px, np.float32).reshape(4, 2) / np.array([w, h], np.float32)
    return [round(float(v), 6) for v in _order(p).reshape(-1)]


def inside(points_px, w, h, tol=0.01):
    """True when every corner is inside the frame, give or take tol of the long edge."""
    p = np.asarray(points_px, np.float32).reshape(4, 2)
    t = tol * max(w, h)
    return bool((p[:, 0] >= -t).all() and (p[:, 0] <= w + t).all() and (p[:, 1] >= -t).all() and (p[:, 1] <= h + t).all())


class Writer:
    """Re-encodes images into sets/<source>/images and appends their labels."""

    def __init__(self, source):
        self.dir = ROOT / "sets" / source
        (self.dir / "images").mkdir(parents=True, exist_ok=True)
        self.labels = self.dir / "labels.jsonl"
        self.done = set()
        if self.labels.exists():
            good = []
            for line in self.labels.read_text(encoding="utf-8").splitlines():
                try:
                    self.done.add(json.loads(line)["file"])
                    good.append(line)
                except (json.JSONDecodeError, KeyError):  # a line cut off when a run was stopped
                    pass
            self.labels.write_text("".join(l + "\n" for l in good), encoding="utf-8")
        self.f = open(self.labels, "a", encoding="utf-8")
        self.source = source

    def has(self, name):
        return f"images/{name}.jpg" in self.done

    def add(self, name, bgr, corners_px, licence, attribution, origin, **extra):
        """corners_px: four (x, y) in bgr's pixels, or None for a photo with no page in it.

        extra: more fields for the row, e.g. stretched=True for a photo a publisher already squashed square.
        """
        h, w = bgr.shape[:2]
        s = min(1.0, MAX_SIDE / max(w, h))
        if s < 1.0:
            bgr = cv2.resize(bgr, (round(w * s), round(h * s)), interpolation=cv2.INTER_AREA)
        rel = f"images/{name}.jpg"
        ok, buf = cv2.imencode(".jpg", bgr, [cv2.IMWRITE_JPEG_QUALITY, 92])
        assert ok
        (self.dir / rel).write_bytes(buf.tobytes())
        row = {
            "file": rel,
            "sha256": hashlib.sha256(buf.tobytes()).hexdigest(),
            "w": bgr.shape[1],
            "h": bgr.shape[0],
            "present": corners_px is not None,
            "corners": ordered_fractions(corners_px, w, h) if corners_px is not None else None,
            "source": self.source,
            "licence": licence,
            "attribution": attribution,
            "origin": origin,
            **extra,
        }
        self.f.write(json.dumps(row, ensure_ascii=False) + "\n")
        self.f.flush()
        self.done.add(rel)

    def close(self):
        self.f.close()
