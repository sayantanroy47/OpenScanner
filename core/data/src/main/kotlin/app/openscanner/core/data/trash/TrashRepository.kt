// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.trash

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.TrashItemDao
import app.openscanner.core.database.TrashItemEntity
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.TrashFilter
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashItemId
import app.openscanner.core.model.TrashKinds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * One thing in Trash, from either store (Milestone R D3): a document (its `trashedAt` column) or a generic [TrashItem].
 *
 * [key] is unique across both stores, so a list can key its rows by it.
 */
sealed interface TrashEntry {
    val key: String
    val title: String
    val trashedAt: Instant
    val sizeBytes: Long
    val filter: TrashFilter

    /**
     * A trashed document. [discardedScan] is a camera session that was discarded (a draft in Trash): it is listed as a scan
     * under Other, as the board shows, and putting it back makes it the Library's unfinished scan again.
     */
    data class DocumentEntry(val document: Document, val discardedScan: Boolean) : TrashEntry {
        override val key: String get() = "document:${document.id.value}"
        override val title: String get() = document.title
        override val trashedAt: Instant get() = document.trashedAt ?: Instant.fromEpochMilliseconds(0)
        override val sizeBytes: Long get() = document.sizeBytes
        override val filter: TrashFilter get() = if (discardedScan) TrashFilter.OTHER else TrashFilter.DOCUMENTS
    }

    /**
     * A generic item. [labelRes] is its handler's kind label, or null when no handler in this build claims the kind: the row
     * is then listed and can be deleted forever, but not put back ([canPutBack] false).
     */
    data class ItemEntry(
        val item: TrashItem,
        val labelRes: Int?,
        override val filter: TrashFilter,
    ) : TrashEntry {
        override val key: String get() = "item:${item.id.value}"
        override val title: String get() = item.title
        override val trashedAt: Instant get() = item.deletedAt
        override val sizeBytes: Long get() = item.sizeBytes
        val canPutBack: Boolean get() = labelRes != null
    }
}

/**
 * The one Trash (Milestone R D3, the redesign's Y2): documents in Trash and every other removable thing, in one list.
 *
 * - A feature **deletes** a thing by writing it here with [add] (what Put back needs goes in the payload) and removing it
 *   from where it lived, in that order: a process death between the two leaves it in both places, never in neither. The
 *   undo snackbar's Undo is [putBack].
 * - The Trash screen reads [observeEntries], and its rows call [putBack] and [deleteForever]; "Empty Trash" is
 *   [emptyTrash]. Only those two last ones cannot be undone, and only they confirm (D5).
 * - The 30-day purge calls [purgeExpiredItems] (documents keep their own purge in `DocumentActions.purgeExpired`).
 *
 * Each kind's work is its [TrashKindHandler]'s, contributed by the feature that owns the kind. This class only keeps the
 * rows and the order of the steps: the handler first, the row second, so a handler that fails leaves the thing in Trash.
 */
class TrashRepository(
    private val items: TrashItemDao,
    private val documents: DocumentRepository,
    handlers: Set<TrashKindHandler>,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val handlers: Map<String, TrashKindHandler> = handlers.associateBy { it.kind }

    /** Everything in Trash, newest first. */
    fun observeEntries(): Flow<List<TrashEntry>> = combine(
        documents.observeTrash(),
        documents.observeTrashedDraftIds(),
        items.observeAll(),
    ) { trashed, drafts, rows -> merge(trashed, drafts, rows.map { it.toModel() }, handlers) }
        // The merge and sort run off the main thread: a screen that only shows the count collects this too.
        .flowOn(dispatchers.default)

    /** How many things of [kind] are in Trash, for an owning screen's quiet "Trash, 1 rule" link. */
    fun observeCount(kind: String): Flow<Int> = items.observeKindCount(kind)

    /**
     * How many things are in Trash in all, documents and items: the number [observeEntries] lists, without merging or sorting
     * the rows. Trashed documents (drafts included) are counted from their rows; only the items are a COUNT query.
     */
    fun observeTotalCount(): Flow<Int> = combine(
        documents.observeTrashCount(),
        items.observeCount(),
    ) { trashedDocuments, itemRows -> trashedDocuments + itemRows }

    /** The space Trash holds on the phone: trashed documents and every item that keeps files (Storage counts it). */
    fun observeBytes(): Flow<Long> = combine(
        documents.observeTrash(),
        items.observeTotalBytes(),
    ) { trashed, itemBytes -> trashed.sumOf { it.sizeBytes } + itemBytes }

    /**
     * Puts a thing in Trash. Call it **before** removing the thing from where it lived. Returns the new item, whose id the
     * caller's Undo passes to [putBack].
     */
    suspend fun add(
        kind: String,
        ownerRef: String,
        title: String,
        payload: String,
        sizeBytes: Long = 0,
        origin: String? = null,
    ): TrashItem = withContext(dispatchers.io) {
        val item = TrashItem(
            id = Ids.trashItem(),
            kind = kind,
            ownerRef = ownerRef,
            title = title,
            payload = payload,
            deletedAt = Instant.fromEpochMilliseconds(now()),
            sizeBytes = sizeBytes,
            origin = origin,
        )
        items.upsert(item.toEntity())
        item
    }

    suspend fun item(id: TrashItemId): TrashItem? = withContext(dispatchers.io) { items.byId(id.value)?.toModel() }

    /** The items of [kind], newest first. */
    suspend fun itemsOf(kind: String): List<TrashItem> = withContext(dispatchers.io) { items.ofKind(kind).map { it.toModel() } }

    /**
     * Puts item [id] back through its kind's handler, then removes the row. True when it is back; false when it is not in
     * Trash any more, no handler claims its kind, or the handler could not put it back (it then stays in Trash).
     */
    suspend fun putBack(id: TrashItemId): Boolean = withContext(dispatchers.io) {
        val item = items.byId(id.value)?.toModel() ?: return@withContext false
        val handler = handlers[item.kind] ?: return@withContext false
        val back = runCatching { handler.putBack(item) }
            // A cancelled put back is not a failed one: it must stop here, not report "could not" and let the caller go on.
            .onFailure { if (it is CancellationException) throw it }
            .onFailure { OsLog.w(TAG, "put back failed for ${item.kind} (${it::class.simpleName})") }
            .getOrDefault(false)
        if (back) {
            // The thing is back; a row that cannot be removed now only stays listed, and the next Put back finds the thing there
            // already. It must not turn a put back that worked into an error.
            runCatching { items.delete(item.id.value) }
                .onFailure { if (it is CancellationException) throw it }
                .onFailure { OsLog.w(TAG, "trash row of a put back ${item.kind} stayed (${it::class.simpleName})") }
        }
        back
    }

    /**
     * Deletes item [id] for good: its handler's work, then the row. A kind no handler claims loses only its row, which is all
     * that is left of it. True when the row went.
     */
    suspend fun deleteForever(id: TrashItemId): Boolean = withContext(dispatchers.io) {
        val item = items.byId(id.value)?.toModel() ?: return@withContext false
        deleteItem(item)
    }

    /** Sends a document to Trash: what a document's Delete does, and the Undo of putting one back. True when it went. */
    suspend fun trashDocument(id: DocumentId): Boolean = documents.trash(id).isSuccess

    /** Puts [entry] back, from whichever store holds it. */
    suspend fun putBack(entry: TrashEntry): Boolean = when (entry) {
        is TrashEntry.DocumentEntry -> documents.restore(entry.document.id).isSuccess
        is TrashEntry.ItemEntry -> putBack(entry.item.id)
    }

    /** Deletes [entry] for good, from whichever store holds it. */
    suspend fun deleteForever(entry: TrashEntry): Boolean = when (entry) {
        is TrashEntry.DocumentEntry -> purgeDocument(entry.document.id)
        is TrashEntry.ItemEntry -> deleteForever(entry.item.id)
    }

    /**
     * Deletes a document for good, with its cached exports, and drops the Trash rows of pages that came from it: their files were in
     * its folder and are gone with it, so Put back could only fail. True when the document went.
     */
    suspend fun purgeDocument(id: DocumentId): Boolean = withContext(dispatchers.io) {
        val purged = documents.purge(id, deleteExports = true).isSuccess
        if (purged) {
            items.ofKind(TrashKinds.PAGE).filter { it.origin == id.value }.forEach { items.delete(it.id) }
        }
        purged
    }

    /** "Empty Trash": every document and item in Trash goes for good. Returns how many things went. */
    suspend fun emptyTrash(): Int = withContext(dispatchers.io) {
        val trashed = documents.observeTrash().first()
        // DocumentRepository.purge reports a cancelled purge as a failure, so the loop checks for cancellation itself.
        val purged = trashed.count {
            currentCoroutineContext().ensureActive()
            purgeDocument(it.id)
        }
        val deleted = items.all().count { deleteItem(it.toModel()) }
        purged + deleted
    }

    /**
     * The 30-day purge of the generic items (D3): every item deleted more than [retention] before [now] goes through its
     * handler. A handler that throws keeps its item for the next run. Returns how many went.
     */
    suspend fun purgeExpiredItems(
        now: Instant = Instant.fromEpochMilliseconds(this.now()),
        retention: Duration = Document.TRASH_RETENTION,
    ): Int = withContext(dispatchers.io) {
        val cutoff = (now - retention).toEpochMilliseconds()
        items.deletedBefore(cutoff).count { deleteItem(it.toModel()) }
    }

    private suspend fun deleteItem(item: TrashItem): Boolean {
        val handler = handlers[item.kind]
        val done = handler == null || runCatching { handler.deleteForever(item) }
            // A cancelled delete must stop the emptying or the purge, not be logged and passed over to the next item.
            .onFailure { if (it is CancellationException) throw it }
            .onFailure { OsLog.w(TAG, "delete forever failed for ${item.kind} (${it::class.simpleName})") }
            .isSuccess
        if (done) items.delete(item.id.value)
        return done
    }

    companion object {
        private const val TAG = "TrashRepository"

        /** The days Trash keeps a thing, as the screen promises it ("Deleted things wait here for 30 days"). */
        val RETENTION_DAYS: Int = Document.TRASH_RETENTION.inWholeDays.toInt()

        /**
         * Both stores in one list, newest first. A trashed draft ([draftIds]) is a discarded scan; an item whose kind no
         * handler claims is listed under Other and cannot be put back.
         */
        fun merge(
            documents: List<Document>,
            draftIds: Set<DocumentId>,
            items: List<TrashItem>,
            handlers: Map<String, TrashKindHandler>,
        ): List<TrashEntry> {
            val documentEntries = documents.map { TrashEntry.DocumentEntry(it, discardedScan = it.id in draftIds) }
            val itemEntries = items.map { item ->
                val handler = handlers[item.kind]
                TrashEntry.ItemEntry(item, labelRes = handler?.labelRes, filter = handler?.filter ?: TrashFilter.OTHER)
            }
            return (documentEntries + itemEntries).sortedWith(
                compareByDescending<TrashEntry> { it.trashedAt }.thenBy { it.key },
            )
        }

        /** The entries [filter] shows. */
        fun filter(entries: List<TrashEntry>, filter: TrashFilter): List<TrashEntry> =
            if (filter == TrashFilter.ALL) entries else entries.filter { it.filter == filter }

        /** How many entries each filter shows, for the chips' counts ("All 11", "Pages 3"). */
        fun counts(entries: List<TrashEntry>): Map<TrashFilter, Int> =
            TrashFilter.entries.associateWith { filter(entries, it).size }

        /**
         * Days left before the purge takes something trashed at [trashedAt], counted in started days: a thing deleted a
         * moment ago has "30 days left", one with three hours to go "1 day left". Zero once the window has passed: the purge
         * runs on a schedule, so a thing can sit past its window for hours, and "−1 days left" is worse to show than "0".
         */
        fun daysLeft(trashedAt: Instant, now: Instant, retention: Duration = Document.TRASH_RETENTION): Int {
            val left = (retention - (now - trashedAt)).inWholeMilliseconds
            if (left <= 0) return 0
            return ((left + DAY_MILLIS - 1) / DAY_MILLIS).toInt()
        }

        private const val DAY_MILLIS: Long = 24L * 60 * 60 * 1000
    }
}

private fun TrashItemEntity.toModel(): TrashItem = TrashItem(
    id = TrashItemId(id),
    kind = kind,
    ownerRef = ownerRef,
    title = title,
    payload = payload,
    deletedAt = Instant.fromEpochMilliseconds(deletedAt),
    sizeBytes = sizeBytes,
    origin = origin,
)

private fun TrashItem.toEntity(): TrashItemEntity = TrashItemEntity(
    id = id.value,
    kind = kind,
    ownerRef = ownerRef,
    origin = origin,
    title = title,
    payload = payload,
    sizeBytes = sizeBytes,
    deletedAt = deletedAt.toEpochMilliseconds(),
)
