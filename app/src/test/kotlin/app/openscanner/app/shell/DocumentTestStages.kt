// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.extract.DocumentFieldsRepository
import app.openscanner.core.domain.extract.DocumentFieldsStage
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.learn.ClassifierRepository
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.stack.SeparatorCut
import app.openscanner.core.domain.stack.SeparatorSplitter
import app.openscanner.core.domain.suggest.DocumentText
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSuggestStore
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

/** The values read from text over an empty store: no date, issuer or title has been read. */
internal fun noExtracted(): ExtractedFieldRepository =
    ExtractedFieldRepository(FakeDocumentStore().extractedFields, TestDispatchers(eager = true))

/** Custom fields over an empty store: the document type defines none. */
internal fun noCustomFields(): CustomFieldRepository =
    CustomFieldRepository(FakeSuggestStore().customFields, TestDispatchers(eager = true))

/**
 * The suggestion use cases over in-memory stores, with [repository] as the documents they act on. The shell's list-detail test does
 * not edit a custom field, so the folder and tag stores behind these are empty.
 */
internal fun suggestionActionsOver(repository: DocumentRepository): SuggestionActions {
    val dispatchers = TestDispatchers(eager = true)
    val suggest = FakeSuggestStore()
    val other = FakeDocumentStore()
    return SuggestionActions(
        store = SuggestionRepository(suggest.suggestions, suggest.history, dispatchers),
        documents = repository,
        tags = TagRepository(tags = other.tags, dispatchers = dispatchers),
        folders = FolderRepository(folders = other.folders, documents = other.documents, dispatchers = dispatchers),
        correspondents = CorrespondentRepository(suggest.correspondents, dispatchers),
        fields = CustomFieldRepository(suggest.customFields, dispatchers),
        classifier = ClassifierRepository(suggest.classifier, dispatchers),
        extracted = noExtracted(),
        text = DocumentText(repository, noOcr()),
    )
}
