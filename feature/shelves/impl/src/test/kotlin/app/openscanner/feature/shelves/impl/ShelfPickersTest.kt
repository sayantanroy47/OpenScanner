// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

/** The document pickers' search and order (A9c-019), and the accent-blind matching behind them. */
class ShelfPickersTest {
    private val day = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    private fun document(id: String, title: String, changed: Long) = Document(
        id = DocumentId(id),
        title = title,
        createdAt = day,
        updatedAt = Instant.fromEpochMilliseconds(changed),
    )

    private val library = listOf(
        document("old", "Electricity bill", changed = 1_000L),
        document("new", "Gas bill", changed = 3_000L),
        document("mid", "Café receipt", changed = 2_000L),
    )

    @Test
    fun `a blank query offers every document, most recently changed first`() {
        assertThat(pickerDocuments(library, "").map { it.id.value }).containsExactly("new", "mid", "old").inOrder()
        assertThat(pickerDocuments(library, "   ").map { it.id.value }).containsExactly("new", "mid", "old").inOrder()
    }

    @Test
    fun `a query keeps the documents whose title holds it, ignoring case`() {
        assertThat(pickerDocuments(library, "BILL").map { it.id.value }).containsExactly("new", "old").inOrder()
    }

    @Test
    fun `accents do not matter, so a query without them finds an accented title`() {
        assertThat(pickerDocuments(library, "cafe").map { it.id.value }).containsExactly("mid")
        assertThat(pickerDocuments(library, "CAFÉ").map { it.id.value }).containsExactly("mid")
    }

    @Test
    fun `every word of a query has to appear in the title`() {
        assertThat(pickerDocuments(library, "gas receipt")).isEmpty()
        assertThat(pickerDocuments(library, "gas bill").map { it.id.value }).containsExactly("new")
    }

    @Test
    fun `a query that matches nothing offers nothing`() {
        assertThat(pickerDocuments(library, "passport")).isEmpty()
    }
}
