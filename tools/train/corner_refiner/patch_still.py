import os
ROOT = r"B:/Github Projects/OpenScanner/OpenScanner/"
p = ROOT + "core/domain/src/main/kotlin/app/openscanner/core/domain/imaging/StillDetector.kt"
s = open(p, encoding="utf-8").read()
i = s.index("    /** The usable detection in [still] (upright luminance at about [DECODE_EDGE]), refined; null when there is no page. */")
j = s.index("    /** True when every turn of the outline goes the same way: four corners that still make a page. */")
new = '''    /** How much the outline's box is grown on every side before the page is looked for again inside it (S1). */
    const val REDETECT_GROW = 0.15f

    private const val MIN_CROP = 32

    /** The usable detection in [still] (upright luminance at about [DECODE_EDGE]), refined; null when there is no page. */
    suspend fun detect(registry: DetectorRegistry, still: LumaImage, hints: DetectionHints): Detection? {
        val small = still.shrunkTo(DETECTION_EDGE)
        val found = registry.detectUntracked(small, hints).takeIf { it.isUsable } ?: return null
        return found.copy(quad = refine(registry, still, found.quad, small))
    }

    /**
     * [quad] (fractions of [still], upright luminance at about [DECODE_EDGE]) put on the page's real corners and edges (S1):
     * 1. the detector looks again at the still cropped to the outline's box grown by [REDETECT_GROW], where the page fills
     *    its 192-pixel view and a neighbouring object no longer competes;
     * 2. each corner is moved by the corner model on the still at [DETECTION_EDGE], where it lands one to three pixels from
     *    the true corner on most pages;
     * 3. each side is fitted to the edge the still shows within a narrow band, which straightens what is left.
     * Without the corner model (none bundled, or it failed) the sides are looked for in the full band, as before.
     *
     * Measured end to end on held-out photographs (`audit/S1.md`), against the edge fit alone: SmartDoc pages tilted by more
     * than 2 degrees after straightening went from 19 % to 4 %, Mendeley's from 36 % to 30 %; by more than 4 degrees from
     * 14 % to 2 % and from 24 % to 21 %.
     */
    suspend fun refine(registry: DetectorRegistry?, still: LumaImage, quad: Quad, small: LumaImage? = null): Quad =
        refineSteps(registry, still, quad, small).third

    /**
     * [refine], and whether the outline is probably not the page ([OutlineCheck], S1-D02): a wrong object, a second document,
     * a page half missed. A doubtful outline should open the crop check with its corners to fix rather than be taken as it is.
     */
    suspend fun refineChecked(
        registry: DetectorRegistry?,
        still: LumaImage,
        quad: Quad,
        small: LumaImage? = null,
    ): CheckedOutline {
        val (found, placed, fitted) = refineSteps(registry, still, quad, small)
        return CheckedOutline(fitted, OutlineCheck.isDoubtful(still, found, placed, fitted))
    }

    /** The outline found again in its box, the corner model's outline (null when it did not run), and the fitted one. */
    private suspend fun refineSteps(
        registry: DetectorRegistry?,
        still: LumaImage,
        quad: Quad,
        small: LumaImage?,
    ): Triple<Quad, Quad?, Quad> {
        val found = registry?.let { redetect(it, still, quad) } ?: quad
        val placed = registry?.refineCorners(small ?: still.shrunkTo(DETECTION_EDGE), found)?.takeIf { it.isConvexOutline() }
        val fitted = if (placed != null) {
            QuadRefiner.refine(still, placed, QuadRefiner.NARROW_BAND)
        } else {
            QuadRefiner.refine(still, found)
        }
        return Triple(found, placed, fitted)
    }

    /**
     * The page found again in [still] cropped to [quad]'s box grown by [REDETECT_GROW] of its size on each side, back in
     * fractions of [still]; null when the box is too small or nothing usable is found there. Measured with the corner model
     * and the narrow fit after it (held out): Mendeley pages tilted over 2 degrees 34.0 % -> 30.4 %, SmartDoc 7.9 % -> 3.7 %.
     */
    private suspend fun redetect(registry: DetectorRegistry, still: LumaImage, quad: Quad): Quad? {
        val w = still.width
        val h = still.height
        val xs = quad.points.map { it.x * w }
        val ys = quad.points.map { it.y * h }
        val boxW = xs.max() - xs.min()
        val boxH = ys.max() - ys.min()
        val x0 = maxOf(0f, xs.min() - REDETECT_GROW * boxW).toInt()
        val y0 = maxOf(0f, ys.min() - REDETECT_GROW * boxH).toInt()
        val x1 = minOf(w.toFloat(), xs.max() + REDETECT_GROW * boxW).toInt()
        val y1 = minOf(h.toFloat(), ys.max() + REDETECT_GROW * boxH).toInt()
        if (x1 - x0 <= MIN_CROP || y1 - y0 <= MIN_CROP) return null
        val cw = x1 - x0
        val ch = y1 - y0
        val crop = ByteArray(cw * ch)
        for (y in 0 until ch) System.arraycopy(still.luminance, (y0 + y) * w + x0, crop, y * cw, cw)
        val again = registry.detectUntracked(LumaImage(cw, ch, crop).shrunkTo(DETECTION_EDGE)).takeIf { it.isUsable }
            ?: return null
        val p = again.quad.points.map { Point((it.x * cw + x0) / w, (it.y * ch + y0) / h) }
        return Quad(p[0], p[1], p[2], p[3]).takeIf { it.isConvexOutline() }
    }

'''
s = s[:i] + new + s[j:]
s = s.replace("import app.openscanner.core.model.Quad\n", "import app.openscanner.core.model.Point\nimport app.openscanner.core.model.Quad\n", 1)
open(p, "w", encoding="utf-8", newline="\n").write(s)
p = ROOT + "feature/camera/impl/src/main/kotlin/app/openscanner/feature/camera/impl/CameraViewModel.kt"
s = open(p, encoding="utf-8").read()
old = "                    registry.detect(still.shrunkTo(StillOutline.DETECTION_EDGE), hints).takeIf { it.isUsable }?.quad"
assert old in s
s = s.replace(old, "                    registry.detectUntracked(still.shrunkTo(StillOutline.DETECTION_EDGE), hints).takeIf { it.isUsable }?.quad")
open(p, "w", encoding="utf-8", newline="\n").write(s)
print("ok")
