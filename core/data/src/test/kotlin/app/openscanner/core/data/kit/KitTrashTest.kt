// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.kit

import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.database.KitEntity
import app.openscanner.core.database.KitItemEntity
import app.openscanner.core.model.KitId
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeKitStore
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.emptyTrash
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * A kit deleted to Trash (Milestone R, Y1 + Y2): the kit and its checklist go into Trash, the documents in it are not touched, and
 * Put back returns the kit under its own id with every line.
 */
class KitTrashTest {
    private val kitStore = FakeKitStore()
    private val db = FakeDocumentStore()
    private val kits = KitRepository(kitStore.kits, db.documents, TestDispatchers(eager = true))
    private val trash = emptyTrash(
        handlers = setOf(
            object : TrashKindHandler {
                override val kind: String = TrashKinds.KIT
                override val labelRes: Int = 0

                override suspend fun putBack(item: TrashItem): Boolean = kits.putBack(item)

                override suspend fun deleteForever(item: TrashItem) = Unit
            },
        ),
    )

    @Test
    fun `a deleted kit goes to Trash with its checklist and comes back whole`() = runTest {
        kitStore.seedKit(KitEntity(id = "k", name = "Visa for Japan", template = null, sizeCapBytes = null, createdAt = 1, updatedAt = 1))
        kitStore.seedItem(KitItemEntity("i1", "k", "Passport", null, documentId = null, position = 0, capBytes = null))
        kitStore.seedItem(KitItemEntity("i2", "k", "Bank statement", null, documentId = null, position = 1, capBytes = null))

        val item = kits.deleteToTrash(KitId("k"), trash)!!

        assertThat(item.title).isEqualTo("Visa for Japan")
        assertThat(kitStore.kitRow("k")).isNull()
        assertThat(kitStore.itemsOf("k")).isEmpty()
        assertThat(trash.putBack(item.id)).isTrue()
        assertThat(kitStore.kitRow("k")!!.name).isEqualTo("Visa for Japan")
        assertThat(kitStore.itemsOf("k").map { it.label }).containsExactly("Passport", "Bank statement").inOrder()
    }

    @Test
    fun `a kit that is not there makes no Trash row`() = runTest {
        assertThat(kits.deleteToTrash(KitId("missing"), trash)).isNull()
    }
}
