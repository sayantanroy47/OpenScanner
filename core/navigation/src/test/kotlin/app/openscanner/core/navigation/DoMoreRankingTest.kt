// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode
import com.google.common.truth.Truth.assertThat
import androidx.compose.ui.unit.dp
import kotlin.time.Instant
import org.junit.Test

/** The "Do more" ranking table (R.6, T2): which tools lead for which kind of document, read on the JVM. */
class DoMoreRankingTest {
    private fun doc(
        kind: DocumentKind = DocumentKind.SCAN,
        docType: DocumentType = DocumentType.UNKNOWN,
        sourceMode: SourceMode = SourceMode.DOCUMENT,
        pageCount: Int = 1,
        sizeBytes: Long = 1024,
    ) = Document(
        id = DocumentId("d"),
        kind = kind,
        title = "Sample",
        docType = docType,
        sourceMode = sourceMode,
        pageCount = pageCount,
        sizeBytes = sizeBytes,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `a receipt leads with Read totals and Add to expenses`() {
        val receipt = doc(docType = DocumentType.RECEIPT)

        assertThat(DoMoreRanking.shapeOf(receipt)).isEqualTo(DoMoreRanking.Shape.RECEIPT)
        assertThat(DoMoreRanking.topIds(DoMoreRanking.Shape.RECEIPT)).containsExactly(DoMoreRanking.READ_RECEIPT, DoMoreRanking.ADD_EXPENSE)
            .inOrder()
        assertThat(DoMoreRanking.rankOf(DoMoreRanking.READ_RECEIPT, receipt)).isEqualTo(Rank.TOP)
        assertThat(DoMoreRanking.rankOf(DoMoreRanking.ADD_EXPENSE, receipt)).isEqualTo(Rank.TOP)
    }

    @Test
    fun `a receipt recognised by its source mode is a receipt too`() {
        assertThat(DoMoreRanking.shapeOf(doc(sourceMode = SourceMode.RECEIPT))).isEqualTo(DoMoreRanking.Shape.RECEIPT)
    }

    @Test
    fun `an evidence scan leads with Check evidence`() {
        val evidence = doc(sourceMode = SourceMode.EVIDENCE)

        assertThat(DoMoreRanking.shapeOf(evidence)).isEqualTo(DoMoreRanking.Shape.EVIDENCE)
        assertThat(DoMoreRanking.rankOf(DoMoreRanking.CHECK_EVIDENCE, evidence)).isEqualTo(Rank.TOP)
    }

    @Test
    fun `an ID card or passport leads with Add to IDs and cards and Password and permissions`() {
        val passport = doc(kind = DocumentKind.PDF, docType = DocumentType.PASSPORT)

        assertThat(DoMoreRanking.shapeOf(passport)).isEqualTo(DoMoreRanking.Shape.IDENTITY)
        assertThat(DoMoreRanking.topIds(DoMoreRanking.Shape.IDENTITY)).containsExactly(DoMoreRanking.ADD_CARD, DoMoreRanking.PROTECT)
            .inOrder()
        assertThat(DoMoreRanking.rankOf(DoMoreRanking.PROTECT, passport)).isEqualTo(Rank.TOP)
    }

    @Test
    fun `a long document, by pages or by size, leads with Make smaller and Split PDF`() {
        val byPages = doc(kind = DocumentKind.PDF, pageCount = 20)
        val bySize = doc(kind = DocumentKind.PDF, pageCount = 2, sizeBytes = 10L * 1024 * 1024)

        for (long in listOf(byPages, bySize)) {
            assertThat(DoMoreRanking.shapeOf(long)).isEqualTo(DoMoreRanking.Shape.LONG)
            assertThat(DoMoreRanking.rankOf(DoMoreRanking.COMPRESS, long)).isEqualTo(Rank.TOP)
            assertThat(DoMoreRanking.rankOf(DoMoreRanking.SPLIT, long)).isEqualTo(Rank.TOP)
        }
    }

    @Test
    fun `a document just under the long limits is not long`() {
        val short = doc(kind = DocumentKind.PDF, pageCount = 19, sizeBytes = 10L * 1024 * 1024 - 1)

        assertThat(DoMoreRanking.isLong(short)).isFalse()
        assertThat(DoMoreRanking.shapeOf(short)).isEqualTo(DoMoreRanking.Shape.PDF)
    }

    @Test
    fun `a short PDF leads with Fill and sign and Make fillable`() {
        val pdf = doc(kind = DocumentKind.PDF, pageCount = 3)

        assertThat(DoMoreRanking.shapeOf(pdf)).isEqualTo(DoMoreRanking.Shape.PDF)
        assertThat(DoMoreRanking.topIds(DoMoreRanking.Shape.PDF)).containsExactly(DoMoreRanking.FILL_SIGN, DoMoreRanking.MAKE_FILLABLE)
            .inOrder()
        assertThat(DoMoreRanking.rankOf(DoMoreRanking.FILL_SIGN, pdf)).isEqualTo(Rank.TOP)
        assertThat(DoMoreRanking.rankOf(DoMoreRanking.COMPRESS, pdf)).isEqualTo(Rank.NORMAL)
    }

    @Test
    fun `any other scan leads with Make searchable and Page workbench`() {
        val scan = doc()

        assertThat(DoMoreRanking.shapeOf(scan)).isEqualTo(DoMoreRanking.Shape.SCAN)
        assertThat(DoMoreRanking.topIds(DoMoreRanking.Shape.SCAN)).containsExactly(DoMoreRanking.MAKE_SEARCHABLE, DoMoreRanking.WORKBENCH)
            .inOrder()
        assertThat(DoMoreRanking.rankOf(DoMoreRanking.WORKBENCH, scan)).isEqualTo(Rank.TOP)
    }

    @Test
    fun `expert compression, bookmarks and page labels always sit under Advanced`() {
        val shapes = listOf(
            doc(docType = DocumentType.RECEIPT),
            doc(kind = DocumentKind.PDF, pageCount = 30),
            doc(),
        )

        for (document in shapes) {
            assertThat(DoMoreRanking.rankOf(DoMoreRanking.EXPERT_COMPRESS, document)).isEqualTo(Rank.ADVANCED)
            assertThat(DoMoreRanking.rankOf(DoMoreRanking.BOOKMARKS, document)).isEqualTo(Rank.ADVANCED)
            assertThat(DoMoreRanking.rankOf(DoMoreRanking.PAGE_LABELS, document)).isEqualTo(Rank.ADVANCED)
        }
    }

    @Test
    fun `an action the table does not name is an ordinary row`() {
        assertThat(DoMoreRanking.rankOf("document.history", doc())).isEqualTo(Rank.NORMAL)
    }

    @Test
    fun `the default rank of an action is NONE when it does not apply, and the table otherwise`() {
        val action = object : DocumentAction {
            override val id: String = DoMoreRanking.READ_RECEIPT
            override val labelRes: Int = 1
            override val icon: androidx.compose.ui.graphics.vector.ImageVector =
                androidx.compose.ui.graphics.vector.ImageVector.Builder("test", 1.dp, 1.dp, 1f, 1f).build()
            override fun isAvailable(document: Document): Boolean = document.docType == DocumentType.RECEIPT
            override fun destination(document: Document): androidx.navigation3.runtime.NavKey = ToolsRoute
        }

        assertThat(action.rank(doc(docType = DocumentType.RECEIPT))).isEqualTo(Rank.TOP)
        assertThat(action.rank(doc())).isEqualTo(Rank.NONE)
    }
}
