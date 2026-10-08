# SPDX-License-Identifier: AGPL-3.0-or-later
"""Generate the Quiet glass paper textures (M1 plan 1.2-02).

The design asks for "a pre-baked paper texture (warm graphite in dark mode, warm off-white in
light)" drawn once on its own layer, never animated. This produces the two tiles that ship.

## Why it is a script rather than two committed PNGs with no history

The same reason `tools/licenses/generate-licenses.ps1` exists: an asset nobody can regenerate is an
asset nobody can *review*. A texture is a visual decision, and the numbers behind it -- grain size,
contrast, base tone -- are the decision. They are arguments here rather than pixel values nobody can
read.

## The mistake this version fixes, because it is easy to make twice

The first version wrote the grain into the **alpha channel** over a flat tint, on the theory that the
theme would tint it. It measured beautifully and rendered as nothing: the mean alpha came out at
12/255, so a `drawImage(alpha = 0.05f)` composited roughly 0.2 % of anything. **Grain in the alpha
channel cannot survive being drawn at 5 % opacity** -- the two opacities multiply, and the result is
below the 1/255 quantisation of the surface underneath.

So the tiles now carry the variation in their **colour** and are fully opaque: the dark tile's pixels
move between #131110 and #1A1817, the light tile's between #ECE7DC and #F6F2EA. Drawing one at
`alpha = 1f` reproduces the paper exactly. The token's `textureAlpha` is therefore 1 -- and that is a
real number rather than a knob turned to hide a bug.

## What "tileable" means here, and why it is not a detail

The texture is drawn under a moving `LazyColumn`, so a visible seam repeats every tile and the eye
finds it immediately. `value_noise` wraps its lattice, so the noise at the right edge continues into
the left edge exactly. **A blur would break this** -- a Gaussian at the border samples outside the
tile, which is the classic way a "seamless" texture stops being one. So the seam safety is structural
rather than fixed up afterwards, and `--verify` measures it.

## Usage

    python tools/design/paper-textures/generate_textures.py
    python tools/design/paper-textures/generate_textures.py --verify

Writes `core/designsystem/src/main/res/drawable-nodpi/os_paper_{dark,light}.webp`. `-nodpi` because
a grain is not a size: the density qualifier would rescale a texture whose whole point is that one
pixel is one pixel.
"""

from __future__ import annotations

import argparse
import pathlib
import random

from PIL import Image

# A fixed seed, so the bytes are reproducible. Without it the committed files would change on every
# run and the diff would be noise -- literally.
SEED = 20261008

TILE = 256


def value_noise(seed: int, size: int, cells: int) -> list[list[float]]:
    """Smooth value noise on a wrapping lattice.

    The lattice wraps, which is what makes the result tile: cell `cells` is cell `0`. Sampling is
    bilinear with smoothstep interpolation, so there are no axis-aligned artifacts.
    """
    rng = random.Random(seed)
    lattice = [[rng.random() for _ in range(cells)] for _ in range(cells)]

    def smoothstep(t: float) -> float:
        return t * t * (3.0 - 2.0 * t)

    out: list[list[float]] = []
    scale = cells / size
    for y in range(size):
        row: list[float] = []
        fy = y * scale
        y0 = int(fy) % cells
        y1 = (y0 + 1) % cells
        ty = smoothstep(fy - int(fy))
        for x in range(size):
            fx = x * scale
            x0 = int(fx) % cells
            x1 = (x0 + 1) % cells
            tx = smoothstep(fx - int(fx))
            top = lattice[y0][x0] * (1 - tx) + lattice[y0][x1] * tx
            bottom = lattice[y1][x0] * (1 - tx) + lattice[y1][x1] * tx
            row.append(top * (1 - ty) + bottom * ty)
        out.append(row)
    return out


def fbm(seed: int, size: int, octaves: int, base_cells: int) -> list[list[float]]:
    """Fractal noise: octaves of `value_noise`, each finer and fainter than the last.

    One octave is a blur; paper is grain at several scales. `base_cells` sets the coarsest and each
    octave doubles it, which gives the texture both a visible tooth and a fine speckle.
    """
    total = [[0.0] * size for _ in range(size)]
    amplitude = 1.0
    norm = 0.0
    for octave in range(octaves):
        layer = value_noise(seed + octave, size, base_cells * (2**octave))
        for y in range(size):
            row = total[y]
            lrow = layer[y]
            for x in range(size):
                row[x] += lrow[x] * amplitude
        norm += amplitude
        amplitude *= 0.5
    return [[v / norm for v in row] for row in total]


def build(
    seed: int,
    size: int,
    dark_rgb: tuple[int, int, int],
    light_rgb: tuple[int, int, int],
    contrast: float,
    octaves: int = 4,
) -> Image.Image:
    """One opaque paper tile: grain as a colour excursion between two warm tones.

    Each pixel is a blend of `dark_rgb` and `light_rgb` driven by the noise, so the tile *is* the
    paper and drawing it at full opacity is the whole effect. `contrast` narrows the excursion
    towards the midpoint, which is how the dark theme's grain stays quieter than the light theme's.
    """
    noise = fbm(seed, size, octaves=octaves, base_cells=24)
    # A second, independent field so the result is not simply the luminance of the first: paper grain
    # is not a height map, and reusing one field makes the texture look embossed.
    jitter = fbm(seed + 977, size, octaves=2, base_cells=96)

    image = Image.new("RGB", (size, size))
    pixels = image.load()
    for y in range(size):
        for x in range(size):
            centred = noise[y][x] - 0.5
            speckle = (jitter[y][x] - 0.5) * 0.35
            # 0..1, centred on 0.5, scaled by contrast so a quiet theme stays quiet.
            t = 0.5 + (centred + speckle) * contrast
            t = max(0.0, min(1.0, t))
            pixels[x, y] = tuple(
                int(round(dark_rgb[channel] + (light_rgb[channel] - dark_rgb[channel]) * t))
                for channel in range(3)
            )
    return image


def seam_report(path: pathlib.Path) -> str:
    """Measure the tile's seam continuity and its grain amplitude.

    Both numbers matter and for different reasons. The seam is what stops the texture looking like a
    grid; the amplitude is what stops it being invisible. **The first version of this file passed a
    seam check with flying colours and had an amplitude of under 1/255**, which is why the amplitude
    is measured here too rather than trusted.
    """
    image = Image.open(path).convert("RGB")
    width, height = image.size
    pixels = image.load()

    def diff(a: tuple[int, int, int], b: tuple[int, int, int]) -> int:
        return sum(abs(a[i] - b[i]) for i in range(3))

    seam_v = sum(diff(pixels[0, y], pixels[width - 1, y]) for y in range(height)) / height
    seam_h = sum(diff(pixels[x, 0], pixels[x, height - 1]) for x in range(width)) / width
    inner_v = sum(diff(pixels[5, y], pixels[6, y]) for y in range(height)) / height
    inner_h = sum(diff(pixels[x, 5], pixels[x, 6]) for x in range(width)) / width

    luma = [
        0.2126 * pixels[x, y][0] + 0.7152 * pixels[x, y][1] + 0.0722 * pixels[x, y][2]
        for y in range(0, height, 4)
        for x in range(0, width, 4)
    ]
    mean = sum(luma) / len(luma)
    spread = (sum((v - mean) ** 2 for v in luma) / len(luma)) ** 0.5

    return (
        f"{path.name}: {width}x{height}  seam v={seam_v:.1f} h={seam_h:.1f}  "
        f"inner v={inner_v:.1f} h={inner_h:.1f}  luma mean={mean:.1f} stdev={spread:.2f}"
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--out",
        type=pathlib.Path,
        default=pathlib.Path("core/designsystem/src/main/res/drawable-nodpi"),
        help="directory to write the two tiles into",
    )
    parser.add_argument("--verify", action="store_true", help="measure the committed tiles and exit")
    args = parser.parse_args()

    dark_path = args.out / "os_core_designsystem_paper_dark.webp"
    light_path = args.out / "os_core_designsystem_paper_light.webp"

    if args.verify:
        for path in (dark_path, light_path):
            if not path.is_file():
                raise SystemExit(f"missing {path} -- run without --verify first")
            print(seam_report(path))
        return

    # Warm graphite: the excursion stays between #131110 and #1A1817, so the grain warms the dark
    # theme's surface rather than greying it. `contrast` is low because grain on a dark surface reads
    # as depth and a little goes a long way.
    dark = build(SEED, TILE, dark_rgb=(0x13, 0x11, 0x10), light_rgb=(0x1A, 0x18, 0x17), contrast=0.55)
    # Warm off-white stock, #ECE7DC to #F6F2EA. Higher contrast: paper in light mode is allowed to
    # look like paper, and the same excursion on a light surface is far less assertive anyway.
    light = build(SEED + 1, TILE, dark_rgb=(0xEC, 0xE7, 0xDC), light_rgb=(0xF6, 0xF2, 0xEA), contrast=0.85)

    args.out.mkdir(parents=True, exist_ok=True)
    for path, image in ((dark_path, dark), (light_path, light)):
        # Lossless: a grain is high-frequency detail, and lossy WebP at any sane quality either erases
        # it or turns it into blocking. The file is small either way at 256x256.
        image.save(path, format="WEBP", lossless=True, method=6)
        print(f"{path}  {path.stat().st_size} bytes")
        print("  " + seam_report(path))


if __name__ == "__main__":
    main()
