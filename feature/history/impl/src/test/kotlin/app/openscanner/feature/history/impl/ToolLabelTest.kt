// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The labels of saved versions, by the tool that made them (FR-LIB-012), and the sentences for the screen's messages. */
class ToolLabelTest {
    @Test
    fun `each known tool has its own label`() {
        assertThat(toolLabelRes("edit-pages")).isEqualTo(R.string.os_feature_history_impl_tool_edit_pages)
        assertThat(toolLabelRes("compress")).isEqualTo(R.string.os_feature_history_impl_tool_compress)
        assertThat(toolLabelRes("restore")).isEqualTo(R.string.os_feature_history_impl_tool_restore)
        assertThat(toolLabelRes("signature-finalize")).isEqualTo(R.string.os_feature_history_impl_tool_signature_finalize)
        assertThat(toolLabelRes("annotate-save")).isEqualTo(R.string.os_feature_history_impl_tool_annotate_save)
        assertThat(toolLabelRes("purge")).isEqualTo(R.string.os_feature_history_impl_tool_purge)
        assertThat(toolLabelRes("delete-page")).isEqualTo(R.string.os_feature_history_impl_tool_delete_page)
        assertThat(toolLabelRes("delete-pages")).isEqualTo(R.string.os_feature_history_impl_tool_delete_pages)
        assertThat(toolLabelRes("reset-page")).isEqualTo(R.string.os_feature_history_impl_tool_reset_page)
        assertThat(toolLabelRes("manual")).isEqualTo(R.string.os_feature_history_impl_tool_manual)
        assertThat(toolLabelRes("Embedded files edited")).isEqualTo(R.string.os_feature_history_impl_tool_attachments)
    }

    @Test
    fun `the known tools each have a label of their own`() {
        val tools = listOf(
            "edit-pages", "compress", "restore", "signature-finalize", "annotate-save", "purge",
            "delete-page", "delete-pages", "reset-page", "manual", "Embedded files edited",
        )
        val labels = tools.map { toolLabelRes(it) }
        assertThat(labels.toSet()).hasSize(tools.size)
        assertThat(labels).doesNotContain(R.string.os_feature_history_impl_tool_generic)
    }

    @Test
    fun `a tool this build does not know gets the generic label`() {
        assertThat(toolLabelRes("future-tool")).isEqualTo(R.string.os_feature_history_impl_tool_generic)
    }

    @Test
    fun `an empty tool name gets the generic label`() {
        assertThat(toolLabelRes("")).isEqualTo(R.string.os_feature_history_impl_tool_generic)
    }

    @Test
    fun `tool names are matched exactly, so a differently cased name gets the generic label`() {
        assertThat(toolLabelRes("Edit-Pages")).isEqualTo(R.string.os_feature_history_impl_tool_generic)
    }

    @Test
    fun `every message has its own sentence`() {
        val sentences = HistoryMessage.entries.map { messageRes(it) }
        assertThat(sentences.toSet()).hasSize(HistoryMessage.entries.size)
    }
}
