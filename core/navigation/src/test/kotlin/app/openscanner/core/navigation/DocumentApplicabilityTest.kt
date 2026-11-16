// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.ProcessingState
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

/** The rules the "Do more" tools share for when they apply (Milestone R, R.6): Make searchable and Remove password. */
class DocumentApplicabilityTest {
    private fun doc(
        kind: DocumentKind = DocumentKind.SCAN,
        processingState: ProcessingState = ProcessingState.IDLE,
        firstLine: String? = null,
    ) = Document(
        id = DocumentId("d"),
        kind = kind,
        title = "Sample",
        processingState = processingState,
        firstLine = firstLine,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `a scan whose text was read already has searchable text, so Make searchable does not apply`() {
        val read = doc(processingState = ProcessingState.DONE, firstLine = "Invoice 4411")

        assertThat(DocumentApplicability.hasSearchableText(read)).isTrue()
        assertThat(DocumentApplicability.canMakeSearchable(read)).isFalse()
    }

    @Test
    fun `a finished read with no first line still counts as read, so the offer stays away`() {
        assertThat(DocumentApplicability.canMakeSearchable(doc(processingState = ProcessingState.DONE))).isFalse()
    }

    @Test
    fun `a first line alone means there is searchable text`() {
        assertThat(DocumentApplicability.canMakeSearchable(doc(firstLine = "Hello"))).isFalse()
    }

    @Test
    fun `a document with no text yet can be made searchable`() {
        assertThat(DocumentApplicability.canMakeSearchable(doc(processingState = ProcessingState.IDLE))).isTrue()
    }

    @Test
    fun `a failed read can be made searchable again`() {
        assertThat(DocumentApplicability.canMakeSearchable(doc(processingState = ProcessingState.FAILED))).isTrue()
    }

    @Test
    fun `a read that is still running is not offered as Make searchable`() {
        assertThat(DocumentApplicability.canMakeSearchable(doc(processingState = ProcessingState.QUEUED))).isFalse()
        assertThat(DocumentApplicability.canMakeSearchable(doc(processingState = ProcessingState.PROCESSING))).isFalse()
    }

    @Test
    fun `Remove password applies to an imported PDF only`() {
        assertThat(DocumentApplicability.canRemovePassword(doc(kind = DocumentKind.PDF))).isTrue()
        assertThat(DocumentApplicability.canRemovePassword(doc(kind = DocumentKind.SCAN))).isFalse()
    }
}
