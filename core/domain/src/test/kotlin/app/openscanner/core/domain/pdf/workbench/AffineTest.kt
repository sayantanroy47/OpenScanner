// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AffineTest {
    private fun assertPoint(actual: Pair<Float, Float>, x: Float, y: Float) {
        assertThat(actual.first).isWithin(1e-3f).of(x)
        assertThat(actual.second).isWithin(1e-3f).of(y)
    }

    @Test
    fun `the identity leaves a point where it is`() {
        assertPoint(Affine.IDENTITY.apply(3f, -4f), 3f, -4f)
    }

    @Test
    fun `then applies the first transform first`() {
        val moveThenDouble = Affine.translate(10f, 0f).then(Affine.scale(2f, 2f))
        val doubleThenMove = Affine.scale(2f, 2f).then(Affine.translate(10f, 0f))

        assertPoint(moveThenDouble.apply(1f, 1f), 22f, 2f)
        assertPoint(doubleThenMove.apply(1f, 1f), 12f, 2f)
    }

    @Test
    fun `a quarter turn counter-clockwise takes x onto y`() {
        assertPoint(Affine.rotate(90f).apply(1f, 0f), 0f, 1f)
    }

    @Test
    fun `the cm operands are the six matrix numbers, trimmed`() {
        assertThat(Affine.translate(10f, 20.5f).toCm()).isEqualTo("1 0 0 1 10 20.5")
    }

    @Test
    fun `numbers in an operand are plain decimals with no trailing zeros`() {
        assertThat(Affine.scale(0.5f, 2f).toCm()).isEqualTo("0.5 0 0 2 0 0")
    }

    @Test
    fun `a stretch maps the corners of one box onto the corners of another`() {
        val map = Affine.stretch(Box(0f, 0f, 100f, 200f), Box(10f, 10f, 60f, 110f))

        assertPoint(map.apply(0f, 0f), 10f, 10f)
        assertPoint(map.apply(100f, 200f), 60f, 110f)
        assertPoint(map.apply(50f, 100f), 35f, 60f)
    }

    @Test
    fun `fit keeps the aspect ratio and centres the source`() {
        // A 200 by 100 source into a 100 by 100 box: scaled by one half to 100 by 50, centred vertically.
        val map = PageGeometry.fit(Box(0f, 0f, 200f, 100f), Box(0f, 0f, 100f, 100f), FitMode.FIT)

        assertPoint(map.apply(0f, 0f), 0f, 25f)
        assertPoint(map.apply(200f, 100f), 100f, 75f)
    }

    @Test
    fun `fill covers the target and the overflow is outside it`() {
        // A 200 by 100 source into a 100 by 100 box: scaled by one to cover, so it is 200 wide and 100 tall, centred on x.
        val map = PageGeometry.fit(Box(0f, 0f, 200f, 100f), Box(0f, 0f, 100f, 100f), FitMode.FILL)

        assertPoint(map.apply(0f, 0f), -50f, 0f)
        assertPoint(map.apply(200f, 100f), 150f, 100f)
    }

    @Test
    fun `stretch fits the source exactly to the target`() {
        val map = PageGeometry.fit(Box(0f, 0f, 200f, 100f), Box(0f, 0f, 100f, 100f), FitMode.STRETCH)

        assertPoint(map.apply(200f, 100f), 100f, 100f)
    }

    @Test
    fun `original keeps the source size with its corner at the target corner`() {
        val map = PageGeometry.fit(Box(0f, 0f, 200f, 100f), Box(30f, 40f, 500f, 500f), FitMode.ORIGINAL)

        assertPoint(map.apply(0f, 0f), 30f, 40f)
        assertPoint(map.apply(200f, 100f), 230f, 140f)
    }

    @Test
    fun `a source with an empty box is not fitted anywhere`() {
        assertThat(PageGeometry.fit(Box(0f, 0f, 0f, 100f), Box(0f, 0f, 100f, 100f), FitMode.FIT)).isEqualTo(Affine.IDENTITY)
    }

    @Test
    fun `a quarter turn swaps the displayed width and height`() {
        val box = Box(0f, 0f, 300f, 200f)

        assertThat(PageGeometry.displayedSize(box, 0)).isEqualTo(Pair(300f, 200f))
        assertThat(PageGeometry.displayedSize(box, 90)).isEqualTo(Pair(200f, 300f))
        assertThat(PageGeometry.displayedSize(box, 180)).isEqualTo(Pair(300f, 200f))
        assertThat(PageGeometry.displayedSize(box, 270)).isEqualTo(Pair(200f, 300f))
    }

    @Test
    fun `rotation is normalised, so minus ninety is two hundred and seventy`() {
        assertThat(PageGeometry.normalise(-90)).isEqualTo(270)
        assertThat(PageGeometry.normalise(450)).isEqualTo(90)
        assertThat(PageGeometry.normalise(0)).isEqualTo(0)
    }

    @Test
    fun `the displayed frame of a rotated page starts at the origin and fills the displayed size`() {
        val box = Box(10f, 20f, 310f, 220f) // 300 by 200, stored at an offset origin
        for (rotation in listOf(0, 90, 180, 270)) {
            val map = PageGeometry.displayTransform(box, rotation)
            val (w, h) = PageGeometry.displayedSize(box, rotation)
            val corners = listOf(
                map.apply(box.x0, box.y0),
                map.apply(box.x1, box.y0),
                map.apply(box.x0, box.y1),
                map.apply(box.x1, box.y1),
            )
            assertThat(corners.minOf { it.first }).isWithin(1e-3f).of(0f)
            assertThat(corners.minOf { it.second }).isWithin(1e-3f).of(0f)
            assertThat(corners.maxOf { it.first }).isWithin(1e-3f).of(w)
            assertThat(corners.maxOf { it.second }).isWithin(1e-3f).of(h)
        }
    }

    @Test
    fun `a page turned a quarter clockwise has its top left corner at the top right`() {
        val box = Box(0f, 0f, 300f, 200f)

        // The stored top left (0, 200) is shown at the top right of the displayed 200 by 300 frame, which is (200, 300).
        assertPoint(PageGeometry.displayTransform(box, 90).apply(0f, 200f), 200f, 300f)
    }

    @Test
    fun `a page with no rotation is displayed as stored`() {
        val box = Box(0f, 0f, 300f, 200f)

        assertPoint(PageGeometry.displayTransform(box, 0).apply(120f, 80f), 120f, 80f)
    }

    @Test
    fun `a box has an area only when both sides are positive`() {
        assertThat(Box(0f, 0f, 1f, 1f).isUsable).isTrue()
        assertThat(Box(0f, 0f, 0f, 1f).isUsable).isFalse()
        assertThat(Box(2f, 0f, 1f, 1f).isUsable).isFalse()
    }
}
