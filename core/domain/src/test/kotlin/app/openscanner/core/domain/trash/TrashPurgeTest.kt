// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.trash

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.trashOver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * The 30-day purge (FR-LIB-006, Milestone R D3): documents and the generic items both go once their 30 days have passed, each
 * item through its kind's handler, and what is younger stays.
 */
class TrashPurgeTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val db = FakeDocumentStore()
    private val items = FakeTrashItemDao()
    private var clock = START

    private val repository by lazy {
        DocumentRepository(db.documents, db.pages, db.versions, temp.store, dispatchers, now = { clock })
    }
    private val actions by lazy { DocumentActions(repository, dispatchers) }

    private val deleted = mutableListOf<String>()
    private val handler = object : TrashKindHandler {
        override val kind: String = TrashKinds.RULE
        override val labelRes: Int = 0

        override suspend fun putBack(item: TrashItem): Boolean = true

        override suspend fun deleteForever(item: TrashItem) {
            deleted += item.ownerRef
        }
    }
    private val trash by lazy { trashOver(repository, items = items, handlers = setOf(handler), now = { clock }) }

    private suspend fun trashedDocument(title: String): String {
        val document = repository.create(title = title)
        val page = Ids.page()
        val original = temp.store.originalFile(document.id, page).apply {
            parentFile?.mkdirs()
            writeText(title)
        }
        repository.addPage(document.id, original.absolutePath, "h", "capture", pageId = page)
        repository.trash(document.id)
        return document.id.value
    }

    @Test
    fun `one purge takes the old documents and the old items, and keeps the young ones`() = runTest {
        val oldDocument = trashedDocument("Old letter")
        trash.add(TrashKinds.RULE, ownerRef = "old-rule", title = "Old rule", payload = "{}")
        clock += 20.days.inWholeMilliseconds
        val youngDocument = trashedDocument("Young letter")
        trash.add(TrashKinds.RULE, ownerRef = "young-rule", title = "Young rule", payload = "{}")
        clock += 11.days.inWholeMilliseconds

        val purged = TrashPurgeWorker.purge(actions, trash, now = Instant.fromEpochMilliseconds(clock))

        assertThat(purged).isEqualTo(2)
        assertThat(repository.document(DocumentId(oldDocument))).isNull()
        assertThat(repository.document(DocumentId(youngDocument))).isNotNull()
        assertThat(deleted).containsExactly("old-rule")
        assertThat(items.snapshot.map { it.ownerRef }).containsExactly("young-rule")
    }

    @Test
    fun `a build without the generic Trash purges documents alone`() = runTest {
        trashedDocument("Old letter")
        clock += 31.days.inWholeMilliseconds

        assertThat(TrashPurgeWorker.purge(actions, trash = null, now = Instant.fromEpochMilliseconds(clock))).isEqualTo(1)
    }

    private companion object {
        const val START: Long = 1_760_000_000_000L
    }
}
