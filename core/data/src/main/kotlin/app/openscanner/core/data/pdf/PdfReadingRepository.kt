// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.PdfReadingStateDao
import app.openscanner.core.database.PdfReadingStateEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfReadingPosition
import app.openscanner.core.model.PdfReadingTheme
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/** How one PDF document is read: its colours, the place it was left at, and whether the screen stays on (M3 3.2, FR-VWR-006). */
data class PdfReadingState(
    val theme: PdfReadingTheme = PdfReadingTheme.DEFAULT,
    val position: PdfReadingPosition = PdfReadingPosition.START,
    val keepAwake: Boolean = false,
) {
    companion object {
        /** What a document that was never read has. */
        val DEFAULT: PdfReadingState = PdfReadingState()
    }
}

/**
 * How each PDF document is read, remembered per document (M3 3.2, FR-VWR-006: the theme, resume position and keep-awake switch).
 *
 * Every write reads the row first and changes only the part it is about, so saving a place never resets the theme, and the other
 * way round. A document with no row reads as [PdfReadingState.DEFAULT].
 */
class PdfReadingRepository(
    private val dao: PdfReadingStateDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val writes = Mutex()

    suspend fun state(id: DocumentId): PdfReadingState = withContext(dispatchers.io) {
        dao.get(id.value)?.toState() ?: PdfReadingState.DEFAULT
    }

    suspend fun setTheme(id: DocumentId, theme: PdfReadingTheme) = update(id) { it.copy(theme = theme) }

    suspend fun setKeepAwake(id: DocumentId, keepAwake: Boolean) = update(id) { it.copy(keepAwake = keepAwake) }

    suspend fun savePosition(id: DocumentId, position: PdfReadingPosition) = update(id) { it.copy(position = position) }

    private suspend fun update(id: DocumentId, change: (PdfReadingState) -> PdfReadingState) {
        withContext(dispatchers.io) {
            writes.withLock {
                val current = dao.get(id.value)?.toState() ?: PdfReadingState.DEFAULT
                val next = change(current)
                dao.upsert(
                    PdfReadingStateEntity(
                        documentId = id.value,
                        theme = next.theme.name,
                        pageIndex = next.position.page,
                        pageFraction = next.position.pageFraction,
                        zoom = next.position.zoom,
                        keepAwake = next.keepAwake,
                        updatedAt = now(),
                    ),
                )
            }
        }
    }

    /** A stored row read back: unknown names and out-of-range numbers fall back to what the reader would have chosen. */
    private fun PdfReadingStateEntity.toState(): PdfReadingState = PdfReadingState(
        theme = PdfReadingTheme.fromName(theme),
        position = PdfReadingPosition(
            page = pageIndex.coerceAtLeast(0),
            pageFraction = pageFraction.coerceIn(0f, 1f),
            zoom = if (zoom > 0f) zoom else 1f,
        ),
        keepAwake = keepAwake,
    )
}
