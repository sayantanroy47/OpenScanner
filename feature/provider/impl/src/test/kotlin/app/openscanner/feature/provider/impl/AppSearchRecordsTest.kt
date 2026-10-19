// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.provider.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ProcessingState
import com.google.common.truth.Truth.assertThat
import kotlin.time.Instant
import org.junit.Test

class AppSearchRecordsTest {
    private val created = Instant.fromEpochMilliseconds(5_000L)
    private val updated = Instant.fromEpochMilliseconds(6_000L)

    private fun document(
        trashed: Boolean = false,
        sensitive: Boolean = false,
        state: ProcessingState = ProcessingState.DONE,
        title: String = "Gas bill",
    ) = Document(
        id = DocumentId("d7"),
        title = title,
        docType = DocumentType.RECEIPT,
        pageCount = 2,
        processingState = state,
        createdAt = created,
        updatedAt = updated,
        trashedAt = if (trashed) updated else null,
        sensitive = sensitive,
    )

    @Test
    fun a_live_document_maps_to_a_record_with_its_id_title_creation_and_type() {
        val record = AppSearchRecords.of(document(), text = "meter reading 1234")
        assertThat(record).isNotNull()
        assertThat(record!!.id).isEqualTo("d7")
        assertThat(record.title).isEqualTo("Gas bill")
        assertThat(record.createdMillis).isEqualTo(5_000L)
        assertThat(record.docType).isEqualTo("receipt")
        assertThat(record.text).isEqualTo("meter reading 1234")
    }

    @Test
    fun a_trashed_or_sensitive_document_is_never_written() {
        assertThat(AppSearchRecords.of(document(trashed = true), text = "x")).isNull()
        assertThat(AppSearchRecords.of(document(sensitive = true), text = "x")).isNull()
        assertThat(AppSearchRecords.isIndexable(document(trashed = true))).isFalse()
        assertThat(AppSearchRecords.isIndexable(document(sensitive = true))).isFalse()
        assertThat(AppSearchRecords.isIndexable(document())).isTrue()
    }

    @Test
    fun the_text_kept_is_the_first_500_characters() {
        val long = "w".repeat(AppSearchRecords.TEXT_CHARS + 200)
        val record = AppSearchRecords.of(document(), text = long)
        assertThat(record!!.text.length).isEqualTo(AppSearchRecords.TEXT_CHARS)
    }

    @Test
    fun a_fingerprint_moves_when_the_title_the_pages_or_the_processing_state_change() {
        val base = AppSearchRecords.fingerprint(document())
        assertThat(AppSearchRecords.fingerprint(document())).isEqualTo(base)
        assertThat(AppSearchRecords.fingerprint(document(title = "Water bill"))).isNotEqualTo(base)
        assertThat(AppSearchRecords.fingerprint(document(state = ProcessingState.PROCESSING))).isNotEqualTo(base)
        val morePages = document().copy(pageCount = 3)
        assertThat(AppSearchRecords.fingerprint(morePages)).isNotEqualTo(base)
    }

    @Test
    fun the_leading_text_joins_pages_in_order_and_skips_blank_pages() {
        val text = AppSearchRecords.leadingText(listOf("first", "", "second"))
        assertThat(text).isEqualTo("first\nsecond")
    }

    @Test
    fun the_leading_text_is_cut_at_the_limit_and_reports_when_it_is_full() {
        val text = AppSearchRecords.leadingText(listOf("a".repeat(400), "b".repeat(400)))
        assertThat(text.length).isEqualTo(AppSearchRecords.TEXT_CHARS)
        assertThat(AppSearchRecords.isFull(text)).isTrue()
        assertThat(AppSearchRecords.isFull("short")).isFalse()
    }
}
