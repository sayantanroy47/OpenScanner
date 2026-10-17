// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

/**
 * The label of a saved version, by the tool that made it. A version is the state a change replaced, so each label says what was about to
 * happen. A tool name this build does not know gets the generic label, so an older or newer build's versions still read.
 */
internal fun toolLabelRes(tool: String): Int = when (tool) {
    "edit-pages" -> R.string.os_feature_history_impl_tool_edit_pages
    "compress" -> R.string.os_feature_history_impl_tool_compress
    "restore" -> R.string.os_feature_history_impl_tool_restore
    "signature-finalize" -> R.string.os_feature_history_impl_tool_signature_finalize
    "annotate-save" -> R.string.os_feature_history_impl_tool_annotate_save
    "purge" -> R.string.os_feature_history_impl_tool_purge
    "delete-page" -> R.string.os_feature_history_impl_tool_delete_page
    "delete-pages" -> R.string.os_feature_history_impl_tool_delete_pages
    "reset-page" -> R.string.os_feature_history_impl_tool_reset_page
    "manual" -> R.string.os_feature_history_impl_tool_manual
    "Embedded files edited" -> R.string.os_feature_history_impl_tool_attachments
    else -> R.string.os_feature_history_impl_tool_generic
}

/** The sentence the screen shows for a [HistoryMessage]. */
internal fun messageRes(message: HistoryMessage): Int = when (message) {
    HistoryMessage.RESTORED -> R.string.os_feature_history_impl_message_restored
    HistoryMessage.RESTORE_FAILED -> R.string.os_feature_history_impl_message_restore_failed
    HistoryMessage.DELETED -> R.string.os_feature_history_impl_message_deleted
    HistoryMessage.DELETE_FAILED -> R.string.os_feature_history_impl_message_delete_failed
    HistoryMessage.UNDONE -> R.string.os_feature_history_impl_message_undone
    HistoryMessage.UNDO_FAILED -> R.string.os_feature_history_impl_message_undo_failed
}
