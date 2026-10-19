// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.folder

import app.openscanner.core.common.OsError
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.FolderId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.folder
import app.openscanner.core.testing.seed
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** M2 2.1, FR-LIB-002: the folder tree, what a removal does with its contents, and that the tree stays a tree. */
class FolderRepositoryTest {
    private val store = FakeDocumentStore()
    private val repository = FolderRepository(store.folders, store.documents, TestDispatchers(eager = true), now = { 100L })

    private fun id(value: String) = FolderId(value)

    @Test
    fun a_created_folder_is_listed_at_the_top_level() = runTest {
        val made = repository.create("Tax", parent = null).getOrNull()!!

        val top = repository.observeChildren(null).first()

        assertThat(top.map { it.id }).containsExactly(made.id)
        assertThat(made.name).isEqualTo("Tax")
    }

    @Test
    fun a_blank_name_is_refused() = runTest {
        val result = repository.create("   ", parent = null)

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("error_folder_name_empty"))
    }

    @Test
    fun a_name_already_used_by_a_sibling_is_refused_whatever_its_case() = runTest {
        repository.create("Tax", parent = null)

        val result = repository.create("tax", parent = null)

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("error_folder_exists"))
    }

    @Test
    fun the_same_name_is_fine_under_a_different_parent() = runTest {
        val a = repository.create("Work", parent = null).getOrNull()!!
        val b = repository.create("Home", parent = null).getOrNull()!!

        val nested = repository.create("Receipts", parent = a.id)
        val again = repository.create("Receipts", parent = b.id)

        assertThat(nested.isSuccess).isTrue()
        assertThat(again.isSuccess).isTrue()
    }

    @Test
    fun a_parent_that_does_not_exist_is_refused() = runTest {
        val result = repository.create("Orphan", parent = id("missing"))

        assertThat(result.errorOrNull()).isEqualTo(OsError.NotFound)
    }

    @Test
    fun the_breadcrumb_runs_from_the_top_level_down_to_the_folder() = runTest {
        store.seed(folders = listOf(folder("a"), folder("b", parent = "a"), folder("c", parent = "b")))

        val crumbs = repository.breadcrumb(id("c"))

        assertThat(crumbs.map { it.id.value }).containsExactly("a", "b", "c").inOrder()
        assertThat(repository.breadcrumb(null)).isEmpty()
    }

    @Test
    fun renaming_to_a_sibling_name_is_refused_but_keeping_the_own_name_is_fine() = runTest {
        store.seed(folders = listOf(folder("a", name = "Alpha"), folder("b", name = "Beta")))

        assertThat(repository.rename(id("a"), "beta").errorOrNull()).isEqualTo(OsError.Failed("error_folder_exists"))
        assertThat(repository.rename(id("a"), "Alpha").isSuccess).isTrue()
        assertThat(repository.rename(id("a"), "Gamma").isSuccess).isTrue()
        assertThat(store.folders.byId("a")?.name).isEqualTo("Gamma")
    }

    @Test
    fun a_folder_cannot_be_moved_into_itself_or_into_anything_below_it() = runTest {
        store.seed(folders = listOf(folder("a"), folder("b", parent = "a"), folder("c", parent = "b")))

        assertThat(repository.move(id("a"), id("a")).errorOrNull()).isEqualTo(OsError.Failed("error_folder_cycle"))
        assertThat(repository.move(id("a"), id("c")).errorOrNull()).isEqualTo(OsError.Failed("error_folder_cycle"))
        assertThat(store.folders.byId("a")?.parentId).isNull()
    }

    @Test
    fun a_folder_can_move_to_the_top_level_or_into_a_sibling_branch() = runTest {
        store.seed(folders = listOf(folder("a"), folder("b", parent = "a"), folder("x")))

        assertThat(repository.move(id("b"), id("x")).isSuccess).isTrue()
        assertThat(store.folders.byId("b")?.parentId).isEqualTo("x")
        assertThat(repository.move(id("b"), null).isSuccess).isTrue()
        assertThat(store.folders.byId("b")?.parentId).isNull()
    }

    @Test
    fun keeping_the_contents_moves_documents_and_subfolders_up_one_level() = runTest {
        store.seed(
            folders = listOf(folder("top"), folder("mid", parent = "top"), folder("kid", parent = "mid")),
            documents = listOf(doc("d1", folder = "mid"), doc("d2", folder = "kid")),
        )

        val removal = repository.remove(id("mid"), FolderContents.KEEP).getOrNull()!!

        assertThat(store.folders.byId("mid")).isNull()
        assertThat(store.folders.byId("kid")?.parentId).isEqualTo("top")
        assertThat(store.documents.byId("d1")?.folderId).isEqualTo("top")
        assertThat(store.documents.byId("d2")?.folderId).isEqualTo("kid")
        assertThat(removal.documentCount).isEqualTo(1)
        assertThat(removal.folderCount).isEqualTo(1)
    }

    @Test
    fun keeping_the_contents_is_refused_when_a_subfolder_would_share_a_name_with_a_sibling_and_nothing_moves() = runTest {
        store.seed(
            folders = listOf(
                folder("top"),
                folder("mid", parent = "top", name = "Mid"),
                folder("kid", parent = "mid", name = "Tax"),
                folder("sib", parent = "top", name = "tax"),
            ),
        )

        val result = repository.remove(id("mid"), FolderContents.KEEP)

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("error_folder_exists"))
        assertThat(store.folders.byId("mid")?.parentId).isEqualTo("top")
        assertThat(store.folders.byId("kid")?.parentId).isEqualTo("mid")
    }

    @Test
    fun taking_back_a_kept_removal_puts_the_folder_its_documents_and_its_subfolders_back() = runTest {
        store.seed(
            folders = listOf(folder("top"), folder("mid", parent = "top"), folder("kid", parent = "mid")),
            documents = listOf(doc("d1", folder = "mid"), doc("d2", folder = "mid")),
        )
        val removal = repository.remove(id("mid"), FolderContents.KEEP).getOrNull()!!

        assertThat(repository.restore(removal).isSuccess).isTrue()

        assertThat(store.folders.byId("mid")?.parentId).isEqualTo("top")
        assertThat(store.folders.byId("kid")?.parentId).isEqualTo("mid")
        assertThat(store.documents.byId("d1")?.folderId).isEqualTo("mid")
        assertThat(store.documents.byId("d2")?.folderId).isEqualTo("mid")
    }

    @Test
    fun keeping_the_contents_also_moves_trashed_documents_so_none_points_at_the_removed_folder() = runTest {
        store.seed(
            folders = listOf(folder("f")),
            documents = listOf(doc("live", folder = "f"), doc("gone", folder = "f", trashedAt = 5L)),
        )

        repository.remove(id("f"), FolderContents.KEEP)

        assertThat(store.documents.byId("gone")?.folderId).isNull()
        assertThat(store.documents.byId("live")?.folderId).isNull()
        assertThat(store.documents.byId("gone")?.trashedAt).isEqualTo(5L)
    }

    @Test
    fun trashing_the_contents_trashes_live_documents_below_and_removes_the_folders() = runTest {
        store.seed(
            folders = listOf(folder("f"), folder("sub", parent = "f")),
            documents = listOf(
                doc("d1", folder = "f"),
                doc("d2", folder = "sub"),
                doc("d3", folder = "sub", isDraft = true),
                doc("other", folder = null),
            ),
        )

        val removal = repository.remove(id("f"), FolderContents.TRASH).getOrNull()!!

        assertThat(store.folders.byId("f")).isNull()
        assertThat(store.folders.byId("sub")).isNull()
        assertThat(store.documents.byId("d1")?.trashedAt).isNotNull()
        assertThat(store.documents.byId("d2")?.trashedAt).isNotNull()
        assertThat(store.documents.byId("d3")?.trashedAt).isNull()
        assertThat(store.documents.byId("other")?.trashedAt).isNull()
        assertThat(removal.documentCount).isEqualTo(2)
    }

    @Test
    fun taking_back_a_trashed_removal_restores_the_folders_and_the_documents_untrashed() = runTest {
        store.seed(
            folders = listOf(folder("f"), folder("sub", parent = "f")),
            documents = listOf(doc("d1", folder = "f"), doc("d2", folder = "sub")),
        )
        val removal = repository.remove(id("f"), FolderContents.TRASH).getOrNull()!!

        assertThat(repository.restore(removal).isSuccess).isTrue()

        assertThat(store.folders.byId("f")?.parentId).isNull()
        assertThat(store.folders.byId("sub")?.parentId).isEqualTo("f")
        assertThat(store.documents.byId("d1")?.trashedAt).isNull()
        assertThat(store.documents.byId("d1")?.folderId).isEqualTo("f")
        assertThat(store.documents.byId("d2")?.trashedAt).isNull()
        assertThat(store.documents.byId("d2")?.folderId).isEqualTo("sub")
    }

    @Test
    fun removing_an_unknown_folder_is_not_found() = runTest {
        assertThat(repository.remove(id("nope"), FolderContents.KEEP).errorOrNull()).isEqualTo(OsError.NotFound)
    }

    @Test
    fun the_folder_tile_counts_only_live_documents_directly_in_it() = runTest {
        store.seed(
            folders = listOf(folder("f"), folder("sub", parent = "f")),
            documents = listOf(
                doc("a", folder = "f"),
                doc("b", folder = "f", trashedAt = 3L),
                doc("c", folder = "f", isDraft = true),
                doc("d", folder = "sub"),
            ),
        )

        val top = repository.observeChildren(null).first()

        assertThat(top.single().documentCount).isEqualTo(1)
    }

    @Test
    fun the_folder_and_everything_below_it_is_what_a_folder_filter_covers() = runTest {
        store.seed(
            folders = listOf(folder("a"), folder("b", parent = "a"), folder("c", parent = "b"), folder("x")),
        )

        val covered = repository.folderAndDescendants(id("a")).map { it.value }

        assertThat(covered).containsExactly("a", "b", "c")
        assertThat(repository.folderAndDescendants(id("nope"))).isEmpty()
    }

    @Test
    fun a_colour_label_on_a_folder_is_kept() = runTest {
        val made = repository.create("Colour", parent = null).getOrNull()!!

        repository.setColor(made.id, DocumentColor.SAGE)

        assertThat(repository.folder(made.id)?.color).isEqualTo(DocumentColor.SAGE)
    }
}
