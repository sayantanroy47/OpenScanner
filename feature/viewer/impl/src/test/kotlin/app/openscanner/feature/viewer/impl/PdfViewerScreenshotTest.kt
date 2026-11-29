// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.core.graphics.createBitmap
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.core.model.PdfViewMode
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.engine.pdf.tiles.RenderLevels
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfTextRange
import app.openscanner.engine.pdf.viewer.SearchHit
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor

/**
 * The viewer's screens in both themes and every glass tier (M3 3.1): the pages with their chrome, search with its hits, the
 * outline, the page thumbnails, go to page, and the states that replace the pages.
 *
 * The pages are drawn from fixture bitmaps that stand in for the engine's previews; the engine itself runs only on a device.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfViewerScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val letter = PdfSize(612f, 792f)
    private val viewport = 360f to 640f

    private fun state(
        mode: PdfViewMode = PdfViewMode.CONTINUOUS,
        zoom: Float = 1f,
        page: Int = 0,
        search: SearchUi = SearchUi(),
        panel: ViewerPanel? = null,
        outline: List<PdfOutlineItem>? = null,
        goToMissing: Boolean = false,
        chromeVisible: Boolean = true,
    ): PdfViewerState {
        val sizes = (0 until PAGES).associateWith { letter }
        val layout = ViewerLayout.build(mode, PAGES, { sizes[it] }, viewport.first, viewport.second, zoom)
        val scroll = layout.scrollTo(page, 0f, viewport.first, viewport.second)
        return PdfViewerState(
            loading = false,
            title = "Quarterly report 2026",
            pageCount = PAGES,
            viewMode = mode,
            sizes = sizes,
            layout = layout,
            viewportWidth = viewport.first,
            viewportHeight = viewport.second,
            zoom = zoom,
            scroll = scroll,
            currentPage = page,
            currentLabel = (page + 1).toString(),
            outline = outline,
            panel = panel,
            goToMissing = goToMissing,
            chromeVisible = chromeVisible,
            canGoBack = true,
            canGoForward = false,
            search = search,
        )
    }

    /** A page's preview: white paper with dark lines of text, at the size the engine would draw it at. */
    private fun previews(): Map<TileKey, Bitmap> = (0 until PAGES).associate { page ->
        val level = ViewerPlan.previewLevel(letter, ViewerPlan.PREVIEW_EDGE_PX)
        val scale = RenderLevels.scaleOf(level)
        val width = (letter.width * scale).toInt()
        val height = (letter.height * scale).toInt()
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        canvas.drawColor(AndroidColor.WHITE)
        val ink = Paint().apply { color = AndroidColor.rgb(40, 36, 30) }
        var y = height / 10f
        while (y < height * 0.9f) {
            canvas.drawRect(width * 0.1f, y, width * (0.1f + 0.8f * ((y.toInt() % 3 + 3) / 4f)), y + 4f, ink)
            y += height / 28f
        }
        TileKey.preview(page, level) to bitmap
    }

    private fun content(state: PdfViewerState, images: Map<TileKey, Bitmap> = previews()) {
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.background)) {
                PdfViewerContent(
                    state = state,
                    images = images,
                    onAction = {},
                    onBack = {},
                    onOpenExternal = {},
                )
            }
        }
    }

    @Test
    fun pages_with_their_bars() {
        content(state())
        screenshot.capture("viewer_pages")
    }

    @Test
    fun pages_in_spread_with_the_bars_hidden() {
        content(state(mode = PdfViewMode.SPREAD, page = 1, chromeVisible = false))
        screenshot.capture("viewer_spread_bars_hidden")
    }

    @Test
    fun pages_zoomed_to_a_reading_size() {
        content(state(zoom = ViewerZoom.DOUBLE_TAP, page = 0))
        screenshot.capture("viewer_zoomed")
    }

    @Test
    fun search_with_its_hits_on_the_page() {
        val hits = listOf(
            SearchHit(page = 0, rects = listOf(PdfRect(60f, 80f, 180f, 96f)), excerpt = "…the quarterly report…"),
            SearchHit(page = 0, rects = listOf(PdfRect(60f, 200f, 150f, 216f)), excerpt = "…report shows…"),
        )
        val search = SearchUi(open = true, query = "report", hits = hits, active = 0)
        content(state(search = search))
        screenshot.capture("viewer_search")
    }

    @Test
    fun search_that_found_nothing() {
        val search = SearchUi(open = true, query = "zebra", hits = emptyList(), active = -1)
        content(state(search = search))
        screenshot.capture("viewer_search_none")
    }

    @Test
    fun the_outline_panel() {
        val outline = listOf(
            PdfOutlineItem("Summary", 0, PdfLinkTarget.Page(0)),
            PdfOutlineItem("Revenue", 0, PdfLinkTarget.Page(1)),
            PdfOutlineItem("By region", 1, PdfLinkTarget.Page(1)),
            PdfOutlineItem("Costs", 0, PdfLinkTarget.Page(2)),
        )
        content(state(panel = ViewerPanel.OUTLINE, outline = outline))
        screenshot.capture("viewer_outline")
    }

    @Test
    fun the_outline_of_a_document_that_has_none() {
        content(state(panel = ViewerPanel.OUTLINE, outline = emptyList()))
        screenshot.capture("viewer_outline_empty")
    }

    @Test
    fun the_pages_panel() {
        content(state(panel = ViewerPanel.THUMBNAILS, page = 1))
        screenshot.capture("viewer_thumbnails")
    }

    @Test
    fun go_to_page() {
        content(state(panel = ViewerPanel.GO_TO))
        screenshot.capture("viewer_go_to")
    }

    @Test
    fun go_to_page_with_no_such_page() {
        content(state(panel = ViewerPanel.GO_TO, goToMissing = true))
        screenshot.capture("viewer_go_to_missing")
    }

    @Test
    fun a_password_protected_pdf_says_so() {
        screenshot.setContent {
            PdfViewerContent(
                state = PdfViewerState(loading = false, title = "Locked", failure = ViewerFailure.PASSWORD),
                images = emptyMap(),
                onAction = {},
                onBack = {},
                onOpenExternal = {},
            )
        }
        screenshot.capture("viewer_failure_password")
    }

    @Test
    fun a_pdf_that_cannot_be_read_says_so() {
        screenshot.setContent {
            PdfViewerContent(
                state = PdfViewerState(loading = false, title = "Broken", failure = ViewerFailure.UNREADABLE),
                images = emptyMap(),
                onAction = {},
                onBack = {},
                onOpenExternal = {},
            )
        }
        screenshot.capture("viewer_failure_unreadable")
    }

    @Test
    fun a_protected_pdf_asks_for_its_password() {
        screenshot.setContent {
            PdfViewerContent(
                state = PdfViewerState(
                    loading = false,
                    title = "Lease",
                    failure = ViewerFailure.PASSWORD,
                    passwordPrompt = PasswordPrompt(refused = false),
                ),
                images = emptyMap(),
                onAction = {},
                onBack = {},
                onOpenExternal = {},
            )
        }
        screenshot.capture("viewer_password")
    }

    @Test
    fun a_password_that_was_refused_says_so() {
        screenshot.setContent {
            PdfViewerContent(
                state = PdfViewerState(
                    loading = false,
                    title = "Lease",
                    failure = ViewerFailure.PASSWORD,
                    passwordPrompt = PasswordPrompt(refused = true),
                ),
                images = emptyMap(),
                onAction = {},
                onBack = {},
                onOpenExternal = {},
            )
        }
        screenshot.capture("viewer_password_refused")
    }

    @Test
    fun the_reading_panel_with_night_and_the_screen_kept_on() {
        content(state(panel = ViewerPanel.READING).copy(theme = PdfReadingTheme.NIGHT, keepAwake = true))
        screenshot.capture("viewer_reading")
    }

    @Test
    fun a_text_selection_with_its_bar() {
        val selection = TextSelectionUi(
            page = 0,
            range = PdfTextRange(0, 6),
            text = "report",
            rects = listOf(PdfRect(60f, 80f, 130f, 92f)),
        )
        content(state().copy(selection = selection))
        screenshot.capture("viewer_selection")
    }

    @Test
    fun a_pdf_shared_from_another_app_offers_to_add_it_to_the_library() {
        content(state().copy(external = true, title = "Lease.pdf"))
        screenshot.capture("viewer_external")
    }

    companion object {
        private const val PAGES = 4

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
