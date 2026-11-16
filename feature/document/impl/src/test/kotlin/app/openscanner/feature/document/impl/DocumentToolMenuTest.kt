// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.DocumentRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

class DocumentToolMenuTest {
    private val scan = Document(
        id = DocumentId("scan"),
        kind = DocumentKind.SCAN,
        title = "Receipt",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private class Action(
        override val id: String,
        override val order: Int,
        private val appliesTo: DocumentKind,
    ) : DocumentAction {
        override val labelRes: Int = 1
        override val icon: ImageVector = OsIcons.Pages
        override fun isAvailable(document: Document): Boolean = document.kind == appliesTo
        override fun destination(document: Document): NavKey = DocumentRoute(documentId = "$id/${document.id.value}")
    }

    @Test
    fun `an action that does not apply to a scan document is not offered for one`() {
        val tools = DocumentToolMenu.offerFor(
            scan,
            setOf(Action("pdf-only", order = 1, appliesTo = DocumentKind.PDF)),
        )

        assertThat(tools).isEmpty()
    }

    @Test
    fun `an action that applies is offered in order, opening its screen for the document`() {
        val tools = DocumentToolMenu.offerFor(
            scan,
            setOf(
                Action("late", order = 9, appliesTo = DocumentKind.SCAN),
                Action("early", order = 2, appliesTo = DocumentKind.SCAN),
            ),
        )

        assertThat(tools.map { it.action.id }).containsExactly("early", "late").inOrder()
        assertThat(tools.first().destination).isEqualTo(DocumentRoute(documentId = "early/scan"))
    }

    @Test
    fun `an unknown document offers nothing`() {
        assertThat(DocumentToolMenu.offerFor(null, setOf(Action("any", 1, DocumentKind.SCAN)))).isEmpty()
    }

    @Test
    fun `no actions contributed offers nothing`() {
        assertThat(DocumentToolMenu.offerFor(scan, emptySet())).isEmpty()
    }

    @Test
    fun `an unknown document offers nothing through the ranked offer either`() {
        val offer = DocumentToolMenu.rankedOfferFor(null, setOf(Action("pdf.compress", order = 1, appliesTo = DocumentKind.SCAN)))

        assertThat(offer.size).isEqualTo(0)
        assertThat(DocumentToolMenu.offerFor(null, setOf(Action("pdf.compress", order = 1, appliesTo = DocumentKind.SCAN)))).isEmpty()
    }

    @Test
    fun `the ranked offer delegates to the ranking in core navigation`() {
        val actions = setOf(Action("pdf.compress", order = 1, appliesTo = DocumentKind.SCAN))

        val offer = DocumentToolMenu.rankedOfferFor(scan, actions)

        assertThat(offer).isEqualTo(app.openscanner.core.navigation.rankedOfferFor(scan, actions))
        assertThat(offer.rest.map { it.action.id }).containsExactly("pdf.compress")
    }
}
