// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.data.pdf.PdfReadingState
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfReadingPosition
import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.DoMoreOffer
import app.openscanner.core.navigation.DoMoreRanking
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.DocumentRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import kotlin.time.Instant

class ViewerToolMenuTest {
    private val pdf = Document(
        id = DocumentId("pdf"),
        kind = DocumentKind.PDF,
        title = "Contract",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    /** An action that applies to PDF documents and opens a route named after it. */
    private class PdfOnlyAction(
        override val id: String,
        override val order: Int,
        private val available: Boolean = true,
    ) : DocumentAction {
        override val labelRes: Int = 1
        override val icon: ImageVector = OsIcons.Pages
        override fun isAvailable(document: Document): Boolean = available && document.kind == DocumentKind.PDF
        override fun destination(document: Document): NavKey = DocumentRoute(documentId = "for-$id")
    }

    private class FakeLibrary(private val documents: List<Document>) : ViewerLibrary {
        override suspend fun title(id: DocumentId): String? = documents.firstOrNull { it.id == id }?.title

        override suspend fun document(id: DocumentId): Document? = documents.firstOrNull { it.id == id }

        override suspend fun pdfFile(id: DocumentId): File? = null

        override suspend fun snapshotBeforeChange(id: DocumentId, tool: String): Boolean = true

        override suspend fun snapshotPdf(id: DocumentId, reason: String): Boolean = true

        override suspend fun editCopy(id: DocumentId): File? = null

        override suspend fun replacePdf(id: DocumentId, edited: File, pageCount: Int): Boolean = true

        override suspend fun discardEditCopy(copy: File) = Unit

        override suspend fun trimMargins(id: DocumentId): Boolean = false

        override suspend fun setTrimMargins(id: DocumentId, trim: Boolean) = Unit

        override fun fileChanges(id: DocumentId): Flow<Unit> = emptyFlow()

        override suspend fun viewMode(id: DocumentId): app.openscanner.core.model.PdfViewMode =
            app.openscanner.core.model.PdfViewMode.CONTINUOUS

        override suspend fun setViewMode(id: DocumentId, mode: app.openscanner.core.model.PdfViewMode) = Unit

        override suspend fun reading(id: DocumentId): PdfReadingState = PdfReadingState.DEFAULT

        override suspend fun setTheme(id: DocumentId, theme: PdfReadingTheme) = Unit

        override suspend fun setKeepAwake(id: DocumentId, keepAwake: Boolean) = Unit

        override suspend fun savePosition(id: DocumentId, position: PdfReadingPosition) = Unit

        override suspend fun rememberedPassword(key: String): String? = null

        override suspend fun rememberPassword(key: String, password: String) = Unit

        override suspend fun forgetPassword(key: String) = Unit

        override suspend fun annotationStyles(): RecentStyles = RecentStyles()

        override suspend fun saveAnnotationStyles(styles: RecentStyles) = Unit
    }

    @Test
    fun `only the tools that apply to the document are offered, in their order`() = runTest {
        val menu = ViewerToolMenu(
            library = FakeLibrary(listOf(pdf)),
            actions = setOf(
                PdfOnlyAction("late", order = 30),
                PdfOnlyAction("early", order = 10),
                PdfOnlyAction("hidden", order = 20, available = false),
            ),
        )

        val tools = menu.toolsFor(DocumentId("pdf"))

        assertThat(tools.map { it.action.id }).containsExactly("early", "late").inOrder()
    }

    @Test
    fun `each tool opens the screen it gives for this document`() = runTest {
        val menu = ViewerToolMenu(FakeLibrary(listOf(pdf)), setOf(PdfOnlyAction("split", order = 1)))

        val tool = menu.toolsFor(DocumentId("pdf")).single()

        assertThat(tool.destination).isEqualTo(DocumentRoute(documentId = "for-split"))
    }

    @Test
    fun `an unknown document offers nothing`() = runTest {
        val menu = ViewerToolMenu(FakeLibrary(listOf(pdf)), setOf(PdfOnlyAction("split", order = 1)))

        assertThat(menu.toolsFor(DocumentId("missing"))).isEmpty()
    }

    @Test
    fun `a document no tool applies to offers no tools, so the overflow is not shown`() = runTest {
        val scan = pdf.copy(kind = DocumentKind.SCAN)
        val menu = ViewerToolMenu(FakeLibrary(listOf(scan)), setOf(PdfOnlyAction("split", order = 1)))

        assertThat(menu.toolsFor(DocumentId("pdf"))).isEmpty()
    }

    @Test
    fun `with no tools contributed, the menu is empty rather than an error`() = runTest {
        val menu = ViewerToolMenu(FakeLibrary(listOf(pdf)), emptySet())

        assertThat(menu.toolsFor(DocumentId("pdf"))).isEmpty()
    }

    @Test
    fun `the Do more offer ranks a PDF's tools as the document screen's sheet does`() = runTest {
        val menu = ViewerToolMenu(
            library = FakeLibrary(listOf(pdf)),
            actions = setOf(
                PdfOnlyAction(DoMoreRanking.EXPERT_COMPRESS, order = 1),
                PdfOnlyAction(DoMoreRanking.FILL_SIGN, order = 15),
                PdfOnlyAction(DoMoreRanking.MAKE_FILLABLE, order = 70),
                PdfOnlyAction("document.history", order = 80),
            ),
        )

        val offer = menu.doMoreFor(DocumentId("pdf"))

        assertThat(offer.top.map { it.action.id }).containsExactly(DoMoreRanking.FILL_SIGN, DoMoreRanking.MAKE_FILLABLE).inOrder()
        assertThat(offer.rest.map { it.action.id }).containsExactly("document.history")
        assertThat(offer.advanced.map { it.action.id }).containsExactly(DoMoreRanking.EXPERT_COMPRESS)
        assertThat(offer.top.first().destination).isEqualTo(DocumentRoute(documentId = "for-${DoMoreRanking.FILL_SIGN}"))
    }

    @Test
    fun `the Do more offer of an unknown or untooled document is empty, so the button is not shown`() = runTest {
        val menu = ViewerToolMenu(FakeLibrary(listOf(pdf)), setOf(PdfOnlyAction("split", order = 1)))

        assertThat(menu.doMoreFor(DocumentId("missing")).size).isEqualTo(0)
        assertThat(menu.doMoreFor(DocumentId("missing"))).isEqualTo(DoMoreOffer.EMPTY)
        assertThat(menu.doMoreFor(DocumentId("pdf")).size).isEqualTo(1)
    }
}
