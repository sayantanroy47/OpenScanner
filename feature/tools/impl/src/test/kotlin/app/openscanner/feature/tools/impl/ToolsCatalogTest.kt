// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The Tools hub's list rules: grouping, order, the recommended and recent rows, and the search match. */
class ToolsCatalogTest {
    /** A tool with only what the rules read: its group, its order and its flags. */
    private class FakeTool(
        override val id: String,
        override val group: ToolGroup,
        override val order: Int = 0,
        override val recommended: Boolean = false,
        override val titleRes: Int = 1,
        override val subtitleRes: Int = 2,
    ) : ToolDescriptor {
        override val icon: ImageVector = OsIcons.Search

        override fun routeFor(documentId: String?): NavKey? = null
    }

    @Test
    fun `groups come out in ToolGroup order, not in the order the tools arrived`() {
        val tools = listOf(
            FakeTool("secure.a", ToolGroup.SECURE),
            FakeTool("scan.a", ToolGroup.SCAN),
            FakeTool("convert.a", ToolGroup.CONVERT),
        )

        val sections = ToolsCatalog.sectionsOf(tools)

        assertThat(sections.map { it.group }).containsExactly(ToolGroup.SCAN, ToolGroup.CONVERT, ToolGroup.SECURE).inOrder()
    }

    @Test
    fun `a group with no tools is not shown`() {
        val sections = ToolsCatalog.sectionsOf(listOf(FakeTool("scan.a", ToolGroup.SCAN)))

        assertThat(sections.map { it.group }).containsExactly(ToolGroup.SCAN)
        assertThat(sections.map { it.group }).doesNotContain(ToolGroup.OPTIMIZE)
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
    fun `no tools means no sections`() {
        assertThat(ToolsCatalog.sectionsOf(emptyList())).isEmpty()
    }

    @Test
    fun `recommended tools are the flagged ones, in order`() {
        val tools = listOf(
            FakeTool("a", ToolGroup.SCAN, order = 20, recommended = true),
            FakeTool("b", ToolGroup.SCAN, order = 5),
            FakeTool("c", ToolGroup.CONVERT, order = 10, recommended = true),
        )

        assertThat(ToolsCatalog.recommendedOf(tools).map { it.id }).containsExactly("c", "a").inOrder()
    }

    @Test
    fun `recent tools keep their order and drop ids that name no tool`() {
        val tools = listOf(FakeTool("scan.a", ToolGroup.SCAN), FakeTool("convert.b", ToolGroup.CONVERT))

        val recent = ToolsCatalog.recentOf(listOf("convert.b", "gone.x", "scan.a"), tools)

        assertThat(recent.map { it.id }).containsExactly("convert.b", "scan.a").inOrder()
    }

    @Test
    fun `a repeated recent id is shown once`() {
        val tools = listOf(FakeTool("scan.a", ToolGroup.SCAN))

        val recent = ToolsCatalog.recentOf(listOf("scan.a", "scan.a"), tools)

        assertThat(recent.map { it.id }).containsExactly("scan.a")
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
        assertThat(ToolsCatalog.matches("convert", listOf("Share or save", "Convert"))).isTrue()
    }
}
