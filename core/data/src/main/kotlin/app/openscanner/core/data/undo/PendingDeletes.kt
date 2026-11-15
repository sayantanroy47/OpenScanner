// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.undo

import app.openscanner.core.common.OsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Deletes one kind of thing for real, once its undo window has closed (Milestone R D4).
 *
 * A feature that owns an undoable action with no Trash home contributes one, with
 * `@ContributesIntoSet(AppScope::class, binding<PendingDeleteCommitter>())`, and [PendingDeletes] calls it when the window
 * closes or, after a process death, on the next start.
 *
 * [commit] must be **idempotent**: it can run a second time for the same id when the process died after the delete and
 * before its entry was cleared, and it can find the thing already gone. Both are a successful commit, not a failure.
 */
interface PendingDeleteCommitter {
    /** The kind this commits, the same string the feature passes to [PendingDeletes.schedule]. Stable: it is persisted. */
    val kind: String

    /** Deletes [id] for good. Throwing keeps the entry, and the next start tries again (up to [PendingDeletes.MAX_ATTEMPTS]). */
    suspend fun commit(id: String)
}

/** Where the held deletes are kept between starts: a settings file in the app, a list in memory in a test. */
interface PendingDeleteStore {
    val entries: Flow<List<PendingDelete>>

    suspend fun read(): List<PendingDelete>

    suspend fun update(transform: (List<PendingDelete>) -> List<PendingDelete>)
}

/** What one [PendingDeletes.settle] did, for the diagnostics log and for tests. */
data class SettleReport(
    /** Entries from an earlier process whose delete was completed. */
    val committed: Int = 0,
    /** Entries whose committer failed this time; they stay and are tried on the next start. */
    val retried: Int = 0,
    /** Entries given up on (no committer for the kind, or too many failed attempts): the thing stays, nothing is lost. */
    val dropped: Int = 0,
)

/**
 * The held delete for undoable actions that have no Trash home (Milestone R D4, Y1's "pending delete").
 *
 * The row hides at once, the snackbar offers Undo for 8 seconds, and the data goes when the snackbar closes:
 * - [schedule] persists the id before anything is hidden, so a process death in the window cannot lose track of it;
 * - [cancel] is Undo: the entry goes and the feature shows the thing again;
 * - [commit] is the window closing: the kind's [PendingDeleteCommitter] deletes it, then the entry goes;
 * - [settle], once at startup, deals with every entry an earlier process left behind.
 *
 * ## Settle completes the delete
 *
 * A process death during an undo window **completes** the delete, deterministically. The person asked for the delete and
 * did not take it back; the thing was already hidden; and an app that brought it back after a crash would make the
 * person delete it twice. That is the same answer Trash gives (a death in the window leaves the thing deleted, in Trash),
 * and it is the only answer that needs nothing from the person. Two cases do not complete, and both keep the thing rather
 * than lose it: a kind no committer handles any more (the feature is gone from this build) is dropped, so the thing shows
 * again; and a committer that fails [MAX_ATTEMPTS] starts in a row is given up on the same way.
 *
 * Entries scheduled by **this** process are never settled: their windows are still open, and [settle] runs concurrently
 * with the first screens.
 *
 * Every call is serialised, and [commit] runs its committer outside the caller's cancellation, so a screen that goes away
 * mid-delete still leaves the entry and the data agreeing. Double commits, and a commit after an Undo, do nothing.
 *
 * @param scope a scope that outlives every screen (the application's), for [commitLater].
 */
class PendingDeletes(
    private val store: PendingDeleteStore,
    committers: Set<PendingDeleteCommitter>,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val committers: Map<String, PendingDeleteCommitter> = committers.associateBy { it.kind }
    private val mutex = Mutex()

    /** The keys this process scheduled: open windows, which [settle] leaves alone. */
    private val openHere = mutableSetOf<Pair<String, String>>()

    /** Every held delete, oldest first. */
    val pending: Flow<List<PendingDelete>> = store.entries

    /** The ids of [kind] waiting for their window to close, so a list can keep them hidden (also after a restart). */
    fun pendingIds(kind: String): Flow<Set<String>> =
        store.entries.map { entries -> entries.filter { it.kind == kind }.map { it.id }.toSet() }.distinctUntilChanged()

    /**
     * Holds the delete of [id] of [kind]. Call it before hiding the thing and before offering Undo. Scheduling the same
     * key twice keeps one entry, with the newer time.
     */
    suspend fun schedule(id: String, kind: String) {
        mutex.withLock {
            openHere += kind to id
            store.update { entries ->
                entries.filterNot { it.kind == kind && it.id == id } + PendingDelete(id = id, kind = kind, scheduledAt = now())
            }
        }
    }

    /**
     * Undo: drops the held delete. True when it was still held, so the feature shows the thing again; false when it
     * had already been committed (or was never held), and there is nothing to put back.
     */
    suspend fun cancel(id: String, kind: String): Boolean = mutex.withLock {
        openHere -= kind to id
        val held = store.read().any { it.kind == kind && it.id == id }
        if (held) store.update { entries -> entries.filterNot { it.kind == kind && it.id == id } }
        held
    }

    /**
     * The window closed: deletes [id] of [kind] for good. True when this call deleted it; false when it was not held
     * (already committed, undone, or never scheduled), which makes a second commit harmless.
     */
    suspend fun commit(id: String, kind: String): Boolean = mutex.withLock {
        openHere -= kind to id
        val entry = store.read().firstOrNull { it.kind == kind && it.id == id } ?: return@withLock false
        when (commitEntry(entry)) {
            Outcome.COMMITTED -> true
            Outcome.FAILED, Outcome.DROPPED -> false
        }
    }

    /**
     * [commit] in the application's scope: what an undo snackbar's "closed" calls, because it can close as its screen
     * goes away, and the delete must still happen.
     */
    fun commitLater(id: String, kind: String): Job = scope.launch {
        // Nothing awaits this job, so an exception would reach the application scope and end the process. A failed store write leaves
        // the entry held (commitEntry keeps it when its committer fails), and the next start completes it.
        try {
            commit(id, kind)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            OsLog.w(TAG, "commit of ${kind} failed (${failure::class.simpleName}); kept for the next start")
        }
    }

    /**
     * Completes every delete an earlier process left held (see the class KDoc for why it completes). Run once at
     * startup, in the background; deterministic order (oldest first), and safe to run again.
     */
    suspend fun settle(): SettleReport = mutex.withLock {
        val left = store.read()
            .filterNot { (it.kind to it.id) in openHere }
            .sortedWith(compareBy<PendingDelete>({ it.scheduledAt }, { it.kind }, { it.id }))
        var report = SettleReport()
        for (entry in left) {
            report = when (commitEntry(entry)) {
                Outcome.COMMITTED -> report.copy(committed = report.committed + 1)
                Outcome.FAILED -> report.copy(retried = report.retried + 1)
                Outcome.DROPPED -> report.copy(dropped = report.dropped + 1)
            }
        }
        if (left.isNotEmpty()) {
            OsLog.i(TAG, "settled ${report.committed} committed, ${report.retried} retried, ${report.dropped} dropped")
        }
        report
    }

    /**
     * Runs [entry]'s committer and updates the store to match, as one step the caller's cancellation cannot split: a
     * delete that ran always clears its entry. Called under [mutex].
     */
    private suspend fun commitEntry(entry: PendingDelete): Outcome = withContext(NonCancellable) {
        val committer = committers[entry.kind]
        if (committer == null) {
            // No feature in this build deletes this kind, so nothing was deleted: drop the entry and let the thing show.
            OsLog.w(TAG, "no committer for ${entry.kind}; dropped")
            remove(entry)
            return@withContext Outcome.DROPPED
        }
        val failure: Exception? = try {
            committer.commit(entry.id)
            null
        } catch (failure: Exception) {
            // A CancellationException thrown by the committer itself lands here too: this step is not cancellable, so
            // it can only be the committer's own failure.
            failure
        }
        if (failure == null) {
            remove(entry)
            return@withContext Outcome.COMMITTED
        }
        val attempts = entry.attempts + 1
        if (attempts >= MAX_ATTEMPTS) {
            OsLog.w(TAG, "${entry.kind} failed $attempts times; dropped")
            remove(entry)
            Outcome.DROPPED
        } else {
            OsLog.i(TAG, "${entry.kind} failed (${failure::class.simpleName}); kept for the next start")
            store.update { entries ->
                entries.map { if (it.kind == entry.kind && it.id == entry.id) it.copy(attempts = attempts) else it }
            }
            Outcome.FAILED
        }
    }

    private suspend fun remove(entry: PendingDelete) {
        store.update { entries -> entries.filterNot { it.kind == entry.kind && it.id == entry.id } }
    }

    private enum class Outcome { COMMITTED, FAILED, DROPPED }

    companion object {
        /** How many starts a failing committer gets before the held delete is given up on (the thing then stays). */
        const val MAX_ATTEMPTS: Int = 3

        private const val TAG = "PendingDeletes"
    }
}
