// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.learn.ClassifierRepository
import app.openscanner.core.domain.suggest.DocumentText
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSuggestStore
import app.openscanner.core.testing.TestDispatchers

/** Custom fields over an empty store: the document type defines none, which is what most screen tests want. */
internal fun noCustomFields(): CustomFieldRepository =
    CustomFieldRepository(FakeSuggestStore().customFields, TestDispatchers(eager = true))

/**
 * The suggestion use cases over in-memory stores, with [repository] as the documents they act on. A screen test that does not edit a
 * custom field never reaches the parts that touch the other stores (the folder and tag lists), so those are empty.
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
