// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult

/**
 * A test double for [PdfEditor]: it records each assembly and answers its size from [sizeOf]. It writes nothing, so a test can
 * say exactly what the writer was asked for and what it would have produced.
 */
class FakePdfEditor(
    private val sizeOf: (PdfAssembly) -> Long = { assembly -> 1_000L + 100L * assembly.sources.sumOf { it.pages.size } },
) : PdfEditor {
    val assemblies = mutableListOf<PdfAssembly>()

    override suspend fun inspect(path: String, password: String?): PdfOpenResult = error("not used by this test")

    override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
        assemblies += assembly
        return PdfWriteResult.Written(assembly.destination, sizeOf(assembly))
    }

    override suspend fun editInPlace(
        path: String,
        password: String?,
        pages: List<PdfSourcePage>,
    ): PdfInPlaceResult = error("not used by this test")

    override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = error("not used by this test")

    override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
        error("not used by this test")

    override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult =
        error("not used by this test")
}
