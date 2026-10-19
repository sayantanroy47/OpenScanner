// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The tabs of the viewer: the PDFs open, the one in front, and the one shown beside it on a wide window (FR-VWR-011). */
data class ViewerTabsState(
    val tabs: List<DocumentId> = emptyList(),
    val active: DocumentId? = null,
    val partner: DocumentId? = null,
) {
    /** The documents on screen: the active one, then the partner when there is one. One on a narrow window, two side by side on a wide one. */
    fun panes(wide: Boolean): List<DocumentId> = listOfNotNull(active, partner.takeIf { wide && it != active })
}

/**
 * The open PDFs of the app, for tabs and the dual-pane view (FR-VWR-011). It lives as long as the process, so the tabs a person
 * had open are still there when they come back to the viewer.
 *
 * Opening a document makes it a tab and the one in front. A partner is always another tab; closing the active tab moves to the
 * last one left, and closing the partner leaves the view on one pane. Nothing here reads the file: the screens open their own.
 */
@Inject
@SingleIn(AppScope::class)
class ViewerTabs {
    private val mutable = MutableStateFlow(ViewerTabsState())
    val state: StateFlow<ViewerTabsState> = mutable.asStateFlow()

    /** Makes [id] a tab if it is not one, and brings it to the front. */
    fun open(id: DocumentId) {
        mutable.update { s ->
            val tabs = if (id in s.tabs) s.tabs else s.tabs + id
            val partner = if (s.partner == id) null else s.partner
            s.copy(tabs = tabs, active = id, partner = partner)
        }
    }

    /** Brings tab [id] to the front. Nothing happens for a document that is not a tab. */
    fun select(id: DocumentId) {
        mutable.update { s ->
            if (id !in s.tabs) return@update s
            s.copy(active = id, partner = if (s.partner == id) null else s.partner)
        }
    }

    /** Shows tab [id] beside the one in front; null leaves one pane. The partner is never the document in front. */
    fun setPartner(id: DocumentId?) {
        mutable.update { s ->
            val partner = id?.takeIf { it in s.tabs && it != s.active }
            s.copy(partner = partner)
        }
    }

    /** Closes tab [id]. Closing the one in front brings the last tab left to the front. */
    fun close(id: DocumentId) {
        mutable.update { s ->
            if (id !in s.tabs) return@update s
            val tabs = s.tabs - id
            val active = if (s.active == id) tabs.lastOrNull() else s.active
            val partner = s.partner?.takeIf { it != id && it != active }
            s.copy(tabs = tabs, active = active, partner = partner)
        }
    }
}
