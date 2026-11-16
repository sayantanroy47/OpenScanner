// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.work

import android.content.Context
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The [WorkLedger]'s WorkManager source: every job tagged by the [WorkTags] convention, as a [WorkItem].
 *
 * It lives in `core:domain` beside the workers because WorkManager is on this module's classpath already and the ledger
 * model is plain Kotlin; the model never names a WorkManager type, so R.4's chip and sheet do not either.
 *
 * Stop is WorkManager's own (cancel by id). Send now and Try again belong to the feature that owns the kind, through its
 * [WorkActionHandler]; a kind without one offers Stop alone.
 *
 * @param titleOf the title of a document by id, for a job whose worker did not write [WorkTags.KEY_TITLE].
 */
class WorkManagerWorkReporter(
    private val context: Context,
    handlers: Set<WorkActionHandler>,
    private val titleOf: suspend (String) -> String? = { null },
) : WorkReporter {
    private val handlers: Map<WorkKind, WorkActionHandler> = handlers.associateBy { it.kind }

    override val source: String = SOURCE

    /** The state of each job when this reporter first saw it in that state, and when that was: WorkManager keeps no such time. */
    private val firstSeen = ConcurrentHashMap<String, Pair<WorkInfo.State, Long>>()

    override val items: Flow<List<WorkItem>> = flow {
        // WorkManager initialises on demand through the application's Configuration.Provider; a process where it cannot
        // (a test, the isolated parser process) simply has no jobs to report.
        val manager = runCatching { WorkManager.getInstance(context) }.getOrNull()
        if (manager == null) {
            emit(emptyList())
        } else {
            emitAll(
                manager.getWorkInfosFlow(WorkQuery.fromTags(WorkTags.allKindTags)).map { infos ->
                    val now = System.currentTimeMillis()
                    firstSeen.keys.retainAll(infos.mapTo(HashSet()) { it.id.toString() })
                    infos.mapNotNull { toItem(it, observedAt(it, now)) }
                },
            )
        }
    }

    /** When [info] was first seen in its current state: [now] for a state change, the earlier time for a job that did not change. */
    private fun observedAt(info: WorkInfo, now: Long): Long {
        val id = info.id.toString()
        val known = firstSeen[id]
        if (known != null && known.first == info.state) return known.second
        firstSeen[id] = info.state to now
        return now
    }

    override suspend fun perform(item: WorkItem, action: WorkAction): Boolean {
        val id = item.key.substringAfter(WorkLedger.KEY_SEPARATOR)
        return when (action) {
            WorkAction.STOP -> {
                val uuid = runCatching { UUID.fromString(id) }.getOrNull() ?: return false
                runCatching { WorkManager.getInstance(context).cancelWorkById(uuid) }.isSuccess
            }

            WorkAction.SEND_NOW, WorkAction.TRY_AGAIN -> {
                handlers[item.kind]?.perform(item, action) ?: false
            }
        }
    }

    private suspend fun toItem(info: WorkInfo, observedAt: Long): WorkItem? {
        val snapshot = snapshotOf(info).copy(observedAt = observedAt)
        val kind = WorkTags.kindOf(snapshot.tags) ?: return null
        val title = snapshot.title ?: WorkTags.documentOf(snapshot.tags)?.let { runCatching { titleOf(it) }.getOrNull() }
        return snapshot.toItem(source = SOURCE, extraActions = handlers[kind]?.actions.orEmpty(), title = title)
    }

    companion object {
        const val SOURCE: String = "wm"

        /** Copies what the ledger reads out of [info]. A progress or output number that was never written reads as null. */
        fun snapshotOf(info: WorkInfo): WorkSnapshot {
            val progress = info.progress
            val output = info.outputData
            return WorkSnapshot(
                id = info.id.toString(),
                state = when (info.state) {
                    WorkInfo.State.ENQUEUED -> WorkSnapshotState.ENQUEUED
                    WorkInfo.State.RUNNING -> WorkSnapshotState.RUNNING
                    WorkInfo.State.SUCCEEDED -> WorkSnapshotState.SUCCEEDED
                    WorkInfo.State.FAILED -> WorkSnapshotState.FAILED
                    WorkInfo.State.BLOCKED -> WorkSnapshotState.BLOCKED
                    WorkInfo.State.CANCELLED -> WorkSnapshotState.CANCELLED
                },
                tags = info.tags,
                done = progress.getInt(WorkTags.KEY_DONE, NOT_WRITTEN).takeIf { it != NOT_WRITTEN },
                total = progress.getInt(WorkTags.KEY_TOTAL, NOT_WRITTEN).takeIf { it != NOT_WRITTEN },
                // A finished job's progress is cleared; a worker that also wrote its title to the output keeps it there (D3-031).
                title = progress.getString(WorkTags.KEY_TITLE) ?: output.getString(WorkTags.KEY_TITLE),
                reasonKey = output.getString(WorkTags.KEY_REASON),
                detail = output.getString(WorkTags.KEY_DETAIL),
                needsUnmeteredNetwork = info.constraints.requiredNetworkType == NetworkType.UNMETERED,
                needsCharging = info.constraints.requiresCharging(),
                runAttemptCount = info.runAttemptCount,
            )
        }

        private const val NOT_WRITTEN = Int.MIN_VALUE
    }
}
