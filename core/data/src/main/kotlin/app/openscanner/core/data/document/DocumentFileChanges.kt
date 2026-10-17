// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

/**
 * Tells the screens that a document's file was replaced, so a screen that shows its pages can read them again (M3 3.4, FR-SIG-004).
 *
 * The file is replaced by a writer that works on a copy, so a reader that opened the old file keeps it until it reopens. Each
 * publish is one event, and nothing is kept: a screen that is not listening at that moment will open the new file when it next opens.
 */
class DocumentFileChanges {
    private val events = MutableSharedFlow<DocumentId>(extraBufferCapacity = EVENT_BUFFER)

    /** Says that [id]'s file has been replaced. */
    fun publish(id: DocumentId) {
        events.tryEmit(id)
    }

    /** One value each time [id]'s file is replaced. */
    fun changes(id: DocumentId): Flow<Unit> = events.filter { it == id }.map { }

    private companion object {
        const val EVENT_BUFFER = 16
    }
}
