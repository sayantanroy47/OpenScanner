// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.navigation.PdfContentEditRoute
import app.openscanner.core.navigation.ToolGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The Tools hub's "Edit content" entry (FR-PDF-012): it is filed with the editing tools, it asks for a document first, and once it has
 * one it opens the content editor for that document, the same screen the viewer's menu opens.
 */
class ContentEditToolTest {
    private val tool = ContentEditTool()

    @Test
    fun `the tool is filed in the edit group`() {
        assertThat(tool.group).isEqualTo(ToolGroup.PAGES)
    }

    @Test
    fun `the tool has a stable id that the recent list can store`() {
        assertThat(tool.id).isEqualTo("edit.pdf-content")
    }

    @Test
    fun `the tool asks for a document, and opens nothing until the hub gives it one`() {
        assertThat(tool.needsDocument).isTrue()
        assertThat(tool.routeFor(documentId = null)).isNull()
    }

    @Test
    fun `with a document it opens the content editor for that document`() {
        assertThat(tool.routeFor(documentId = "doc-3")).isEqualTo(PdfContentEditRoute(documentId = "doc-3"))
    }

    @Test
    fun `the tool has its own name and its own line of text`() {
        assertThat(tool.titleRes).isNotEqualTo(0)
        assertThat(tool.subtitleRes).isNotEqualTo(0)
        assertThat(tool.titleRes).isNotEqualTo(tool.subtitleRes)
    }
}
