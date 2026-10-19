// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.navigation.PdfCompressRoute
import app.openscanner.core.navigation.PdfExpertCompressRoute
import app.openscanner.core.navigation.PdfMergeRoute
import app.openscanner.core.navigation.PdfOrganizeRoute
import app.openscanner.core.navigation.PdfProtectRoute
import app.openscanner.core.navigation.PdfSplitRoute
import app.openscanner.core.navigation.PdfUnlockRoute
import app.openscanner.core.navigation.ToolGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfToolDescriptorsTest {
    private val tools = pdfToolDescriptors()

    @Test
    fun `every page tool id is unique, because the recent list stores ids`() {
        val ids = tools.map { it.id }

        assertThat(ids.toSet()).hasSize(ids.size)
    }

    @Test
    fun `every page tool has its own name and line of text`() {
        tools.forEach { tool ->
            assertThat(tool.titleRes).isNotEqualTo(0)
            assertThat(tool.subtitleRes).isNotEqualTo(0)
            assertThat(tool.titleRes).isNotEqualTo(tool.subtitleRes)
        }
    }

    @Test
    fun `the tools are filed under the groups the hub shows them in`() {
        val groups = tools.associate { it.id to it.group }

        assertThat(groups["organize.pdf-pages"]).isEqualTo(ToolGroup.ORGANIZE)
        assertThat(groups["organize.pdf-merge"]).isEqualTo(ToolGroup.ORGANIZE)
        assertThat(groups["organize.pdf-split"]).isEqualTo(ToolGroup.ORGANIZE)
        assertThat(groups["optimize.pdf-compress"]).isEqualTo(ToolGroup.OPTIMIZE)
        assertThat(groups["optimize.pdf-expert"]).isEqualTo(ToolGroup.OPTIMIZE)
        assertThat(groups["secure.pdf-protect"]).isEqualTo(ToolGroup.SECURE)
        assertThat(groups["secure.pdf-unlock"]).isEqualTo(ToolGroup.SECURE)
    }

    @Test
    fun `a document tool opens nothing until the hub gives it a document`() {
        val documentTools = tools.filter { it.needsDocument }

        assertThat(documentTools).hasSize(6)
        documentTools.forEach { assertThat(it.routeFor(documentId = null)).isNull() }
    }

    @Test
    fun `each document tool opens its own screen for the chosen document`() {
        val routes = tools.filter { it.needsDocument }.associate { it.id to it.routeFor(documentId = "doc-7") }

        assertThat(routes["organize.pdf-pages"]).isEqualTo(PdfOrganizeRoute(documentId = "doc-7"))
        assertThat(routes["organize.pdf-split"]).isEqualTo(PdfSplitRoute(documentId = "doc-7"))
        assertThat(routes["optimize.pdf-compress"]).isEqualTo(PdfCompressRoute(documentId = "doc-7"))
        assertThat(routes["optimize.pdf-expert"]).isEqualTo(PdfExpertCompressRoute(documentId = "doc-7"))
        assertThat(routes["secure.pdf-protect"]).isEqualTo(PdfProtectRoute(documentId = "doc-7"))
        assertThat(routes["secure.pdf-unlock"]).isEqualTo(PdfUnlockRoute(documentId = "doc-7"))
    }

    @Test
    fun `merge needs no document, and a document the hub passes in is pre-selected`() {
        val merge = tools.single { it.id == "organize.pdf-merge" }

        assertThat(merge.needsDocument).isFalse()
        assertThat(merge.routeFor(documentId = null)).isEqualTo(PdfMergeRoute(initialDocumentId = null))
        assertThat(merge.routeFor(documentId = "doc-9")).isEqualTo(PdfMergeRoute(initialDocumentId = "doc-9"))
    }

    @Test
    fun `the module contributes seven page tools`() {
        assertThat(tools).hasSize(7)
    }
}
