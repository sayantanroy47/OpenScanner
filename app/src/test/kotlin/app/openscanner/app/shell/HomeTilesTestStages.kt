// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.home.HomeTileRepository
import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.data.people.PersonRepository
import app.openscanner.core.database.DocumentPersonEntity
import app.openscanner.core.database.PersonDao
import app.openscanner.core.database.PersonDocumentRow
import app.openscanner.core.database.PersonEntity
import app.openscanner.core.database.PersonRow
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SemanticIndex
import app.openscanner.core.domain.search.SmartFolders
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeKitStore
import app.openscanner.core.testing.FakeSemanticDao
import app.openscanner.feature.library.impl.HomeTilesViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/*
 * The Home row's view model, for the shell's list-detail screenshot. The library screen draws the row above its grid, so the
 * factory has to supply a [HomeTilesViewModel] or the screen throws "Unknown model class" before anything is captured. This is the
 * same stand-in the library feature's own screenshot tests use, copied here for the same reason as LibraryTestStages.kt: a test
 * source set of one module cannot be imported by another.
 */

/**
 * The Home row's view model over the screenshot tests' fakes. Nothing is pinned here, so a baseline pins the row's layout and not
 * the contents of a library.
 */
internal fun homeTilesViewModelOverFakes(
    store: FakeDocumentStore,
    documents: DocumentRepository,
    folders: FolderRepository,
    dispatchers: AppDispatchers,
): HomeTilesViewModel {
    val kitStore = FakeKitStore()
    val semanticDao = FakeSemanticDao()
    val natural = NaturalSearch(
        words = SearchProvider(store.search, dispatchers),
        semantic = SemanticIndex(semanticDao, dispatchers, dimension = 3),
        semanticDao = semanticDao,
        documents = store.documents,
        pages = store.pages,
        dispatchers = dispatchers,
    )
    return HomeTilesViewModel(
        tiles = HomeTileRepository(kitStore.homeTiles, dispatchers),
        folders = folders,
        kits = KitRepository(kitStore.kits, store.documents, dispatchers),
        people = PersonRepository(NoPeople, store.documents, dispatchers),
        searches = SmartFolders(semanticDao, dispatchers),
        naturalSearch = natural,
        documents = documents,
    )
}

/** A library with no people in it: the row reads an empty list of them. Nothing a screenshot does writes to them. */
private object NoPeople : PersonDao {
    override fun observeAll(): Flow<List<PersonRow>> = flowOf(emptyList())

    override fun observeOfDocument(documentId: String): Flow<List<PersonRow>> = flowOf(emptyList())

    override suspend fun byId(id: String): PersonEntity? = null

    override fun observeEntity(id: String): Flow<PersonEntity?> = flowOf(null)

    override fun observeDocuments(personId: String): Flow<List<PersonDocumentRow>> = flowOf(emptyList())

    override suspend fun insert(person: PersonEntity) = unwritten()

    override suspend fun update(person: PersonEntity) = unwritten()

    override suspend fun delete(id: String) = unwritten()

    override suspend fun assign(links: List<DocumentPersonEntity>) = unwritten()

    override suspend fun unassign(documentId: String, personId: String) = unwritten()

    override suspend fun setExpiry(documentId: String, personId: String, expiresAt: Long?) = unwritten()

    override suspend fun assignmentsOf(documentIds: List<String>): List<DocumentPersonEntity> = emptyList()

    override suspend fun assignmentsOfPerson(personId: String): List<DocumentPersonEntity> = emptyList()

    override suspend fun assignment(documentId: String, personId: String): DocumentPersonEntity? = null

    private fun unwritten(): Nothing = error("The screenshot's library has no people, so nothing should write to them")
}
