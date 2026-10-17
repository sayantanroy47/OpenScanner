// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.extract.DocumentFieldsRepository
import app.openscanner.core.domain.extract.DocumentFieldsStage
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.RecognizerRegistry
import java.io.File

/** The fields stage over an empty store: no card or passport has been read, which is what most screen tests want. */
internal fun noFields(repository: DocumentRepository): DocumentFieldsStage {
    val dispatchers = TestDispatchers(eager = true)
    return DocumentFieldsStage(
        repository,
        noOcr(),
        DocumentFieldsRepository(FakeDocumentStore().documentFields, dispatchers),
    )
}

/** The values read from text over an empty store: no date, issuer or title has been read, which is what most screen tests want. */
internal fun noExtracted(): ExtractedFieldRepository =
    ExtractedFieldRepository(FakeDocumentStore().extractedFields, TestDispatchers(eager = true))

/** An OCR job with no recogniser and nothing recorded: what a document screen test needs when text is not the subject. */
internal fun noOcr(): OcrJob {
    val dispatchers = TestDispatchers(eager = true)
    return OcrJob(
        recognizers = RecognizerRegistry(emptyList()),
        fileStore = FileStore(File("."), File("."), dispatchers),
        save = { OsResult.success(Unit) },
        dispatchers = dispatchers,
    )
}

/** A splitter that finds no separator sheet, for tests that do not cut documents. */
internal fun noSeparators(): app.openscanner.core.domain.stack.SeparatorSplitter =
    app.openscanner.core.domain.stack.SeparatorSplitter { _, _ ->
        app.openscanner.core.common.OsResult.success(app.openscanner.core.domain.stack.SeparatorCut.NONE)
    }
