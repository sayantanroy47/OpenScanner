// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.core.graphics.createBitmap
import app.openscanner.core.model.PdfViewMode
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The quiet sign on a page that has no picture yet (R4 FR1): not before [PageWaiting.SIGN_DELAY_MILLIS], so a page that draws at
 * once never flashes it, then on every page in view without a picture, and gone as soon as the page has one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class PageWaitingSignTest {
    private val screenshot = OsScreenshotRule()

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val compose: ComposeContentTestRule get() = screenshot.compose

    private val letter = PdfSize(612f, 792f)

    private fun state(): PdfViewerState {
        val sizes = (0 until PAGES).associateWith { letter }
        val layout = ViewerLayout.build(PdfViewMode.CONTINUOUS, PAGES, { sizes[it] }, VIEWPORT_WIDTH, VIEWPORT_HEIGHT, 1f)
        return PdfViewerState(
            loading = false,
            title = "Report",
            pageCount = PAGES,
            viewMode = PdfViewMode.CONTINUOUS,
            sizes = sizes,
            layout = layout,
            viewportWidth = VIEWPORT_WIDTH,
            viewportHeight = VIEWPORT_HEIGHT,
            scroll = layout.scrollTo(0, 0f, VIEWPORT_WIDTH, VIEWPORT_HEIGHT),
            currentPage = 0,
            currentLabel = "1",
        )
    }

    /** The pages the viewer has in view, as the sign's own layer finds them. */
    private fun inView(viewer: PdfViewerState): List<Int> {
        val scroll = viewer.scroll
        return viewer.layout!!.framesIn(scroll.x, scroll.y, scroll.x + VIEWPORT_WIDTH, scroll.y + VIEWPORT_HEIGHT).map { it.page }
    }

    private fun picture(page: Int): Pair<TileKey, Bitmap> =
        TileKey.preview(page, 3) to createBitmap(8, 8, Bitmap.Config.ARGB_8888)

    @Test
    fun a_page_with_no_picture_shows_the_sign_only_after_the_delay_and_loses_it_when_drawn() {
        val viewer = state()
        val inView = inView(viewer)
        assertThat(inView).isNotEmpty()
        var images by mutableStateOf(emptyMap<TileKey, Bitmap>())
        compose.mainClock.autoAdvance = false
        screenshot.setContent {
            PdfViewerContent(state = viewer, images = images, onAction = {}, onBack = {}, onOpenExternal = {})
        }

        compose.mainClock.advanceTimeBy(PageWaiting.SIGN_DELAY_MILLIS - 100)
        compose.onAllNodesWithTag(PageWaiting.SIGN_TAG, useUnmergedTree = true).assertCountEquals(0)

        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodesWithTag(PageWaiting.SIGN_TAG, useUnmergedTree = true).assertCountEquals(inView.size)

        images = inView.associate { picture(it) }
        compose.mainClock.advanceTimeByFrame()
        compose.onAllNodesWithTag(PageWaiting.SIGN_TAG, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun a_page_drawn_before_the_delay_never_shows_the_sign() {
        val viewer = state()
        val inView = inView(viewer)
        var images by mutableStateOf(emptyMap<TileKey, Bitmap>())
        compose.mainClock.autoAdvance = false
        screenshot.setContent {
            PdfViewerContent(state = viewer, images = images, onAction = {}, onBack = {}, onOpenExternal = {})
        }

        compose.mainClock.advanceTimeBy(100)
        images = inView.associate { picture(it) }
        compose.mainClock.advanceTimeBy(PageWaiting.SIGN_DELAY_MILLIS * 3)

        compose.onAllNodesWithTag(PageWaiting.SIGN_TAG, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun any_picture_of_a_page_counts_as_drawn() {
        val keys = listOf(TileKey.preview(2, 3), TileKey(4, 5, 1, 0), TileKey(4, 5, 2, 0))

        assertThat(PageWaiting.pagesWithPicture(keys)).containsExactly(2, 4)
    }

    private companion object {
        const val PAGES = 4
        const val VIEWPORT_WIDTH = 360f
        const val VIEWPORT_HEIGHT = 640f
    }
}
