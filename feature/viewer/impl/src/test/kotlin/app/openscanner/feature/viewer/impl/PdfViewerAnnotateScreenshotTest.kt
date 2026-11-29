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
import app.openscanner.core.model.PdfViewMode
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.engine.pdf.tiles.RenderLevels
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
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
 * Annotate mode's screens: the toolbar with a tool and a stroke in progress, the list of every annotation, and the text being
 * written. Baselines are recorded by the orchestrator's build pass; these tests only describe the states.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfViewerAnnotateScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val letter = PdfSize(612f, 792f)
    private val viewport = 360f to 640f

    private fun state(annotate: AnnotateUi, page: Int = 0): PdfViewerState {
        val sizes = (0 until PAGES).associateWith { letter }
        val layout = app.openscanner.feature.viewer.impl.ViewerLayout.build(
            PdfViewMode.CONTINUOUS,
            PAGES,
            { sizes[it] },
            viewport.first,
            viewport.second,
            1f,
        )
        val scroll = layout.scrollTo(page, 0f, viewport.first, viewport.second)
        return PdfViewerState(
            loading = false,
            title = "Quarterly report 2026",
            pageCount = PAGES,
            viewMode = PdfViewMode.CONTINUOUS,
            sizes = sizes,
            layout = layout,
            viewportWidth = viewport.first,
            viewportHeight = viewport.second,
            scroll = scroll,
            currentPage = page,
            currentLabel = (page + 1).toString(),
            canGoBack = false,
            canGoForward = false,
            annotate = annotate,
        )
    }

    /** A page's preview, as the other viewer screenshots draw it: white paper with dark lines of text. */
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
            canvas.drawRect(width * 0.1f, y, width * 0.8f, y + 4f, ink)
            y += height / 28f
        }
        TileKey.preview(page, level) to bitmap
    }

    private fun content(state: PdfViewerState) {
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.background)) {
                PdfViewerContent(
                    state = state,
                    images = previews(),
                    onAction = {},
                    onBack = {},
                    onOpenExternal = {},
                )
            }
        }
    }

    @Test
    fun the_toolbar_with_the_pen_and_a_stroke_in_progress() {
        val ink = AnnotateDraft.Ink(
            page = 0,
            points = listOf(PdfPoint(60f, 120f), PdfPoint(120f, 90f), PdfPoint(180f, 140f), PdfPoint(240f, 100f)),
            width = 3f,
            opacity = 1f,
        )
        content(state(AnnotateUi(active = true, tool = AnnotateTool.INK, draft = ink)))
        screenshot.capture("viewer_annotate_pen")
    }

    @Test
    fun the_toolbar_with_a_selected_box_and_its_handle() {
        val box = PdfAnnotation(
            id = 4,
            page = 0,
            kind = AnnotationKind.RECTANGLE,
            rect = PdfRect(60f, 120f, 220f, 260f),
            borderWidth = 2f,
        )
        content(state(AnnotateUi(active = true, tool = AnnotateTool.SELECT, selection = box)))
        screenshot.capture("viewer_annotate_selected")
    }

    @Test
    fun the_text_being_written_for_a_note() {
        val pending = PendingText(
            page = 0,
            rect = PdfRect(60f, 120f, 84f, 144f),
            kind = AnnotationKind.NOTE,
            text = "Check the date",
        )
        content(state(AnnotateUi(active = true, tool = AnnotateTool.NOTE, pending = pending)))
        screenshot.capture("viewer_annotate_note_text")
    }

    @Test
    fun the_list_of_every_annotation_in_the_document() {
        val listed = listOf(
            PdfAnnotation(id = 1, page = 0, kind = AnnotationKind.HIGHLIGHT, rect = PdfRect(10f, 10f, 100f, 20f)),
            PdfAnnotation(id = 2, page = 2, kind = AnnotationKind.NOTE, rect = PdfRect(10f, 10f, 34f, 34f), contents = "Ask Maya"),
        )
        content(state(AnnotateUi(active = true, tool = AnnotateTool.SELECT, listOpen = true, listed = listed)))
        screenshot.capture("viewer_annotate_list")
    }

    @Test
    fun a_refused_change_says_so_and_nothing_else_moves() {
        content(
            state(AnnotateUi(active = true, tool = AnnotateTool.HIGHLIGHT, message = AnnotateMessage.WRITE_REFUSED)),
        )
        screenshot.capture("viewer_annotate_refused")
    }

    @Test
    fun the_stamp_chooser_with_a_standard_stamp_chosen() {
        content(state(AnnotateUi(active = true, tool = AnnotateTool.STAMP, stamp = StampChoice.Standard("Approved"))))
        screenshot.capture("viewer_annotate_stamp")
    }

    @Test
    fun the_line_tool_with_its_ends_and_a_dashed_border() {
        content(
            state(
                AnnotateUi(
                    active = true,
                    tool = AnnotateTool.ARROW,
                    lineStart = PdfLineEnding.CIRCLE,
                    lineEnd = PdfLineEnding.OPEN_ARROW,
                    dashed = true,
                ),
            ),
        )
        screenshot.capture("viewer_annotate_line_ends")
    }

    @Test
    fun the_comments_panel_with_two_reviewers_and_a_reply() {
        val listed = listOf(
            PdfAnnotation(
                id = 7,
                page = 0,
                kind = AnnotationKind.NOTE,
                rect = PdfRect(60f, 120f, 84f, 144f),
                contents = "Check the date on this page",
                author = "Asha Rao",
            ),
            PdfAnnotation(
                id = 9,
                page = 0,
                kind = AnnotationKind.NOTE,
                rect = PdfRect(96f, 120f, 120f, 144f),
                contents = "Dated correctly",
                author = "Ben Ortiz",
                inReplyTo = 7,
            ),
            PdfAnnotation(
                id = 12,
                page = 2,
                kind = AnnotationKind.NOTE,
                rect = PdfRect(60f, 200f, 84f, 224f),
                contents = "Confirm the total",
                author = "Ben Ortiz",
                status = ReviewStatus.REJECTED,
            ),
        )
        content(
            state(
                AnnotateUi(
                    active = true,
                    tool = AnnotateTool.SELECT,
                    listOpen = true,
                    listed = listed,
                    selection = listed.first(),
                    recent = RecentStyles().withReviewer("Asha Rao"),
                ),
            ),
        )
        screenshot.capture("viewer_annotate_comments")
    }

    @Test
    fun the_voice_comment_panel_before_recording() {
        content(state(AnnotateUi(active = true, tool = AnnotateTool.VOICE, voice = VoicePlacement(0, PdfPoint(60f, 120f)))))
        screenshot.capture("viewer_annotate_voice")
    }

    companion object {
        private const val PAGES = 4

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
