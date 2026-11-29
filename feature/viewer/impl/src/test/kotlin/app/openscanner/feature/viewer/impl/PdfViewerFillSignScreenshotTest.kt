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
import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldType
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
 * Fill and sign's screens (M4 4.1): a focused field with its suggestions and recent entries, a text mark waiting for its text, a
 * picture waiting to be written, and the apply-to-pages sheet. Baselines are recorded by the orchestrator's build pass; these tests
 * only describe the states.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfViewerFillSignScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val letter = PdfSize(612f, 792f)
    private val viewport = 360f to 640f

    private fun state(fill: FillSignUi): PdfViewerState {
        val sizes = (0 until PAGES).associateWith { letter }
        val layout = ViewerLayout.build(
            PdfViewMode.CONTINUOUS,
            PAGES,
            { sizes[it] },
            viewport.first,
            viewport.second,
            1f,
        )
        val scroll = layout.scrollTo(0, 0f, viewport.first, viewport.second)
        return PdfViewerState(
            loading = false,
            title = "Application form",
            pageCount = PAGES,
            viewMode = PdfViewMode.CONTINUOUS,
            sizes = sizes,
            layout = layout,
            viewportWidth = viewport.first,
            viewportHeight = viewport.second,
            scroll = scroll,
            currentPage = 0,
            currentLabel = "1",
            canGoBack = false,
            canGoForward = false,
            fill = fill,
        )
    }

    /** A page's preview: white paper with dark lines of text, as the other viewer screenshots draw it. */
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

    private val fields = listOf(
        textField(1, "Applicant", top = 120f, tooltip = "Full name", value = ""),
        textField(2, "Email", top = 160f, tooltip = "Email address", value = ""),
        textField(3, "Agree", top = 200f, type = FormFieldType.CHECKBOX),
    )

    @Test
    fun a_focused_field_with_a_profile_suggestion_and_recent_entries() {
        val focused = FillSignUi(
            active = true,
            fields = fields,
            focusedId = 1,
            focusedLabel = "Full name",
            suggestions = listOf(FillSuggestion("FULL_NAME", "Jane Doe")),
            recent = listOf("Jane Doe", "J. Doe"),
        )
        content(state(focused))
        screenshot.capture("viewer_fill_field")
    }

    @Test
    fun a_text_mark_waiting_for_its_text_on_a_flat_scan() {
        val pending = FillSignUi(
            active = true,
            tool = FillTool.TEXT,
            pendingText = PendingTextMark(
                page = 0,
                rect = PdfRect(60f, 120f, 220f, 138f),
                tool = FillTool.TEXT,
                combCount = 6,
                text = "Maya Chen",
            ),
        )
        content(state(pending))
        screenshot.capture("viewer_fill_text_mark")
    }

    @Test
    fun a_picture_placed_and_waiting_to_be_written_with_the_message_of_the_last_action() {
        val placed = FillSignUi(
            active = true,
            tool = FillTool.SIGNATURE,
            pictures = listOf(FillPictureChoice("sig", app.openscanner.engine.signature.SignatureKind.SIGNATURE, "Signature", 2f)),
            chosenPictureId = "sig",
            pendingPictures = listOf(PendingPicture(0, 0.8f, 0.9f, "sig", 140f, 70f)),
            message = FillSignMessage.PICK_PICTURE,
        )
        content(state(placed))
        screenshot.capture("viewer_fill_picture")
    }

    @Test
    fun a_flat_document_with_no_fields_shows_the_hint_for_the_tool_in_use() {
        content(state(FillSignUi(active = true, tool = FillTool.CHECK)))
        screenshot.capture("viewer_fill_flat_hint")
    }

    @Test
    fun a_date_field_with_the_date_picker_open_on_the_day_it_holds() {
        val dated = fields + textField(4, "Dob", top = 240f, tooltip = "Date of birth", value = "03/12/1990").copy(
            scripts = FormFieldScripts(keystroke = "AFDate_KeystrokeEx(\"mm/dd/yyyy\");"),
        )
        content(
            state(
                FillSignUi(
                    active = true,
                    fields = dated,
                    focusedId = 4,
                    focusedLabel = "Date of birth",
                    draft = "03/12/1990",
                    datePickerOpen = true,
                ),
            ),
        )
        screenshot.capture("viewer_fill_date_picker")
    }

    @Test
    fun a_flat_date_mark_waiting_to_be_placed_with_its_date_picker_open() {
        val pending = FillSignUi(
            active = true,
            tool = FillTool.DATE,
            pendingText = PendingTextMark(
                page = 0,
                rect = PdfRect(60f, 120f, 180f, 132f),
                tool = FillTool.DATE,
                combCount = 6,
                text = "18 Oct 2026",
            ),
            datePickerOpen = true,
        )
        content(state(pending))
        screenshot.capture("viewer_fill_date_mark_picker")
    }

    /** The region a loupe shows: a few lines of dark text on white paper, drawn at the loupe's magnification. */
    private fun loupeImage(): Bitmap {
        val bitmap = createBitmap(LOUPE_PIXELS, LOUPE_PIXELS, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        canvas.drawColor(AndroidColor.WHITE)
        val ink = Paint().apply { color = AndroidColor.rgb(40, 36, 30) }
        var y = 14f
        while (y < LOUPE_PIXELS - 10f) {
            canvas.drawRect(12f, y, LOUPE_PIXELS - 12f, y + 4f, ink)
            y += 16f
        }
        return bitmap
    }

    @Test
    fun a_loupe_held_over_a_form_shows_the_region_under_the_finger_above_it() {
        val held = state(FillSignUi(active = true, fields = fields)).copy(
            loupe = FillLoupeUi(screenX = 180f, screenY = 300f, image = loupeImage()),
        )
        content(held)
        screenshot.capture("viewer_fill_loupe")
    }

    companion object {
        private const val PAGES = 3
        private const val LOUPE_PIXELS = 240

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
