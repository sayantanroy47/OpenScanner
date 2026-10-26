// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

/** The folder picker's tree (Milestone R, R.fix1): each folder under its parent, every level in name order, the depth it sits at. */
class FolderTreeTest {
    private fun folder(id: String, name: String, parent: String? = null): Folder = Folder(
        id = FolderId(id),
        parentId = parent?.let(::FolderId),
        name = name,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `folders are listed under their parent, each level in name order, with the depth they sit at`() {
        val rows = flattenFolderTree(
            listOf(
                folder("work", "Work"),
                folder("bills", "Bills"),
                folder("taxes", "Taxes", parent = "bills"),
                folder("archive", "archive"),
                folder("zed", "Zed", parent = "work"),
            ),
        )

        assertThat(rows.map { it.folder.name to it.depth }).containsExactly(
            "archive" to 0,
            "Bills" to 0,
            "Taxes" to 1,
            "Work" to 0,
            "Zed" to 1,
        ).inOrder()
    }

    @Test
    fun `no folders make an empty tree`() {
        assertThat(flattenFolderTree(emptyList())).isEmpty()
    }

    @Test
    fun `a folder given twice is listed once, so a damaged list cannot make the walk run for ever`() {
        val rows = flattenFolderTree(listOf(folder("a", "A"), folder("a", "A")))

        assertThat(rows.map { it.folder.id }).containsExactly(FolderId("a"))
    }
}
