// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.tiles.RenderLevels
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ViewerPlanTest {
    private val letter = PdfSize(612f, 792f)
    private val viewportWidth = 400f
    private val viewportHeight = 700f

    private fun layout(pages: Int = 4, zoom: Float = 1f) = ViewerLayout.build(
        mode = PdfViewMode.CONTINUOUS,
        pageCount = pages,
        sizeOf = { letter },
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        zoom = zoom,
    )

    @Test
    fun the_first_thing_wanted_is_the_preview_of_the_page_on_screen() {
        val layout = layout()
        val wanted = ViewerPlan.wanted(layout, { letter }, Scroll(0f, 0f), viewportWidth, viewportHeight) { false }

        assertThat(wanted.first().isPreview).isTrue()
        assertThat(wanted.first().page).isEqualTo(0)
    }

    @Test
    fun nothing_is_wanted_that_is_already_ready() {
        val layout = layout()
        val ready = ViewerPlan.wanted(layout, { letter }, Scroll(0f, 0f), viewportWidth, viewportHeight) { false }.toSet()

        val again = ViewerPlan.wanted(layout, { letter }, Scroll(0f, 0f), viewportWidth, viewportHeight) { it in ready }

        assertThat(again.filter { it in ready }).isEmpty()
    }

    @Test
    fun pages_off_screen_are_not_wanted() {
        val layout = layout(pages = 10)
        val wanted = ViewerPlan.wanted(layout, { letter }, Scroll(0f, 0f), viewportWidth, viewportHeight) { false }

        val lastPage = layout.frames.last().page
        assertThat(wanted.map { it.page }).doesNotContain(lastPage)
    }

    @Test
    fun the_wanted_list_is_capped_so_a_fast_scroll_queues_only_a_few_renders() {
        val layout = layout(pages = 3, zoom = 16f)
        val wanted = ViewerPlan.wanted(
            layout,
            { letter },
            Scroll(0f, 0f),
            viewportWidth,
            viewportHeight,
        ) { false }

        assertThat(wanted.size).isAtMost(ViewerPlan.MAX_WANTED)
    }

    @Test
    fun a_page_that_is_drawn_from_its_own_tile_uses_that_tile() {
        val layout = layout()
        val level = RenderLevels.levelFor(layout.pixelsPerPoint)
        val frame = layout.frames[0]
        val ready = ViewerPlan.wanted(layout, { letter }, Scroll(0f, 0f), viewportWidth, viewportHeight) { false }
            .filter { !it.isPreview && it.page == 0 }
            .toSet()
        val held = ready + TileKey.preview(0, ViewerPlan.previewLevel(letter, ViewerPlan.PREVIEW_EDGE_PX))

        val pieces = ViewerPlan.pieces(layout, { letter }, frame, Scroll(0f, 0f), viewportWidth, viewportHeight, held)

        assertThat(pieces.filter { it.source.level == level && !it.source.isPreview }).isNotEmpty()
    }

    @Test
    fun a_missing_tile_is_drawn_from_the_coarser_preview_stretched_over_it() {
        val layout = layout(zoom = 4f)
        val frame = layout.frames[0]
        val preview = TileKey.preview(0, ViewerPlan.previewLevel(letter, ViewerPlan.PREVIEW_EDGE_PX))
        val pieces = ViewerPlan.pieces(
            layout,
            { letter },
            frame,
            Scroll(0f, 0f),
            viewportWidth,
            viewportHeight,
            setOf(preview),
        )

        assertThat(pieces).isNotEmpty()
        assertThat(pieces.all { it.source == preview }).isTrue()
        // Each piece lands on the page, inside its frame.
        pieces.forEach { piece ->
            assertThat(piece.dst.left).isAtLeast(frame.left - 1f)
            assertThat(piece.dst.right).isAtMost(frame.right + 1f)
        }
    }

    @Test
    fun with_nothing_held_nothing_is_drawn_and_the_page_stays_paper() {
        val layout = layout()
        val pieces = ViewerPlan.pieces(layout, { letter }, layout.frames[0], Scroll(0f, 0f), viewportWidth, viewportHeight, emptySet())

        assertThat(pieces).isEmpty()
    }

    @Test
    fun a_thumbnail_is_drawn_at_a_level_that_fits_its_edge() {
        val level = ViewerPlan.previewLevel(letter, ViewerPlan.THUMBNAIL_EDGE_PX)

        assertThat(RenderLevels.scaleOf(level) * letter.height).isAtMost(ViewerPlan.THUMBNAIL_EDGE_PX.toFloat())
        assertThat(level).isLessThan(ViewerPlan.previewLevel(letter, ViewerPlan.PREVIEW_EDGE_PX))
    }
}
