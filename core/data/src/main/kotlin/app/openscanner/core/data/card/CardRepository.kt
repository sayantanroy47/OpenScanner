// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.card

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.data.document.toDomain
import app.openscanner.core.database.CardDao
import app.openscanner.core.model.CARD_SOURCE_MODES
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * The IDs & Cards shelf (FR-LIB-016): the documents captured as cards (business cards, IDs, passports, codes), and which of them
 * are sensitive.
 *
 * The shelf is a query, not a copy: a card is a document whose source mode is a card mode. Only the sensitive flag is written here.
 * The lock that guards a sensitive card is the app lock (FR-SEC-004), which the screen asks for; this class only records the choice.
 */
class CardRepository(
    private val cards: CardDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** Every live card, by name. */
    fun observeShelf(): Flow<List<Document>> =
        cards.observeShelf(CARD_SOURCE_MODES.map { it.id }).map { rows -> rows.map { it.toDomain() } }

    /** Marks a live card sensitive or not. */
    suspend fun setSensitive(id: DocumentId, sensitive: Boolean): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { cards.setSensitive(id.value, sensitive, now()) }
            .fold(
                // No live card matched (trashed or purged meanwhile): nothing was saved, so it is not reported as saved (R14a-015).
                { changed -> if (changed == 0) OsResult.failure(OsError.NotFound) else OsResult.success(Unit) },
                { OsResult.failure(OsError.Failed("error_card_sensitive", it)) },
            )
    }
}
