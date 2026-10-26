// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The Tools lists' rules: grouping, order, folding, the jobs, the advanced tools, the recent row and the search match (R.6). */
class ToolsCatalogTest {
    /** A tool with only what the rules read: its group, its order and its flags. */
    private class FakeTool(
        override val id: String,
        override val group: ToolGroup,
        override val order: Int = 0,
        override val folded: Boolean = false,
        override val advancedOf: String? = null,
        override val titleRes: Int = 1,
        override val subtitleRes: Int = 2,
    ) : ToolDescriptor {
        override val icon: ImageVector = OsIcons.Search

        override fun routeFor(documentId: String?): NavKey? = null
    }

    @Test
    fun `groups come out in ToolGroup order, not in the order the tools arrived`() {
        val tools = listOf(
            FakeTool("protect.a", ToolGroup.PROTECT),
            FakeTool("scan.a", ToolGroup.SCAN),
            FakeTool("share.a", ToolGroup.SHARE),
        )

        val sections = ToolsCatalog.sectionsOf(tools)

        assertThat(sections.map { it.group }).containsExactly(ToolGroup.SCAN, ToolGroup.SHARE, ToolGroup.PROTECT).inOrder()
    }

    @Test
    fun `a group with no tools is not shown`() {
        val sections = ToolsCatalog.sectionsOf(listOf(FakeTool("scan.a", ToolGroup.SCAN)))

        assertThat(sections.map { it.group }).containsExactly(ToolGroup.SCAN)
        assertThat(sections.map { it.group }).doesNotContain(ToolGroup.RECORDS)
    }

    @Test
    fun `tools inside a group are ordered by their order, then by id`() {
        val tools = listOf(
            FakeTool("scan.c", ToolGroup.SCAN, order = 5),
            FakeTool("scan.b", ToolGroup.SCAN, order = 1),
            FakeTool("scan.a", ToolGroup.SCAN, order = 1),
        )

        val section = ToolsCatalog.sectionsOf(tools).single()

        assertThat(section.tools.map { it.id }).containsExactly("scan.a", "scan.b", "scan.c").inOrder()
    }

    @Test
    fun `a group shows six tools and folds the rest behind its more line`() {
        val tools = (1..8).map { FakeTool("pages.$it", ToolGroup.PAGES, order = it) }

        val section = ToolsCatalog.sectionsOf(tools).single()

        assertThat(section.tools.map { it.id }).hasSize(ToolsCatalog.MAX_VISIBLE)
        assertThat(section.folded.map { it.id }).containsExactly("pages.7", "pages.8").inOrder()
    }

    @Test
    fun `a tool marked folded sits behind the more line even when the group has room`() {
        val tools = listOf(
            FakeTool("share.a", ToolGroup.SHARE, order = 1),
            FakeTool("share.b", ToolGroup.SHARE, order = 2, folded = true),
        )

        val section = ToolsCatalog.sectionsOf(tools).single()

        assertThat(section.tools.map { it.id }).containsExactly("share.a")
        assertThat(section.folded.map { it.id }).containsExactly("share.b")
    }

    @Test
    fun `an advanced tool is not listed in a group but is found through its tool`() {
        val tools = listOf(
            FakeTool("optimize.compress", ToolGroup.SHARE, order = 10),
            FakeTool("optimize.expert", ToolGroup.SHARE, order = 20, advancedOf = "optimize.compress"),
        )

        val sections = ToolsCatalog.sectionsOf(tools)

        assertThat(sections.single().tools.map { it.id }).containsExactly("optimize.compress")
        assertThat(ToolsCatalog.advancedOf(tools).map { it.id }).containsExactly("optimize.expert")
    }

    @Test
    fun `the IDs and cards shelf is found through Find, not listed in the Tools lists`() {
        val tools = listOf(FakeTool("shelves.cards", ToolGroup.RECORDS), FakeTool("money.ledger", ToolGroup.RECORDS))

        val listed = ToolsCatalog.sectionsOf(tools).single().tools.map { it.id }

        assertThat(listed).containsExactly("money.ledger")
    }

    @Test
    fun `the six jobs come out in their order, and a job the build does not contribute is left out`() {
        val tools = listOf(
            FakeTool("transfer.computer", ToolGroup.SHARE),
            FakeTool("convert.images-to-pdf", ToolGroup.START),
            FakeTool("convert.file", ToolGroup.START),
            FakeTool("scan.import", ToolGroup.START),
            FakeTool("organize.export-library", ToolGroup.SHARE),
        )

        val jobs = ToolsCatalog.jobsOf(tools).map { it.id }

        assertThat(jobs).containsExactly(
            "convert.images-to-pdf",
            "convert.file",
            "scan.import",
            "transfer.computer",
            "organize.export-library",
        ).inOrder()
    }

    @Test
    fun `recent never repeats a job that the top of the stop already shows`() {
        val tools = listOf(
            FakeTool("convert.images-to-pdf", ToolGroup.START),
            FakeTool("convert.file", ToolGroup.START),
            FakeTool("scan.a", ToolGroup.SCAN),
            FakeTool("organize.pdf-merge", ToolGroup.PAGES),
        )

        val recent = ToolsCatalog.recentOf(listOf("convert.file", "scan.a", "organize.pdf-merge", "convert.images-to-pdf"), tools)

        assertThat(recent.map { it.id }).containsExactly("scan.a")
    }

    @Test
    fun `no tools means no sections`() {
        assertThat(ToolsCatalog.sectionsOf(emptyList())).isEmpty()
    }

    @Test
    fun `recent tools keep their order and drop ids that name no tool`() {
        val tools = listOf(FakeTool("scan.a", ToolGroup.SCAN), FakeTool("convert.b", ToolGroup.START))

        val recent = ToolsCatalog.recentOf(listOf("convert.b", "gone.x", "scan.a"), tools)

        assertThat(recent.map { it.id }).containsExactly("convert.b", "scan.a").inOrder()
    }

    @Test
    fun `a merged tool keeps its place under the id it became`() {
        val tools = listOf(FakeTool("organize.pdf-workbench", ToolGroup.PAGES))

        val recent = ToolsCatalog.recentOf(listOf("organize.pdf-pages"), tools)

        assertThat(recent.map { it.id }).containsExactly("organize.pdf-workbench")
        assertThat(ToolsCatalog.canonicalId("organize.pdf-pages")).isEqualTo("organize.pdf-workbench")
        assertThat(ToolsCatalog.canonicalId("scan.a")).isEqualTo("scan.a")
    }

    @Test
    fun `a repeated recent id is shown once`() {
        val tools = listOf(FakeTool("scan.a", ToolGroup.SCAN))

        val recent = ToolsCatalog.recentOf(listOf("scan.a", "scan.a"), tools)

        assertThat(recent.map { it.id }).containsExactly("scan.a")
    }

    @Test
    fun `search reaches every tool, advanced and Find-only ones included`() {
        val tools = listOf(
            FakeTool("shelves.cards", ToolGroup.RECORDS, order = 50),
            FakeTool("optimize.expert", ToolGroup.SHARE, advancedOf = "optimize.compress"),
            FakeTool("scan.a", ToolGroup.SCAN),
        )

        assertThat(ToolsCatalog.searchable(tools).map { it.id })
            .containsExactly("scan.a", "optimize.expert", "shelves.cards").inOrder()
    }

    @Test
    fun `a blank query matches everything`() {
        assertThat(ToolsCatalog.matches("", listOf("Scan a document"))).isTrue()
        assertThat(ToolsCatalog.matches("   ", listOf("Scan a document"))).isTrue()
    }

    @Test
    fun `the query matches case-insensitively and by substring`() {
        assertThat(ToolsCatalog.matches("SCAN", listOf("Scan a document"))).isTrue()
        assertThat(ToolsCatalog.matches("scanning", listOf("Scan"))).isFalse()
        assertThat(ToolsCatalog.matches("doc", listOf("Scan a document"))).isTrue()
    }

    @Test
    fun `every word of the query must appear, anywhere in the texts`() {
        val texts = listOf("Images to PDF", "Put pictures in order", "Convert")

        assertThat(ToolsCatalog.matches("pdf order", texts)).isTrue()
        assertThat(ToolsCatalog.matches("pdf barcode", texts)).isFalse()
    }

    @Test
    fun `a word can match the group name`() {
        assertThat(ToolsCatalog.matches("share", listOf("Make smaller", "Share and save"))).isTrue()
    }

    @Test
    fun `search finds the Automations and Suggestions link rows by their words`() {
        // The link rows' own words, as the stop shows them: "auto" and "automations" must find Automations.
        val automations = listOf("Your automations", "When something happens, do these steps")
        val suggestions = listOf("Suggestions", "Things OpenScanner found in your documents, to review")

        assertThat(ToolsCatalog.matches("auto", automations)).isTrue()
        assertThat(ToolsCatalog.matches("automations", automations)).isTrue()
        assertThat(ToolsCatalog.matches("auto", suggestions)).isFalse()
        assertThat(ToolsCatalog.matches("sugg", suggestions)).isTrue()
    }
}
