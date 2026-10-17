// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.viewer.PdfSize
import java.io.File

/**
 * What the workspace tests draw the real viewer from: a three-page document laid out on a phone-sized viewport, with no page
 * images, so each page is paper. The viewer itself, its chrome and its panels are the real composables.
 */
internal fun fixtureViewer(title: String): PdfViewerState {
    val letter = PdfSize(612f, 792f)
    val layout = ViewerLayout.build(
        mode = PdfViewMode.CONTINUOUS,
        pageCount = 3,
        sizeOf = { letter },
        viewportWidth = VIEWPORT_WIDTH,
        viewportHeight = VIEWPORT_HEIGHT,
        zoom = 1f,
    )
    return PdfViewerState(
        loading = false,
        title = title,
        pageCount = 3,
        sizes = mapOf(0 to letter, 1 to letter, 2 to letter),
        layout = layout,
        viewportWidth = VIEWPORT_WIDTH,
        viewportHeight = VIEWPORT_HEIGHT,
    )
}

/** A library that knows the documents it is given by title, and keeps no files: the workspace reads only their titles. */
internal class FixtureLibrary(private val titles: Map<DocumentId, String>) : ViewerLibrary {
    override suspend fun title(id: DocumentId): String? = titles[id]

    override suspend fun pdfFile(id: DocumentId): File? = null

    override suspend fun viewMode(id: DocumentId): PdfViewMode = PdfViewMode.CONTINUOUS

    override suspend fun setViewMode(id: DocumentId, mode: PdfViewMode) = Unit

    override suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean = false

    override suspend fun editCopy(id: DocumentId): File? = null

    override suspend fun replacePdf(id: DocumentId, edited: File): Boolean = false

    override suspend fun discardEditCopy(copy: File) = Unit

    override suspend fun trimMargins(id: DocumentId): Boolean = false

    override suspend fun setTrimMargins(id: DocumentId, trim: Boolean) = Unit
}

internal const val VIEWPORT_WIDTH: Float = 360f
internal const val VIEWPORT_HEIGHT: Float = 640f
