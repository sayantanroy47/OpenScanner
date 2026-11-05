// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.work

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * What a background job is doing, in the words the work sheet uses (Milestone R P2).
 *
 * [key] is persisted in WorkManager tags (`os.work.<key>`), so it is stable: renaming one is a data migration.
 */
enum class WorkKind(val key: String) {
    /** Text recognition over a document's pages, or the backfill over the library. */
    READING_TEXT("reading_text"),

    /** Make smaller, in place or as a copy. */
    MAKING_SMALLER("making_smaller"),

    /** The pipeline turning a fresh scan into its pages and thumbnails. */
    PREPARING_PAGES("preparing_pages"),

    /** A copy on its way to a destination (the send queue). */
    SENDING("sending"),

    /** The library backup. */
    BACKUP("backup"),

    /** Files brought into the library, from the phone or from another app. */
    IMPORT("import"),

    /** The library written out to a folder. */
    EXPORT("export"),

    /** A language pack downloading. */
    LANGUAGE_PACK("language_pack"),

    /** A recipe run over a batch of documents. */
    RECIPE("recipe"),

    /** Rules running on their schedule. */
    RULES("rules"),

    /** Sharing to another phone on the same Wi-Fi. */
    TRANSFER("transfer"),
    ;

    companion object {
        fun fromKey(key: String): WorkKind? = entries.firstOrNull { it.key == key }
    }
}

/** Why a job is waiting rather than running. The sheet turns each into a plain sentence ("Waiting for Wi-Fi"). */
enum class WaitReason {
    WIFI,
    NETWORK,
    CHARGING,
    SIGN_IN,

    /** An attempt failed for a reason that may clear; it tries again by itself. */
    RETRY,
    OTHER,
}

/**
 * Why a job failed. [key] is what a worker writes in its output (`os.reason`), so it is stable; an unknown or missing key
 * is [UNKNOWN], and the sheet shows the detail behind "Show details".
 */
enum class FailReason(val key: String) {
    NO_CONNECTION("no_connection"),
    SIGN_IN("sign_in"),
    NO_SPACE("no_space"),

    /** The document or file the job was about is gone. */
    NOT_FOUND("not_found"),

    /** The destination said no (a full drive, a rejected file). */
    REFUSED("refused"),

    /** A send to the folder ran with no folder chosen (F2): the person has to choose one in Settings. */
    NO_FOLDER("no_folder"),
    UNKNOWN("unknown"),
    ;

    companion object {
        fun fromKey(key: String?): FailReason = entries.firstOrNull { it.key == key } ?: UNKNOWN
    }
}

/** Where a job is. Exactly one of these, so the sheet never has to guess from flags. */
sealed interface WorkState {
    data object Queued : WorkState

    data object Running : WorkState

    data class Waiting(val reason: WaitReason) : WorkState

    /** Failed, with the reason in plain terms and, when there is one, the technical text for "Show details". */
    data class Failed(val reason: FailReason, val detail: String? = null) : WorkState

    /** Finished. [finishedAt] in epoch milliseconds when the source knows it ("Backed up 9:40"). */
    data class Done(val finishedAt: Long? = null) : WorkState
}

/** What the person can do about a job from the sheet. The owning feature carries it out (see [WorkReporter.perform]). */
enum class WorkAction { STOP, SEND_NOW, TRY_AGAIN }

/** The document a job concerns: its id for opening it, and its title for the row ("Invoice March"). */
data class WorkDocument(val id: String, val title: String? = null)

/** A real number: [done] of [total] ("page 3 of 12"; a percentage is 62 of 100). */
data class WorkCount(val done: Int, val total: Int) {
    /** From 0 to 1; 0 while [total] is not known. */
    val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * One background job, as the work chip counts it and the work sheet lists it (Milestone R P2).
 *
 * @param key unique across every source: the source's prefix, a colon, and the source's own id (`wm:<uuid>`, `send:12`).
 * @param actions what the sheet offers for this job now; the owning source decides, by state.
 */
data class WorkItem(
    val key: String,
    val kind: WorkKind,
    val state: WorkState,
    val document: WorkDocument? = null,
    val progress: WorkCount? = null,
    val actions: Set<WorkAction> = emptySet(),
    val updatedAt: Long? = null,
)

/** The chip's numbers: what runs or waits, and what failed and has not been handled. */
data class WorkCounts(
    val running: Int = 0,
    val waiting: Int = 0,
    val queued: Int = 0,
    val failed: Int = 0,
    val done: Int = 0,
) {
    /**
     * Running: the chip's "3 working". A job that waits (for the charger, Wi-Fi, a retry) or is queued is idle until its condition
     * holds, so it is on the sheet but is not working; the reading that waits for the charger on an unplugged phone was "1 working"
     * for a whole session (D5-007).
     */
    val active: Int get() = running

    /** The chip shows while a job runs or has failed (P2), and hides otherwise. */
    val showsChip: Boolean get() = running > 0 || failed > 0

    companion object {
        fun of(items: List<WorkItem>): WorkCounts = WorkCounts(
            running = items.count { it.state == WorkState.Running },
            waiting = items.count { it.state is WorkState.Waiting },
            queued = items.count { it.state == WorkState.Queued },
            failed = items.count { it.state is WorkState.Failed },
            done = items.count { it.state is WorkState.Done },
        )
    }
}

/**
 * One source of background work for the ledger.
 *
 * WorkManager is one ([WorkManagerWorkReporter], over the `os.work.*` tags). Work that is not a WorkManager job, or whose
 * own model says more than WorkManager can (the send queue's rows, the Wi-Fi transfer), reports through its own
 * implementation, contributed with `@ContributesIntoSet(AppScope::class, binding<WorkReporter>())`. A job reports through
 * exactly one source: a send queue that reports its rows does not tag its upload workers too.
 */
interface WorkReporter {
    /** The prefix of every [WorkItem.key] this source makes, without the colon. Unique among sources. */
    val source: String

    /**
     * Every job this source knows about now. It must emit at once, an empty list when there is nothing to report: the
     * ledger shows nothing until every source has spoken.
     */
    val items: Flow<List<WorkItem>>

    /** Carries out [action] on [item] (one of this source's). True when it was done; false when it could not be. */
    suspend fun perform(item: WorkItem, action: WorkAction): Boolean
}

/**
 * The actions beyond Stop that a feature offers for its WorkManager jobs (Send now, Try again), and how it carries them
 * out. Contributed with `@ContributesIntoSet(AppScope::class, binding<WorkActionHandler>())`; WorkManager itself can only
 * stop a job, so without a handler a kind offers Stop alone.
 */
interface WorkActionHandler {
    val kind: WorkKind

    /** The actions this feature can carry out for [kind]: a subset of [WorkAction.SEND_NOW] and [WorkAction.TRY_AGAIN]. */
    val actions: Set<WorkAction>

    suspend fun perform(item: WorkItem, action: WorkAction): Boolean
}

/**
 * One observable model of every background job (Milestone R P2): reading text, making smaller, sending, waiting for
 * Wi-Fi, backup, import and the rest, each with its document, a real number when there is one, its state, and what can
 * be done about it. The work chip and its sheet (R.4) read [items] and [counts] and send actions to [perform].
 *
 * The ledger owns no state: it merges its [WorkReporter]s, so a job is exactly as current as its source. A source that
 * fails is read as empty rather than taking the whole ledger down with it.
 */
class WorkLedger(reporters: Set<WorkReporter>) {
    private val reporters: Map<String, WorkReporter> = reporters.associateBy { it.source }

    /** Every job, in the sheet's order ([order]): failed first, then running, waiting, queued, and done at the end. */
    val items: Flow<List<WorkItem>> = if (this.reporters.isEmpty()) {
        flowOf(emptyList())
    } else {
        combine(
            this.reporters.values.map { reporter ->
                reporter.items
                    .catch { emit(emptyList()) }
            },
        ) { lists -> order(lists.flatMap { it }) }
    }

    /** The chip's numbers. */
    val counts: Flow<WorkCounts> = items.map(WorkCounts::of).distinctUntilChanged()

    /**
     * Carries out [action] on [item] through the source that reported it. False when the item's source is gone or does
     * not offer the action for it now, so a stale button on the sheet does nothing rather than something wrong.
     */
    suspend fun perform(item: WorkItem, action: WorkAction): Boolean {
        if (action !in item.actions) return false
        val reporter = reporters[item.key.substringBefore(KEY_SEPARATOR)] ?: return false
        return reporter.perform(item, action)
    }

    companion object {
        /** Between a source's prefix and its own id in [WorkItem.key]. */
        const val KEY_SEPARATOR: Char = ':'

        /** The key for [id] from [source]. */
        fun keyOf(source: String, id: String): String = "$source$KEY_SEPARATOR$id"

        /**
         * The sheet's order: failures stay at the top until handled (P2), then what runs, what waits, what is queued, then
         * what is done, newest first. Within a group, the most recently updated first; then by key, so the order is stable.
         */
        fun order(items: List<WorkItem>): List<WorkItem> = items.sortedWith(
            compareBy<WorkItem> { rank(it.state) }
                .thenByDescending { it.updatedAt ?: Long.MIN_VALUE }
                .thenBy { it.key },
        )

        private fun rank(state: WorkState): Int = when (state) {
            is WorkState.Failed -> 0
            WorkState.Running -> 1
            is WorkState.Waiting -> 2
            WorkState.Queued -> 3
            is WorkState.Done -> 4
        }
    }
}
