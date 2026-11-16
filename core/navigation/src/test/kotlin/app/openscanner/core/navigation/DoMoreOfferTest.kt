// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.DocumentType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

/** The "Do more" offer (R.6, R.fixB2): the ranking table as the sheet shows it, on the JVM, in the module the offer lives in. */
class DoMoreOfferTest {
    private fun doc(
        kind: DocumentKind = DocumentKind.SCAN,
        docType: DocumentType = DocumentType.UNKNOWN,
        pageCount: Int = 1,
    ) = Document(
        id = DocumentId("doc"),
        kind = kind,
        title = "Sample",
        docType = docType,
        pageCount = pageCount,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    /** An action that is named the way the table names it, so the table's rank applies to it. */
    private class Named(
        override val id: String,
        override val order: Int = 0,
        private val appliesTo: (Document) -> Boolean = { true },
        private val fixedRank: Rank? = null,
        private val reason: Int? = null,
    ) : DocumentAction {
        override val labelRes: Int = 1
        override val icon: ImageVector = OsIcons.Pages
        override fun isAvailable(document: Document): Boolean = appliesTo(document)
        override fun rank(document: Document): Rank = fixedRank ?: super.rank(document)
        override fun destination(document: Document): NavKey = DocumentRoute(documentId = id)
        override fun unavailableReason(document: Document): Int? = reason
    }

    private fun ids(list: List<DocumentTool>) = list.map { it.action.id }

    @Test
    fun `no document offers nothing`() {
        val offer = rankedOfferFor(null, setOf(Named("pdf.compress")))

        assertThat(offer.top).isEmpty()
        assertThat(offer.rest).isEmpty()
        assertThat(offer.advanced).isEmpty()
        assertThat(offer.size).isEqualTo(0)
    }

    @Test
    fun `a receipt shows Read totals and Add to expenses as the tiles, in that order`() {
        val receipt = doc(docType = DocumentType.RECEIPT)
        val actions = setOf(
            Named(DoMoreRanking.ADD_EXPENSE, order = 21),
            Named(DoMoreRanking.READ_RECEIPT, order = 20),
            Named("document.history", order = 80),
            Named(DoMoreRanking.EXPERT_COMPRESS, order = 45),
        )

        val offer = rankedOfferFor(receipt, actions)

        assertThat(ids(offer.top)).containsExactly(DoMoreRanking.READ_RECEIPT, DoMoreRanking.ADD_EXPENSE).inOrder()
        assertThat(ids(offer.rest)).containsExactly("document.history").inOrder()
        assertThat(ids(offer.advanced)).containsExactly(DoMoreRanking.EXPERT_COMPRESS)
        assertThat(offer.size).isEqualTo(4)
    }

    @Test
    fun `the Advanced tools come last, after the rows`() {
        val pdf = doc(kind = DocumentKind.PDF, pageCount = 3)
        val actions = setOf(
            Named(DoMoreRanking.EXPERT_COMPRESS, order = 1),
            Named(DoMoreRanking.FILL_SIGN, order = 15),
            Named(DoMoreRanking.MAKE_FILLABLE, order = 70),
            Named("document.history", order = 80),
        )

        val offer = rankedOfferFor(pdf, actions)

        assertThat(ids(offer.top)).containsExactly(DoMoreRanking.FILL_SIGN, DoMoreRanking.MAKE_FILLABLE).inOrder()
        assertThat(ids(offer.rest)).containsExactly("document.history").inOrder()
        assertThat(ids(offer.advanced)).containsExactly(DoMoreRanking.EXPERT_COMPRESS)
    }

    @Test
    fun `an action that does not apply to the document is not offered at all`() {
        val scan = doc()
        val actions = setOf(Named(DoMoreRanking.FILL_SIGN, appliesTo = { it.kind == DocumentKind.PDF }))

        val offer = rankedOfferFor(scan, actions)

        assertThat(offer.top).isEmpty()
        assertThat(offer.rest).isEmpty()
        assertThat(offer.advanced).isEmpty()
    }

    @Test
    fun `a third top-ranked action is not a tile, and goes to the rows`() {
        val scan = doc()
        val actions = setOf(
            Named("pdf.workbench", order = 10, fixedRank = Rank.TOP),
            Named("pdf.searchable", order = 40, fixedRank = Rank.TOP),
            Named("pdf.merge", order = 20, fixedRank = Rank.TOP),
        )

        val offer = rankedOfferFor(scan, actions)

        assertThat(ids(offer.top)).containsExactly("pdf.workbench", "pdf.merge").inOrder()
        assertThat(ids(offer.rest)).containsExactly("pdf.searchable")
    }

    @Test
    fun `a tool carries the label and icon of its action, for the sheet to draw`() {
        val action = Named("pdf.compress", order = 1)

        val tool = DocumentTool(action, DocumentRoute(documentId = "pdf.compress"))

        assertThat(tool.labelRes).isEqualTo(action.labelRes)
        assertThat(tool.icon).isEqualTo(action.icon)
    }

    @Test
    fun `a tool that does not apply but says why closes the rows with its reason and is not counted`() {
        // CROSS-V2: the person learns why a tool is missing rather than not seeing it at all.
        val offer = rankedOfferFor(
            doc(kind = DocumentKind.PDF),
            setOf(
                Named("pdf.compress"),
                Named("pdf.redact", appliesTo = { false }, reason = 42),
                Named("pdf.hidden", appliesTo = { false }),
            ),
        )

        val explained = offer.rest.last()
        assertThat(explained.action.id).isEqualTo("pdf.redact")
        assertThat(explained.unavailableReason).isEqualTo(42)
        assertThat(ids(offer.top + offer.rest + offer.advanced)).doesNotContain("pdf.hidden")
        assertThat(offer.size).isEqualTo(1)
    }
}
