// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import app.openscanner.core.domain.pdf.SearchableResult
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.PageLabelStyle
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The three PDF structure tabs in the variant matrix (M3 5.2): make-searchable with a finished result, the bookmark editor with
 * a generated preview, and the page-label editor with a range. Each is drawn from a plain state. Baselines are not recorded in
 * the implementation pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfStructureScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val bookmarks = listOf(
        OutlineEntry("Introduction", 0, 0),
        OutlineEntry("Background", 1, 1),
        OutlineEntry("Method", 4, 0),
    )

    @Test
    fun searchableWithResult() {
        screenshot.setContent {
            PdfStructureContent(
                state = PdfStructureUiState(
                    section = PdfStructureSection.SEARCHABLE,
                    loading = false,
                    pageCount = 6,
                    searchable = SearchableResult.Done(
                        pagesRead = listOf(1, 2, 4),
                        pagesKept = 3,
                        garbledPages = listOf(2),
                        failedPages = emptyList(),
                        sidecars = emptyList(),
                    ),
                    undoable = true,
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("pdf_structure_searchable_result")
    }

    @Test
    fun bookmarksWithPreview() {
        screenshot.setContent {
            PdfStructureContent(
                state = PdfStructureUiState(
                    section = PdfStructureSection.BOOKMARKS,
                    loading = false,
                    pageCount = 12,
                    bookmarks = bookmarks,
                    autoBookmarksOffered = true,
                    proposal = bookmarks,
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("pdf_structure_bookmarks_preview")
    }

    @Test
    fun pageLabelsWithRange() {
        screenshot.setContent {
            PdfStructureContent(
                state = PdfStructureUiState(
                    section = PdfStructureSection.LABELS,
                    loading = false,
                    pageCount = 12,
                    labelRanges = listOf(
                        PageLabelRange(0, PageLabelStyle.ROMAN_LOWER),
                        PageLabelRange(4, PageLabelStyle.DECIMAL, firstNumber = 1),
                    ),
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("pdf_structure_labels_range")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
