// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.extract.DocumentFieldsRepository
import app.openscanner.core.domain.extract.DocumentFieldsStage
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.stack.SeparatorCut
import app.openscanner.core.domain.stack.SeparatorSplitter
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.RecognizerRegistry
import java.io.File

/*
 * The document screen's collaborators, for a screenshot that is not about text or fields: no recogniser, no fields, no
 * separator sheet. These are the same stand-ins the document feature's own screenshot tests use; they are copied here
 * because the shell's list-detail test is the one place that draws the library and a document side by side.
 */

/** The fields stage over an empty store. */
internal fun noFields(repository: DocumentRepository): DocumentFieldsStage {
    val dispatchers = TestDispatchers(eager = true)
    return DocumentFieldsStage(
        repository,
        noOcr(),
        DocumentFieldsRepository(FakeDocumentStore().documentFields, dispatchers),
    )
}

/** An OCR job with no recogniser and nothing recorded. */
internal fun noOcr(): OcrJob {
    val dispatchers = TestDispatchers(eager = true)
    return OcrJob(
        recognizers = RecognizerRegistry(emptyList()),
        fileStore = FileStore(File("."), File("."), dispatchers),
        save = { OsResult.success(Unit) },
        dispatchers = dispatchers,
    )
}

/** A splitter that finds no separator sheet. */
internal fun noSeparators(): SeparatorSplitter = SeparatorSplitter { _, _ ->
    OsResult.success(SeparatorCut.NONE)
}
