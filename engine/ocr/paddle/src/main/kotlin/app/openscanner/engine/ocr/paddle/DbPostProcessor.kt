// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

/**
 * Turns the detector's probability map into boxes round the lines of text (M1 1.8-02).
 *
 * The detector (DB, "differentiable binarisation") outputs, for every pixel of a picture, the chance that it is text. The
 * recipe from PaddleOCR is: call everything above [threshold] text; take each connected blob of it; wrap the blob in the
 * smallest rectangle that holds it; throw the rectangle away if it is tiny or if the map is not confident inside it
 * ([boxThreshold], the mean probability over the rectangle); and then **grow** it, because the network's blobs are drawn
 * shrunk inside the letters and a box that touches the ink cuts off ascenders. The growth is
 * `area * unclipRatio / perimeter`, PaddleOCR's own formula, which makes a long thin line grow by its height rather than
 * by its length.
 *
 * It is pure Kotlin so a host test can feed it a hand-drawn map, and so the geometry is the same on every device.
 */
internal class DbPostProcessor(
    private val threshold: Float = DEFAULT_THRESHOLD,
    private val boxThreshold: Float = DEFAULT_BOX_THRESHOLD,
    private val unclipRatio: Float = DEFAULT_UNCLIP_RATIO,
    private val maxCandidates: Int = MAX_CANDIDATES,
    private val minSize: Float = MIN_SIZE,
) {
    /**
     * The text boxes in a [width] x [height] probability map [map], in that map's pixels, in no particular order.
     * Every box is an [OrientedRect] whose [OrientedRect.u] runs along the line.
     */
    fun boxes(map: FloatArray, width: Int, height: Int): List<OrientedRect> {
        require(map.size >= width * height) { "A ${width}x$height map needs ${width * height} values, got ${map.size}" }
        val visited = BooleanArray(width * height)
        val stack = IntArray(width * height)
        val blobs = ArrayList<Blob>()
        for (start in 0 until width * height) {
            if (visited[start] || map[start] <= threshold) continue
            val blob = flood(map, width, height, start, visited, stack)
            if (blob.pixels >= MIN_PIXELS) blobs += blob
        }
        // The largest blobs first: when there are more than [maxCandidates] boxes to make, the lines of text are kept and the
        // specks of noise are the ones left out. Blobs that the geometry rejects do not use up a place.
        blobs.sortByDescending { it.pixels }
        val boxes = ArrayList<OrientedRect>()
        for (blob in blobs) {
            if (boxes.size >= maxCandidates) break
            boxFor(blob, map, width, height)?.let { boxes += it }
        }
        return boxes
    }

    /** One connected blob of text pixels: how many it has, and the pixels on its edge. */
    private class Blob(val pixels: Int, val boundary: List<Pt>)

    /**
     * Flood fill of the blob that [start] is in, eight-connected, collecting its boundary pixels as it goes. [visited] is set for
     * every pixel the blob takes, so the blob is found once.
     */
    private fun flood(map: FloatArray, width: Int, height: Int, start: Int, visited: BooleanArray, stack: IntArray): Blob {
        var top = 0
        stack[top++] = start
        visited[start] = true
        val boundary = ArrayList<Pt>()
        var pixels = 0
        while (top > 0) {
            val index = stack[--top]
            val x = index % width
            val y = index / width
            pixels++
            var edge = false
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) {
                        edge = true
                        continue
                    }
                    val next = ny * width + nx
                    if (map[next] <= threshold) {
                        edge = true
                    } else if (!visited[next]) {
                        visited[next] = true
                        stack[top++] = next
                    }
                }
            }
            if (edge) boundary.add(Pt(x.toFloat(), y.toFloat()))
        }
        return Blob(pixels, boundary)
    }

    /** The grown box round [blob], or null when the geometry or the map's confidence says it is not a line of text. */
    private fun boxFor(blob: Blob, map: FloatArray, width: Int, height: Int): OrientedRect? {
        // The rectangle through the boundary pixels' centres (at +0.5), unpadded: PaddleOCR's cv2.minAreaRect of the contour
        // points, which is the box the model's unclip ratio was tuned on. Padding it by half a pixel a side, as this once did,
        // made every box about 16 % taller than PaddleOCR's after the unclip (round 4, O1), so the letters were read smaller.
        val padded = Hulls.minAreaRect(blob.boundary.map { Pt(it.x + 0.5f, it.y + 0.5f) }) ?: return null
        if (minOf(padded.length, padded.height) < minSize) return null
        if (meanInside(map, width, height, padded) < boxThreshold) return null

        val grown = padded.grown(Hulls.area(padded) * unclipRatio / Hulls.perimeter(padded))
        if (minOf(grown.length, grown.height) < minSize + 2f) return null
        return grown
    }

    /** The mean probability over the pixels the rectangle covers: how sure the map is about the box as a whole. */
    private fun meanInside(map: FloatArray, width: Int, height: Int, rect: OrientedRect): Float {
        val corners = rect.corners()
        val minX = corners.minOf { it.x }.toInt().coerceIn(0, width - 1)
        val maxX = corners.maxOf { it.x }.toInt().coerceIn(0, width - 1)
        val minY = corners.minOf { it.y }.toInt().coerceIn(0, height - 1)
        val maxY = corners.maxOf { it.y }.toInt().coerceIn(0, height - 1)
        var sum = 0.0
        var count = 0
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                if (rect.contains(x + 0.5f, y + 0.5f)) {
                    sum += map[y * width + x]
                    count++
                }
            }
        }
        return if (count == 0) 0f else (sum / count).toFloat()
    }

    companion object {
        const val DEFAULT_THRESHOLD = 0.3f
        const val DEFAULT_BOX_THRESHOLD = 0.6f
        const val DEFAULT_UNCLIP_RATIO = 1.5f
        const val MAX_CANDIDATES = 1000
        const val MIN_SIZE = 3f
        private const val MIN_PIXELS = 4
    }
}
