// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** A scan for a test, with the given id and title. */
fun testScan(id: String, title: String = "Scan $id"): Document = testDocument(id, title).copy(kind = DocumentKind.SCAN)

/**
 * A library for the picker tests: the documents it is given, and the PDF copy each scan makes when it is picked, by scan id. Setting
 * [copyFailure] makes every copy fail. [copyRequests] records the scans that were asked for a copy, so a test can see a copy was reused.
 */
class FakePdfLibrary : PdfLibrary {
    val library = MutableStateFlow<List<Document>>(emptyList())
    val copies = HashMap<DocumentId, Document>()
    var copyFailure: OsError? = null
    val copyRequests = ArrayList<DocumentId>()

    override fun pickable(): Flow<List<Document>> = library

    override suspend fun pdfFor(document: Document): OsResult<Document> {
        if (document.kind == DocumentKind.PDF) return OsResult.success(document)
        copyRequests += document.id
        copyFailure?.let { return OsResult.failure(it) }
        val copy = copies[document.id] ?: return OsResult.failure(OsError.NotFound)
        return OsResult.success(copy)
    }
}
