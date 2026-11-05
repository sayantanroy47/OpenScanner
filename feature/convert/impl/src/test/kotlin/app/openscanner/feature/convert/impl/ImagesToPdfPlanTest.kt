// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.common.OsDates
import app.openscanner.core.domain.convert.ImageSource
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/** The Images to PDF list rules: order, removal, the title, and whether a PDF can be made. */
class ImagesToPdfPlanTest {
    private fun image(name: String) = ImageSource(File("/tmp/$name"), name)

    private val a = image("a.jpg")
    private val b = image("b.png")
    private val c = image("c.webp")

    @Test
    fun `an empty plan cannot make a PDF`() {
        assertThat(ImagesToPdfPlan().canCreate).isFalse()
    }

    @Test
    fun `a plan with one picture can make a PDF`() {
        assertThat(ImagesToPdfPlan(images = listOf(a)).canCreate).isTrue()
    }

    @Test
    fun `added pictures go to the end, in the order given`() {
        val plan = ImagesToPdfPlan(images = listOf(a)).added(listOf(b, c))

        assertThat(plan.images.map { it.name }).containsExactly("a.jpg", "b.png", "c.webp").inOrder()
    }

    @Test
    fun `moving a picture down swaps it with the next one`() {
        val plan = ImagesToPdfPlan(images = listOf(a, b, c)).moved(0, 1)

        assertThat(plan.images.map { it.name }).containsExactly("b.png", "a.jpg", "c.webp").inOrder()
    }

    @Test
    fun `moving a picture up swaps it with the previous one`() {
        val plan = ImagesToPdfPlan(images = listOf(a, b, c)).moved(2, -1)

        assertThat(plan.images.map { it.name }).containsExactly("a.jpg", "c.webp", "b.png").inOrder()
    }

    @Test
    fun `moving the first picture up, or the last one down, changes nothing`() {
        val plan = ImagesToPdfPlan(images = listOf(a, b))

        assertThat(plan.moved(0, -1)).isEqualTo(plan)
        assertThat(plan.moved(1, 1)).isEqualTo(plan)
    }

    @Test
    fun `a move from a bad index changes nothing`() {
        val plan = ImagesToPdfPlan(images = listOf(a, b))

        assertThat(plan.moved(5, 1)).isEqualTo(plan)
        assertThat(plan.moved(-1, 1)).isEqualTo(plan)
    }

    @Test
    fun `removing a picture keeps the others in order`() {
        val plan = ImagesToPdfPlan(images = listOf(a, b, c)).removed(1)

        assertThat(plan.images.map { it.name }).containsExactly("a.jpg", "c.webp").inOrder()
    }

    @Test
    fun `removing from a bad index changes nothing`() {
        val plan = ImagesToPdfPlan(images = listOf(a))

        assertThat(plan.removed(3)).isEqualTo(plan)
    }

    @Test
    fun `a single picture names the document after its file`() {
        val plan = ImagesToPdfPlan(images = listOf(image("Receipt 2026.final.jpg")))

        assertThat(plan.titleAt(0L)).isEqualTo("Receipt 2026.final")
    }

    @Test
    fun `several pictures are named Imported and the time`() {
        val plan = ImagesToPdfPlan(images = listOf(a, b))

        assertThat(plan.titleAt(0L)).startsWith("Imported ")
    }

    @Test
    fun `an empty plan is named Imported and the time too`() {
        assertThat(ImagesToPdfPlan().titleAt(0L)).startsWith("Imported ")
    }

    @Test
    fun `the imported name carries the day and clock in the app's words, not a machine stamp`() {
        val title = ImagesToPdfPlan.importedTitle(0L)

        assertThat(title).doesNotContainMatch("\\d{4}-\\d{2}-\\d{2}")
        assertThat(title).endsWith(OsDates.clock(OsDates.at(0L)))
    }

    @Test
    fun `the default options are A4, automatic orientation, a small margin and quality 90`() {
        val options = ImagesToPdfPlan().options

        assertThat(options.quality).isEqualTo(90)
        assertThat(options.margin.points).isEqualTo(18f)
    }
}
