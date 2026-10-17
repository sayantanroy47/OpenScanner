// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.domain.pdf.GarbledPageFallback
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import java.io.File

/** A rasteriser that draws nothing: the viewer tests' pages have usable text, so the OCR fallback is never asked for a picture. */
private object NoPictures : DocumentRasterizer {
    override suspend fun pageCount(file: File): Int = 0

    override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? = null
}

/** The OCR fallback the viewer's tests give the ViewModel: no recogniser, so a garbled page keeps its own text. */
internal fun noRecogniserFallback(): GarbledPageFallback =
    GarbledPageFallback(TestDispatchers(eager = true), NoPictures, RecognizerRegistry(emptyList()))
