// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.time.Instant

/**
 * The Tools hub's ViewModel: what it opens, what it records, and how a document tool asks for its document.
 *
 * Main is an unconfined test dispatcher, so the ViewModel's launches finish before the assertion reads the state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ToolsViewModelTest {
    private val main = UnconfinedTestDispatcher()

    @Before
    fun installMain() {
        Dispatchers.setMain(main)
    }

    @After
    fun restoreMain() {
        Dispatchers.resetMain()
    }

    /** A route the tests can recognise. */
    private data class TestRoute(val name: String) : NavKey

    private class FakeTool(
        override val id: String,
        override val group: ToolGroup,
        override val order: Int = 0,
        override val recommended: Boolean = false,
        override val needsDocument: Boolean = false,
        private val routeName: String? = id,
    ) : ToolDescriptor {
        override val titleRes: Int = 1
        override val subtitleRes: Int = 2
        override val icon: ImageVector = OsIcons.Search

        override fun routeFor(documentId: String?): NavKey? {
            val name = routeName ?: return null
            return if (needsDocument) {
                documentId?.let { TestRoute("$name:$it") }
            } else {
                TestRoute(name)
            }
        }
    }

    /** Remembers what was recorded, and answers observe() from the same list. */
    private class FakeRecent(initial: List<String> = emptyList()) : RecentTools {
        private val ids = MutableStateFlow(initial)
        val recorded = mutableListOf<String>()

        override fun observe(): Flow<List<String>> = ids

        override suspend fun record(toolId: String) {
            recorded += toolId
            ids.value = listOf(toolId) + ids.value.filterNot { it == toolId }
        }
    }

    private class FakeDocuments(private val documents: List<Document>) : ToolDocuments {
        var asked = 0
            private set

        override suspend fun live(): List<Document> {
            asked++
            return documents
        }
    }

    private fun document(id: String, title: String) = Document(
        id = DocumentId(id),
        title = title,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private fun viewModel(
        tools: Set<ToolDescriptor>,
        recent: FakeRecent = FakeRecent(),
        documents: FakeDocuments = FakeDocuments(emptyList()),
    ) = ToolsViewModel(tools, recent, documents)

    @Test
    fun `the hub starts with every group, the recommended tools and no query`() {
        val vm = viewModel(
            setOf(
                FakeTool("scan.a", ToolGroup.SCAN, recommended = true),
                FakeTool("convert.b", ToolGroup.CONVERT),
            ),
        )

        val state = vm.uiState.value
        assertThat(state.sections.map { it.group }).containsExactly(ToolGroup.SCAN, ToolGroup.CONVERT).inOrder()
        assertThat(state.recommended.map { it.id }).containsExactly("scan.a")
        assertThat(state.query).isEmpty()
        assertThat(state.route).isNull()
    }

    @Test
    fun `opening a tool asks for its route and records the use`() {
        val recent = FakeRecent()
        val tool = FakeTool("scan.a", ToolGroup.SCAN)
        val vm = viewModel(setOf(tool), recent)

        vm.onAction(ToolsAction.Open(tool))

        assertThat(vm.uiState.value.route).isEqualTo(TestRoute("scan.a"))
        assertThat(recent.recorded).containsExactly("scan.a")
    }

    @Test
    fun `consuming the route clears it`() {
        val tool = FakeTool("scan.a", ToolGroup.SCAN)
        val vm = viewModel(setOf(tool))
        vm.onAction(ToolsAction.Open(tool))

        vm.onAction(ToolsAction.RouteConsumed)

        assertThat(vm.uiState.value.route).isNull()
    }

    @Test
    fun `a document tool asks for a document first, from the library's documents`() {
        val documents = FakeDocuments(listOf(document("d1", "Receipt")))
        val tool = FakeTool("convert.export", ToolGroup.CONVERT, needsDocument = true)
        val vm = viewModel(setOf(tool), documents = documents)

        vm.onAction(ToolsAction.Open(tool))

        val state = vm.uiState.value
        assertThat(state.choosing).isEqualTo(tool)
        assertThat(state.documents.map { it.title }).containsExactly("Receipt")
        assertThat(state.route).isNull()
        assertThat(documents.asked).isEqualTo(1)
    }

    @Test
    fun `choosing a document opens the tool on that document and records the use`() {
        val recent = FakeRecent()
        val tool = FakeTool("convert.export", ToolGroup.CONVERT, needsDocument = true)
        val vm = viewModel(setOf(tool), recent, FakeDocuments(listOf(document("d7", "Letter"))))
        vm.onAction(ToolsAction.Open(tool))

        vm.onAction(ToolsAction.ChooseDocument(document("d7", "Letter")))

        assertThat(vm.uiState.value.route).isEqualTo(TestRoute("convert.export:d7"))
        assertThat(vm.uiState.value.choosing).isNull()
        assertThat(vm.uiState.value.documents).isEmpty()
        assertThat(recent.recorded).containsExactly("convert.export")
    }

    @Test
    fun `dismissing the document choice opens nothing and records nothing`() {
        val recent = FakeRecent()
        val tool = FakeTool("secure.verify", ToolGroup.SECURE, needsDocument = true)
        val vm = viewModel(setOf(tool), recent, FakeDocuments(listOf(document("d1", "A"))))
        vm.onAction(ToolsAction.Open(tool))

        vm.onAction(ToolsAction.DismissChooser)

        assertThat(vm.uiState.value.choosing).isNull()
        assertThat(vm.uiState.value.route).isNull()
        assertThat(recent.recorded).isEmpty()
    }

    @Test
    fun `a tool with no route for the request opens nothing and records nothing`() {
        val recent = FakeRecent()
        val tool = FakeTool("scan.broken", ToolGroup.SCAN, routeName = null)
        val vm = viewModel(setOf(tool), recent)

        vm.onAction(ToolsAction.Open(tool))

        assertThat(vm.uiState.value.route).isNull()
        assertThat(recent.recorded).isEmpty()
    }

    @Test
    fun `the query is kept in the state as it is typed`() {
        val vm = viewModel(setOf(FakeTool("scan.a", ToolGroup.SCAN)))

        vm.onAction(ToolsAction.Query("scan"))

        assertThat(vm.uiState.value.query).isEqualTo("scan")
    }

    @Test
    fun `the recent row follows the store, and drops a tool that no longer exists`() {
        val recent = FakeRecent(initial = listOf("gone.x", "convert.b"))
        val vm = viewModel(setOf(FakeTool("convert.b", ToolGroup.CONVERT)), recent)

        assertThat(vm.uiState.value.recent.map { it.id }).containsExactly("convert.b")
    }

    @Test
    fun `opening a tool moves it to the front of the recent row`() {
        val recent = FakeRecent(initial = listOf("convert.b"))
        val scan = FakeTool("scan.a", ToolGroup.SCAN)
        val convert = FakeTool("convert.b", ToolGroup.CONVERT)
        val vm = viewModel(setOf(scan, convert), recent)

        vm.onAction(ToolsAction.Open(scan))

        assertThat(vm.uiState.value.recent.map { it.id }).containsExactly("scan.a", "convert.b").inOrder()
    }

    @Test
    fun `an empty hub is valid, with no sections, no recommended tools and no recent row`() {
        val vm = viewModel(emptySet())

        assertThat(vm.uiState.value.sections).isEmpty()
        assertThat(vm.uiState.value.recommended).isEmpty()
        assertThat(vm.uiState.value.recent).isEmpty()
    }
}
