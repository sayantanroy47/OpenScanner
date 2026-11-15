// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import app.openscanner.core.domain.stack.Duplex
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.file.Files

/** A draft's kept view: what is written comes back the same, and a file that is damaged gives what it can (R01a-013). */
class DraftViewStoreTest {
    private val documentId = DocumentId("draft-1")

    private fun store() = DraftViewStore(Files.createTempDirectory("draft-views-test").toFile())

    private val backs = DraftView(
        duplexPhase = DuplexPhase.BACKS,
        backOrder = Duplex.BackOrder.SAME,
        frontPageIds = listOf(PageId("f1"), PageId("f2")),
        bookStartPage = 34,
        multiDocument = true,
    )

    @Test
    fun a_saved_view_loads_back_the_same() {
        val store = store()

        store.save(documentId, backs)

        assertThat(store.load(documentId)).isEqualTo(backs)
    }

    @Test
    fun a_second_save_replaces_the_first_and_leaves_no_temporary_file() {
        val directory = Files.createTempDirectory("draft-views-test").toFile()
        val store = DraftViewStore(directory)

        store.save(documentId, backs)
        store.save(documentId, backs.copy(duplexPhase = DuplexPhase.FRONTS, frontPageIds = emptyList()))

        assertThat(store.load(documentId)!!.duplexPhase).isEqualTo(DuplexPhase.FRONTS)
        assertThat(directory.list()!!.toList()).containsExactly("draft-1.draft")
    }

    @Test
    fun a_removed_view_is_gone_and_a_view_never_saved_is_absent() {
        val store = store()
        assertThat(store.load(documentId)).isNull()

        store.save(documentId, backs)
        store.remove(documentId)

        assertThat(store.load(documentId)).isNull()
    }

    @Test
    fun the_default_view_is_recognised_as_default() {
        assertThat(DraftView.DEFAULT.isDefault).isTrue()
        assertThat(backs.isDefault).isFalse()
        assertThat(DraftViewStore.decode(DraftViewStore.encode(DraftView.DEFAULT))).isEqualTo(DraftView.DEFAULT)
    }

    @Test
    fun a_file_with_unknown_or_broken_lines_gives_what_it_can_and_defaults_the_rest() {
        val text = """
            duplex=NOT_A_PHASE
            back=SAME
            book=99999
            multi=maybe
            something_new=1
            not a pair
            front=f9
        """.trimIndent()

        val view = DraftViewStore.decode(text)

        assertThat(view.duplexPhase).isEqualTo(DuplexPhase.OFF)
        assertThat(view.backOrder).isEqualTo(Duplex.BackOrder.SAME)
        assertThat(view.bookStartPage).isEqualTo(1)
        assertThat(view.multiDocument).isFalse()
        assertThat(view.frontPageIds).containsExactly(PageId("f9"))
    }
}
