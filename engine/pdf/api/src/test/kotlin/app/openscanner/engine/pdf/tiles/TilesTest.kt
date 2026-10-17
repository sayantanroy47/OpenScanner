// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.tiles

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RenderLevelsTest {
    @Test
    fun each_level_is_root_two_times_the_one_before() {
        for (level in RenderLevels.MIN_LEVEL until RenderLevels.MAX_LEVEL) {
            val ratio = RenderLevels.scaleOf(level + 1) / RenderLevels.scaleOf(level)
            assertThat(ratio).isWithin(1e-5f).of(Math.sqrt(2.0).toFloat())
        }
    }

    @Test
    fun the_level_for_a_scale_is_the_coarsest_that_is_at_least_it() {
        for (scale in listOf(0.1f, 0.5f, 1f, 1.76f, 3.3f, 12f, 28.5f)) {
            val level = RenderLevels.levelFor(scale)
            assertThat(RenderLevels.scaleOf(level)).isAtLeast(scale)
            if (level > RenderLevels.MIN_LEVEL) {
                assertThat(RenderLevels.scaleOf(level - 1)).isLessThan(scale)
            }
        }
    }

    @Test
    fun a_scale_beyond_the_top_level_clamps_to_it() {
        assertThat(RenderLevels.levelFor(10_000f)).isEqualTo(RenderLevels.MAX_LEVEL)
    }

    @Test
    fun a_zero_nan_or_negative_scale_is_the_coarsest_level() {
        assertThat(RenderLevels.levelFor(0f)).isEqualTo(RenderLevels.MIN_LEVEL)
        assertThat(RenderLevels.levelFor(-3f)).isEqualTo(RenderLevels.MIN_LEVEL)
        assertThat(RenderLevels.levelFor(Float.NaN)).isEqualTo(RenderLevels.MIN_LEVEL)
    }

    @Test
    fun the_preview_is_the_finest_level_whose_long_side_fits_the_edge() {
        val level = RenderLevels.previewLevel(longestSidePt = 842f, maxEdgePx = 512)
        assertThat(RenderLevels.scaleOf(level) * 842f).isAtMost(512f)
        assertThat(RenderLevels.scaleOf(level + 1) * 842f).isGreaterThan(512f)
    }

    @Test
    fun a_degenerate_page_previews_at_the_coarsest_level() {
        assertThat(RenderLevels.previewLevel(0f, 512)).isEqualTo(RenderLevels.MIN_LEVEL)
    }
}

class TileGridTest {
    private val level = RenderLevels.levelFor(1f) // about one pixel a point

    @Test
    fun a_large_scale_uses_256_pixel_tiles_and_a_small_one_512() {
        assertThat(TileGrid.tileSizeFor(RenderLevels.levelFor(1f))).isEqualTo(512)
        assertThat(TileGrid.tileSizeFor(RenderLevels.levelFor(8f))).isEqualTo(256)
    }

    @Test
    fun a_viewport_inside_one_tile_needs_only_that_tile() {
        val tiles = TileGrid.visibleTiles(
            page = 4,
            level = level,
            pageWidthPx = 2000f,
            pageHeightPx = 3000f,
            visible = PixelBounds(600f, 600f, 700f, 700f),
        )
        assertThat(tiles).containsExactly(TileKey(4, level, 1, 1))
    }

    @Test
    fun a_viewport_across_a_boundary_needs_every_tile_it_touches() {
        val tiles = TileGrid.visibleTiles(
            page = 0,
            level = level,
            pageWidthPx = 2000f,
            pageHeightPx = 3000f,
            visible = PixelBounds(400f, 400f, 1100f, 600f), // columns 0..2, rows 0..1 at 512
        )
        assertThat(tiles).hasSize(6)
        assertThat(tiles.map { it.column }.toSet()).containsExactly(0, 1, 2)
        assertThat(tiles.map { it.row }.toSet()).containsExactly(0, 1)
    }

    @Test
    fun tiles_nearest_the_middle_of_the_view_come_first() {
        val tiles = TileGrid.visibleTiles(
            page = 0,
            level = level,
            pageWidthPx = 4000f,
            pageHeightPx = 512f,
            visible = PixelBounds(0f, 0f, 4000f, 512f),
        )
        // The middle of the page is in column 3 or 4 (the centre is at 2000 px, between tiles 3 and 4 at 512 each).
        assertThat(tiles.first().column).isAnyOf(3, 4)
        assertThat(tiles.last().column).isAnyOf(0, 7)
    }

    @Test
    fun a_viewport_off_the_page_needs_nothing() {
        assertThat(
            TileGrid.visibleTiles(0, level, 500f, 500f, PixelBounds(600f, 0f, 900f, 100f)),
        ).isEmpty()
        assertThat(
            TileGrid.visibleTiles(0, level, 500f, 500f, PixelBounds(-300f, -300f, -10f, -10f)),
        ).isEmpty()
    }

    @Test
    fun a_viewport_past_the_edge_is_clipped_to_the_last_tile() {
        val tiles = TileGrid.visibleTiles(0, level, 1000f, 1000f, PixelBounds(900f, 900f, 5000f, 5000f))
        assertThat(tiles).containsExactly(TileKey(0, level, 1, 1))
    }

    @Test
    fun a_page_smaller_than_one_tile_has_one_tile() {
        val tiles = TileGrid.visibleTiles(0, level, 100f, 100f, PixelBounds(0f, 0f, 100f, 100f))
        assertThat(tiles).containsExactly(TileKey(0, level, 0, 0))
    }

    @Test
    fun an_empty_or_inverted_viewport_needs_nothing() {
        assertThat(TileGrid.visibleTiles(0, level, 1000f, 1000f, PixelBounds(10f, 10f, 10f, 500f))).isEmpty()
        assertThat(TileGrid.visibleTiles(0, level, 1000f, 1000f, PixelBounds(500f, 10f, 100f, 500f))).isEmpty()
    }

    @Test
    fun the_bounds_of_an_edge_tile_are_clipped_to_the_page() {
        val bounds = TileGrid.boundsOf(TileKey(0, level, 3, 1), pageWidthPx = 1700f, pageHeightPx = 900f)
        assertThat(bounds).isEqualTo(PixelBounds(1536f, 512f, 1700f, 900f))
    }

    @Test
    fun the_preview_covers_the_whole_page() {
        val bounds = TileGrid.boundsOf(TileKey.preview(0, level), pageWidthPx = 300f, pageHeightPx = 400f)
        assertThat(bounds).isEqualTo(PixelBounds(0f, 0f, 300f, 400f))
        assertThat(TileKey.preview(0, level).isPreview).isTrue()
    }

    @Test
    fun a_covering_tile_at_a_coarser_level_contains_the_finer_one() {
        val fine = RenderLevels.levelFor(4f)
        val coarse = fine - 2 // half the scale
        val key = TileKey(0, fine, 5, 3)
        val covering = TileGrid.coveringTile(key, coarse)
        assertThat(covering.level).isEqualTo(coarse)
        // The fine tile's pixels, converted to the coarse level's pixels, fall inside the covering tile.
        val fineBounds = TileGrid.boundsOf(key, 100000f, 100000f)
        val atCoarse = TileGrid.boundsAtLevel(key, 100000f, 100000f, coarse)
        val coarseBounds = TileGrid.boundsOf(covering, 100000f, 100000f)
        assertThat(atCoarse.left).isAtLeast(coarseBounds.left - 0.01f)
        assertThat(atCoarse.right).isAtMost(coarseBounds.right + 0.01f)
        assertThat(atCoarse.top).isAtLeast(coarseBounds.top - 0.01f)
        assertThat(atCoarse.bottom).isAtMost(coarseBounds.bottom + 0.01f)
        assertThat(fineBounds.right).isGreaterThan(fineBounds.left)
    }

    @Test
    fun a_covering_tile_for_the_same_level_is_the_tile_itself() {
        val key = TileKey(2, level, 2, 4)
        assertThat(TileGrid.coveringTile(key, level)).isEqualTo(key)
    }

    @Test
    fun a_covering_tile_must_not_be_finer() {
        val fine = RenderLevels.levelFor(4f)
        val refused = runCatching { TileGrid.coveringTile(TileKey(0, fine - 2, 0, 0), fine) }
        assertThat(refused.isFailure).isTrue()
    }

    @Test
    fun the_preview_of_a_page_is_covered_by_the_preview_at_the_coarser_level() {
        val covering = TileGrid.coveringTile(TileKey.preview(1, RenderLevels.levelFor(4f)), 2)
        assertThat(covering).isEqualTo(TileKey.preview(1, 2))
    }
}

class TileSchedulerTest {
    private fun key(column: Int) = TileKey(0, 5, column, 0)

    @Test
    fun starts_the_wanted_tiles_in_priority_order_up_to_the_limit() {
        val scheduler = TileScheduler(maxInFlight = 2)
        val plan = scheduler.plan(listOf(key(0), key(1), key(2)), ready = emptySet())
        assertThat(plan.start).containsExactly(key(0), key(1)).inOrder()
        assertThat(plan.cancel).isEmpty()
        assertThat(scheduler.inFlight).containsExactly(key(0), key(1))
    }

    @Test
    fun a_tile_already_ready_is_not_started() {
        val scheduler = TileScheduler(maxInFlight = 4)
        val plan = scheduler.plan(listOf(key(0), key(1)), ready = setOf(key(0)))
        assertThat(plan.start).containsExactly(key(1))
    }

    @Test
    fun a_tile_already_running_is_not_started_twice() {
        val scheduler = TileScheduler(maxInFlight = 4)
        scheduler.plan(listOf(key(0)), ready = emptySet())
        val second = scheduler.plan(listOf(key(0), key(1)), ready = emptySet())
        assertThat(second.start).containsExactly(key(1))
        assertThat(second.cancel).isEmpty()
    }

    @Test
    fun a_running_tile_nothing_wants_any_more_is_cancelled() {
        val scheduler = TileScheduler(maxInFlight = 4)
        scheduler.plan(listOf(key(0), key(1)), ready = emptySet())
        val plan = scheduler.plan(listOf(key(1)), ready = emptySet())
        assertThat(plan.cancel).containsExactly(key(0))
        assertThat(scheduler.inFlight).containsExactly(key(1))
    }

    @Test
    fun a_finished_tile_frees_a_slot_for_the_next_wanted_one() {
        val scheduler = TileScheduler(maxInFlight = 1)
        scheduler.plan(listOf(key(0), key(1)), ready = emptySet())
        scheduler.finished(key(0))
        val plan = scheduler.plan(listOf(key(0), key(1)), ready = setOf(key(0)))
        assertThat(plan.start).containsExactly(key(1))
    }

    @Test
    fun the_limit_is_on_tiles_running_not_on_tiles_wanted() {
        val scheduler = TileScheduler(maxInFlight = 2)
        val plan = scheduler.plan((0 until 10).map(::key), ready = emptySet())
        assertThat(plan.start).hasSize(2)
        assertThat(scheduler.inFlight).hasSize(2)
    }

    @Test
    fun clear_gives_back_everything_that_was_running() {
        val scheduler = TileScheduler(maxInFlight = 4)
        scheduler.plan(listOf(key(0), key(1)), ready = emptySet())
        assertThat(scheduler.clear()).containsExactly(key(0), key(1))
        assertThat(scheduler.inFlight).isEmpty()
    }

    @Test
    fun a_scheduler_needs_at_least_one_slot() {
        assertThat(runCatching { TileScheduler(maxInFlight = 0) }.isFailure).isTrue()
    }
}
