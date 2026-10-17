// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import app.openscanner.core.database.ExtractedFieldEntity
import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The values read from a document's text are kept whole, with where they came from, and replaced as a set. */
class ExtractedFieldRepositoryTest {
    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository = ExtractedFieldRepository(store.extractedFields, dispatchers, now = { 42L })

    private fun field(
        kind: MetadataField,
        value: String,
        page: String = "page-1",
        index: Int = 0,
        confidence: Float = 0.9f,
    ) = ExtractedField(
        field = kind,
        value = value,
        confidence = confidence,
        pageId = page,
        pageIndex = index,
        box = PageBox(0.1f, 0.2f, 0.4f, 0.25f),
        literal = value,
    )

    @Test
    fun `a value round-trips with its page, box, literal and confidence`() = runTest {
        val id = Ids.document()
        repository.replace(id, listOf(field(MetadataField.DATE, "2026-03-14", confidence = 0.85f)))
        val read = repository.get(id).single()
        assertThat(read.field).isEqualTo(MetadataField.DATE)
        assertThat(read.value).isEqualTo("2026-03-14")
        assertThat(read.literal).isEqualTo("2026-03-14")
        assertThat(read.pageId).isEqualTo("page-1")
        assertThat(read.pageIndex).isEqualTo(0)
        assertThat(read.box).isEqualTo(PageBox(0.1f, 0.2f, 0.4f, 0.25f))
        assertThat(read.confidence).isEqualTo(0.85f)
    }

    @Test
    fun `replacing the values of a document leaves none of the old ones`() = runTest {
        val id = Ids.document()
        repository.replace(id, listOf(field(MetadataField.DATE, "2026-03-14"), field(MetadataField.ISSUER, "Acme Ltd")))
        repository.replace(id, listOf(field(MetadataField.TITLE, "Lease")))
        assertThat(repository.get(id).map { it.field }).containsExactly(MetadataField.TITLE)
    }

    @Test
    fun `replacing with nothing clears the document's values`() = runTest {
        val id = Ids.document()
        repository.replace(id, listOf(field(MetadataField.DATE, "2026-03-14")))
        repository.replace(id, emptyList())
        assertThat(repository.get(id)).isEmpty()
    }

    @Test
    fun `one document's values do not touch another's`() = runTest {
        val a = Ids.document()
        val b = Ids.document()
        repository.replace(a, listOf(field(MetadataField.ISSUER, "Acme Ltd")))
        repository.replace(b, listOf(field(MetadataField.ISSUER, "Globex")))
        repository.replace(a, emptyList())
        assertThat(repository.get(b).single().value).isEqualTo("Globex")
    }

    @Test
    fun `a row for a field this build does not know is no value, not a crash`() = runTest {
        val id = Ids.document()
        store.extractedFields.insertAll(
            listOf(
                ExtractedFieldEntity(
                    documentId = id.value, pageId = "page-1", field = "FUTURE_FIELD", value = "x", literal = "x",
                    pageIndex = 0, boxLeft = 0f, boxTop = 0f, boxRight = 1f, boxBottom = 1f, confidence = 1f, extractedAt = 0L,
                ),
            ),
        )
        repository.replace(id, listOf(field(MetadataField.DATE, "2026-03-14")))
        assertThat(repository.get(id).map { it.field }).containsExactly(MetadataField.DATE)
    }

    @Test
    fun `observe emits the values as they are replaced`() = runTest {
        val id = Ids.document()
        assertThat(repository.observe(id).first()).isEmpty()
        repository.replace(id, listOf(field(MetadataField.TITLE, "Lease")))
        assertThat(repository.observe(id).first().map { it.value }).containsExactly("Lease")
    }
}
