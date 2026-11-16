// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.common.EngineMemory
import app.openscanner.core.domain.ocr.ForegroundRenders
import app.openscanner.engine.pdf.tiles.RenderLevels
import app.openscanner.engine.pdf.tiles.TileGrid
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TileRendererTest {
    /**
     * A document whose renders wait for the test to release them, so the test decides when each tile finishes. A render
     * that is cancelled ends with the cancellation, as the real one does when its cookie is aborted.
     */
    private class HeldDocument : PdfDocument {
        override val pageCount: Int = 10
        val started = mutableListOf<TileRequest>()
        val gates = mutableMapOf<TileRequest, CompletableDeferred<Unit>>()

        override suspend fun renderTile(request: TileRequest): RenderedTile? {
            started += request
            val gate = CompletableDeferred<Unit>()
            gates[request] = gate
            gate.await()
            return RenderedTile(request.width, request.height, ByteArray(request.width * request.height * 4))
        }

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(612f, 792f)

        override suspend fun pageLabel(index: Int): String = ""

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun pageText(index: Int): PdfPageText = PdfPageText.EMPTY

        override suspend fun close() = Unit
    }

    private fun renderer(
        document: PdfDocument,
        scope: kotlinx.coroutines.CoroutineScope,
        foreground: ForegroundRenders = ForegroundRenders(),
        finished: () -> Unit = {},
    ) = TileRenderer(
        document = document,
        scope = scope,
        sizeOf = { PdfSize(612f, 792f) },
        budgetBytes = 1L shl 30,
        sizeOfImage = { 1L },
        toImage = { _, _ -> "image" },
        onImagesChanged = {},
        onFinished = finished,
        foreground = foreground,
    )

    @Test
    fun a_wanted_tile_is_rendered_and_held_once_it_finishes() = runTest {
        val document = HeldDocument()
        val renderer = renderer(document, this)
        val key = TileKey.preview(0, 3)

        renderer.update(listOf(key))
        advanceUntilIdle()
        assertThat(document.started).hasSize(1)
        document.gates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()

        assertThat(renderer.held.keys).containsExactly(key)
        assertThat(renderer.readyKeys()).containsExactly(key)
    }

    @Test
    fun no_more_than_the_limit_of_tiles_render_at_once() = runTest {
        val document = HeldDocument()
        val renderer = renderer(document, backgroundScope)
        val keys = (0 until 10).map { TileKey(0, 5, it, 0) }

        renderer.update(keys)
        runCurrent()

        assertThat(document.started).hasSize(TileRenderer.MAX_IN_FLIGHT)
    }

    @Test
    fun a_tile_nothing_wants_any_more_is_cancelled_and_never_held() = runTest {
        val document = HeldDocument()
        val renderer = renderer(document, this)
        val scrolledAway = TileKey(0, 5, 0, 0)
        val visible = TileKey(0, 5, 1, 0)

        renderer.update(listOf(scrolledAway))
        advanceUntilIdle()
        renderer.update(listOf(visible))
        advanceUntilIdle()
        document.gates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()

        assertThat(renderer.held.keys).doesNotContain(scrolledAway)
    }

    @Test
    fun the_owner_is_told_when_each_render_ends_so_it_can_ask_for_more() = runTest {
        val document = HeldDocument()
        var finished = 0
        val renderer = renderer(document, this) { finished++ }

        renderer.update(listOf(TileKey(0, 5, 0, 0)))
        advanceUntilIdle()
        document.gates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()

        assertThat(finished).isEqualTo(1)
    }

    @Test
    fun closing_stops_every_render_and_holds_nothing() = runTest {
        val document = HeldDocument()
        val renderer = renderer(document, this)
        renderer.update((0 until 3).map { TileKey(0, 5, it, 0) })
        advanceUntilIdle()

        renderer.close()
        advanceUntilIdle()

        assertThat(renderer.held).isEmpty()
        assertThat(renderer.readyKeys()).isEmpty()
    }

    @Test
    fun a_preview_is_asked_for_as_the_whole_page_at_its_level() = runTest {
        val document = HeldDocument()
        val renderer = renderer(document, backgroundScope)
        val level = 6

        renderer.update(listOf(TileKey.preview(2, level)))
        runCurrent()

        val request = document.started.single()
        assertThat(request.page).isEqualTo(2)
        assertThat(request.scale).isWithin(1e-5f).of(RenderLevels.scaleOf(level))
        assertThat(request.left).isEqualTo(0)
        assertThat(request.width).isEqualTo(TileRenderer.pixelsOf(612f, RenderLevels.scaleOf(level)))
    }

    @Test
    fun a_grid_tile_is_asked_for_in_its_own_pixels_and_clipped_to_the_page() = runTest {
        val document = HeldDocument()
        val renderer = renderer(document, backgroundScope)
        val level = 9

        renderer.update(listOf(TileKey(0, level, 1, 1)))
        runCurrent()

        val request = document.started.single()
        val tile = TileGrid.tileSizeFor(level)
        assertThat(request.left).isEqualTo(tile)
        assertThat(request.top).isEqualTo(tile)
        assertThat(request.width).isAtMost(tile)
        assertThat(request.width).isAtLeast(1)
    }

    /** A page the engine cannot draw: every render returns nothing, and the count of renders is kept. */
    private class UndrawableDocument : PdfDocument {
        override val pageCount: Int = 10
        var renders = 0

        override suspend fun renderTile(request: TileRequest): RenderedTile? {
            renders++
            return null
        }

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(612f, 792f)

        override suspend fun pageLabel(index: Int): String = ""

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun pageText(index: Int): PdfPageText = PdfPageText.EMPTY

        override suspend fun close() = Unit
    }

    @Test
    fun a_tile_the_document_cannot_draw_is_given_up_after_a_few_tries_and_not_asked_for_again() = runTest {
        val document = UndrawableDocument()
        var finished = 0
        val renderer = renderer(document, this) { finished++ }
        val key = TileKey.preview(0, 3)

        // The owner refreshes after every render ends, and asks for the same tile again each time. A render can fail for a moment's
        // trouble, so the tile is tried a few times; after that it is no longer asked for.
        repeat(TileRenderer.MAX_RENDER_ATTEMPTS + 3) {
            renderer.update(listOf(key))
            advanceUntilIdle()
        }

        assertThat(document.renders).isEqualTo(TileRenderer.MAX_RENDER_ATTEMPTS)
        assertThat(finished).isEqualTo(TileRenderer.MAX_RENDER_ATTEMPTS)
        assertThat(renderer.held).isEmpty()
    }

    @Test
    fun a_tile_that_draws_after_a_transient_failure_is_held() = runTest {
        var attempts = 0
        val flaky = object : PdfDocument by UndrawableDocument() {
            override val pageCount: Int = 10

            override suspend fun renderTile(request: TileRequest): RenderedTile? {
                attempts++
                return if (attempts ==
                    1
                )
                    null
                else
                    RenderedTile(request.width, request.height, ByteArray(request.width * request.height * 4))
            }
        }
        val renderer = renderer(flaky, this) {}
        val key = TileKey.preview(0, 3)

        renderer.update(listOf(key))
        advanceUntilIdle()
        renderer.update(listOf(key))
        advanceUntilIdle()

        assertThat(attempts).isEqualTo(2)
        assertThat(renderer.held.keys).containsExactly(key)
    }

    /** A page whose tiles draw at once, so a test can fill the renderer and then trim it. */
    private class ImmediateDocument : PdfDocument {
        override val pageCount: Int = 10

        override suspend fun renderTile(request: TileRequest): RenderedTile =
            RenderedTile(request.width, request.height, ByteArray(request.width * request.height * 4))

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(612f, 792f)

        override suspend fun pageLabel(index: Int): String = ""

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun pageText(index: Int): PdfPageText = PdfPageText.EMPTY

        override suspend fun close() = Unit
    }

    /** A renderer whose budget holds four tiles, so a trim has something to drop. */
    private fun fourTileRenderer(
        document: PdfDocument,
        scope: kotlinx.coroutines.CoroutineScope,
        finished: () -> Unit = {},
    ) = TileRenderer(
        document = document,
        scope = scope,
        sizeOf = { PdfSize(612f, 792f) },
        budgetBytes = 4L,
        sizeOfImage = { 1L },
        toImage = { _, _ -> "image" },
        onImagesChanged = {},
        onFinished = finished,
    )

    private val fourTiles = (0 until 4).map { TileKey(0, 5, it, 0) }

    @Test
    fun a_moderate_trim_keeps_the_half_of_the_tiles_used_most_recently() = runTest {
        val renderer = fourTileRenderer(ImmediateDocument(), this)
        renderer.update(fourTiles)
        advanceUntilIdle()
        assertThat(renderer.held).hasSize(4)

        renderer.release(EngineMemory.TRIM_MODERATE)

        assertThat(renderer.held).hasSize(2)
    }

    @Test
    fun a_critical_trim_drops_every_tile_and_asks_for_the_visible_ones_again() = runTest {
        var finished = 0
        val renderer = fourTileRenderer(ImmediateDocument(), this) { finished++ }
        renderer.update(fourTiles)
        advanceUntilIdle()
        val asked = finished

        renderer.release(EngineMemory.TRIM_CRITICAL)

        assertThat(renderer.held).isEmpty()
        assertThat(finished).isEqualTo(asked + 1)
    }

    @Test
    fun a_trim_once_the_screen_is_hidden_drops_the_tiles_and_asks_for_nothing() = runTest {
        var finished = 0
        val renderer = fourTileRenderer(ImmediateDocument(), this) { finished++ }
        renderer.update(fourTiles)
        advanceUntilIdle()
        val asked = finished

        renderer.release(EngineMemory.TRIM_UI_HIDDEN)

        assertThat(renderer.held).isEmpty()
        assertThat(finished).isEqualTo(asked)
    }

    @Test
    fun a_mild_trim_changes_nothing() = runTest {
        var finished = 0
        val renderer = fourTileRenderer(ImmediateDocument(), this) { finished++ }
        renderer.update(fourTiles)
        advanceUntilIdle()
        val asked = finished

        renderer.release(EngineMemory.TRIM_MODERATE - 1)

        assertThat(renderer.held).hasSize(4)
        assertThat(finished).isEqualTo(asked)
    }

    @Test
    fun a_reset_drops_every_held_tile_and_stops_the_renders_in_flight_so_none_of_them_lands() = runTest {
        val document = HeldDocument()
        val renderer = renderer(document, this)
        val first = TileKey(0, 5, 0, 0)
        val second = TileKey(0, 5, 1, 0)
        renderer.update(listOf(first))
        advanceUntilIdle()
        document.gates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()
        renderer.update(listOf(second))
        advanceUntilIdle()
        assertThat(renderer.held.keys).containsExactly(first)

        renderer.reset()
        // The render of `second` is still waiting on its gate; completing it now must not put a tile in the cache.
        document.gates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()

        assertThat(renderer.held).isEmpty()
        assertThat(renderer.readyKeys()).isEmpty()
    }

    @Test
    fun after_a_reset_the_owner_asks_again_and_the_tiles_are_drawn_again() = runTest {
        val document = HeldDocument()
        val renderer = renderer(document, this)
        val key = TileKey.preview(0, 3)
        renderer.update(listOf(key))
        advanceUntilIdle()
        document.gates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()

        renderer.reset()
        renderer.update(listOf(key))
        advanceUntilIdle()
        document.gates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()

        assertThat(renderer.readyKeys()).containsExactly(key)
        assertThat(document.started).hasSize(2)
    }

    @Test
    fun a_dropped_image_is_recycled_only_after_the_owner_has_been_told_the_set_without_it() = runTest {
        val events = mutableListOf<String>()
        val renderer = TileRenderer(
            document = ImmediateDocument(),
            scope = this,
            sizeOf = { PdfSize(612f, 792f) },
            budgetBytes = 1L shl 30,
            sizeOfImage = { 1L },
            toImage = { _, _ -> "image" },
            onImagesChanged = { events += "told ${it.size}" },
            onFinished = {},
            recycle = { events += "recycled" },
        )
        renderer.update(fourTiles)
        advanceUntilIdle()
        events.clear()

        renderer.reset()

        assertThat(events).containsExactly("told 0", "recycled", "recycled", "recycled", "recycled").inOrder()
    }

    @Test
    fun the_background_reading_is_told_to_wait_while_a_tile_is_drawn_and_told_when_none_is() = runTest {
        val document = HeldDocument()
        val foreground = ForegroundRenders()
        val renderer = renderer(document, this, foreground = foreground)
        assertThat(foreground.isWaiting).isFalse()

        renderer.update(listOf(TileKey.preview(0, 3), TileKey.preview(1, 3)))
        runCurrent()
        assertThat(foreground.isWaiting).isTrue()

        // One of two tiles drawn: the page is still waiting for the other.
        document.gates.values.first().complete(Unit)
        runCurrent()
        assertThat(foreground.isWaiting).isTrue()

        document.gates.values.forEach { it.complete(Unit) }
        advanceUntilIdle()
        assertThat(foreground.isWaiting).isFalse()
        assertThat(renderer.isClaiming).isFalse()
    }

    @Test
    fun a_render_that_is_abandoned_or_closed_lets_the_background_reading_go_on() = runTest {
        val document = HeldDocument()
        val foreground = ForegroundRenders()
        val renderer = renderer(document, this, foreground = foreground)

        renderer.update(listOf(TileKey(0, 5, 0, 0)))
        runCurrent()
        assertThat(foreground.isWaiting).isTrue()
        renderer.update(emptyList())
        advanceUntilIdle()
        assertThat(foreground.isWaiting).isFalse()

        renderer.update(listOf(TileKey(0, 5, 1, 0)))
        runCurrent()
        assertThat(foreground.isWaiting).isTrue()
        renderer.close()
        advanceUntilIdle()
        assertThat(foreground.isWaiting).isFalse()
    }
}
