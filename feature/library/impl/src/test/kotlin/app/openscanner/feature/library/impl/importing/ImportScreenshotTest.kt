// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl.importing

import app.openscanner.core.domain.importing.ImportOutcome
import app.openscanner.core.domain.importing.PdfImportMode
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The import screen (M1 1.12-01): the two doors, a run in progress, and a run that left a file out. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImportScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private fun draw(state: ImportUiState) {
        screenshot.setContent {
            ImportContent(state = state, onPickPhotos = {}, onPickFiles = {}, onBack = {}, onOpenDocument = {})
        }
    }

    @Test
    fun choose() {
        draw(ImportUiState())
        screenshot.capture("import_choose")
    }

    @Test
    fun choose_with_pdfs_made_into_scans() {
        draw(ImportUiState(pdfs = PdfImportMode.SCAN))
        screenshot.capture("import_choose_pdf_scan")
    }

    @Test
    fun running() {
        draw(ImportUiState(phase = ImportPhase.RUNNING, done = 3, total = 10))
        screenshot.capture("import_running")
    }

    @Test
    fun doneWithOneLeftOut() {
        draw(
            ImportUiState(
                phase = ImportPhase.DONE,
                outcome = ImportOutcome(listOf(DocumentId("d1")), pagesImported = 9, failed = listOf("scan-0007.heic")),
            ),
        )
        screenshot.capture("import_done")
    }

    /** The crop check after an import of pictures (audit3 S5): a doubted outline, the second of three pictures. */
    @Test
    fun cropCheck() {
        val found = Quad(Point(0.1f, 0.12f), Point(0.88f, 0.1f), Point(0.9f, 0.86f), Point(0.12f, 0.9f))
        val page = Page(
            id = PageId("p2"),
            documentId = DocumentId("d1"),
            index = 1,
            originalPath = "/missing/original.jpg",
            engineVersion = "",
        )
        draw(
            ImportUiState(
                phase = ImportPhase.CHECK,
                check = ImportCheck(page = page, position = 1, count = 3, quad = found, found = found, doubtful = true),
            ),
        )
        screenshot.capture("import_crop_check")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
