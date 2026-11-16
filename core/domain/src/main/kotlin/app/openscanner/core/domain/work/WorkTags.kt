// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.work

/**
 * The convention that puts a WorkManager job in the [WorkLedger] (Milestone R P2).
 *
 * A worker joins by its request's tags and its progress and output data, nothing else:
 * - tags: [kindTag] (`os.work.<kind>`, required), [documentTag] (`os.doc.<id>`, when the job is about one document), and
 *   [PERIODIC] on a periodic request, so its quiet "enqueued until next time" state is not shown as queued work;
 * - progress (`setProgress`): [KEY_DONE] and [KEY_TOTAL] as ints for a real number, and [KEY_TITLE] for the document's title
 *   when the worker knows it;
 * - output on failure (`Result.failure(data)`): [KEY_REASON], one of the [FailReason] keys, and [KEY_DETAIL] for the
 *   technical text behind "Show details".
 *
 * Tags and data are kept in WorkManager's database, so [kindTag] values are stable and titles never go in a tag.
 * [tags] and [progress] build them, so a worker does not spell a key by hand.
 */
object WorkTags {
    const val PREFIX_KIND: String = "os.work."
    const val PREFIX_DOCUMENT: String = "os.doc."

    /** On a periodic request: shown only while it runs or after it failed. */
    const val PERIODIC: String = "os.periodic"

    const val KEY_DONE: String = "os.done"
    const val KEY_TOTAL: String = "os.total"
    const val KEY_TITLE: String = "os.title"
    const val KEY_REASON: String = "os.reason"
    const val KEY_DETAIL: String = "os.detail"

    fun kindTag(kind: WorkKind): String = PREFIX_KIND + kind.key

    fun documentTag(documentId: String): String = PREFIX_DOCUMENT + documentId

    /** Every kind's tag: what the WorkManager source queries for. */
    val allKindTags: List<String> get() = WorkKind.entries.map(::kindTag)

    /** The tags for a request: `request.apply { WorkTags.tags(kind, id).forEach(::addTag) }`. */
    fun tags(kind: WorkKind, documentId: String? = null, periodic: Boolean = false): Set<String> = buildSet {
        add(kindTag(kind))
        if (documentId != null) add(documentTag(documentId))
        if (periodic) add(PERIODIC)
    }

    /** The progress pairs for `workDataOf(*WorkTags.progress(3, 12, "Invoice March"))`. */
    fun progress(done: Int, total: Int, title: String? = null): Array<Pair<String, Any?>> = buildList<Pair<String, Any?>> {
        add(KEY_DONE to done)
        add(KEY_TOTAL to total)
        if (title != null) add(KEY_TITLE to title)
    }.toTypedArray()

    /** The output pairs for `Result.failure(workDataOf(*WorkTags.failure(FailReason.NO_SPACE)))`. */
    fun failure(reason: FailReason, detail: String? = null): Array<Pair<String, Any?>> = buildList<Pair<String, Any?>> {
        add(KEY_REASON to reason.key)
        if (detail != null) add(KEY_DETAIL to detail)
    }.toTypedArray()

    /** The kind a job's tags name, or null when it is not a ledger job. */
    fun kindOf(tags: Set<String>): WorkKind? =
        tags.firstNotNullOfOrNull { tag -> if (tag.startsWith(PREFIX_KIND)) WorkKind.fromKey(tag.removePrefix(PREFIX_KIND)) else null }

    /** The document a job's tags name, if any. */
    fun documentOf(tags: Set<String>): String? =
        tags.firstOrNull { it.startsWith(PREFIX_DOCUMENT) }?.removePrefix(PREFIX_DOCUMENT)?.takeIf { it.isNotEmpty() }
}

/** WorkManager's states, as the ledger reads them; a copy so the mapping below needs no WorkManager to test. */
enum class WorkSnapshotState { ENQUEUED, RUNNING, SUCCEEDED, FAILED, BLOCKED, CANCELLED }

/**
 * One WorkManager job reduced to what the ledger reads: `WorkInfo` has no public constructor a host test can rely on, so
 * [WorkManagerWorkReporter] copies these fields out and [toItem] does the rest.
 */
data class WorkSnapshot(
    val id: String,
    val state: WorkSnapshotState,
    val tags: Set<String>,
    val done: Int? = null,
    val total: Int? = null,
    val title: String? = null,
    val reasonKey: String? = null,
    val detail: String? = null,
    val needsUnmeteredNetwork: Boolean = false,
    val needsCharging: Boolean = false,
    val runAttemptCount: Int = 0,
    /**
     * When the reporter first saw the job in its current state, in epoch milliseconds. WorkManager keeps no time of its own for a
     * job's last change, so this is the time the sheet's order and a finished row's time are read from.
     */
    val observedAt: Long? = null,
) {
    /**
     * The ledger's row for this job, or null when it is not one to show: not a ledger job, cancelled (the person stopped
     * it), or a periodic job resting between runs.
     *
     * Waiting is read from the job's constraints: enqueued behind an unmetered network is "Waiting for Wi-Fi" (on Wi-Fi it
     * would already be running), behind a charger "Waiting to charge", and enqueued after a failed attempt "will try
     * again". A job merely enqueued is queued.
     *
     * @param extraActions what the kind's [WorkActionHandler] offers; each is kept only in the state it belongs to (Send
     *   now while waiting, Try again after a failure).
     */
    fun toItem(source: String, extraActions: Set<WorkAction> = emptySet(), title: String? = this.title): WorkItem? {
        val kind = WorkTags.kindOf(tags) ?: return null
        val periodic = WorkTags.PERIODIC in tags
        val state: WorkState = when (this.state) {
            WorkSnapshotState.CANCELLED -> return null

            WorkSnapshotState.ENQUEUED, WorkSnapshotState.BLOCKED -> when {
                periodic -> return null
                this.state == WorkSnapshotState.BLOCKED -> WorkState.Queued
                needsUnmeteredNetwork -> WorkState.Waiting(WaitReason.WIFI)
                needsCharging -> WorkState.Waiting(WaitReason.CHARGING)
                runAttemptCount > 0 -> WorkState.Waiting(WaitReason.RETRY)
                else -> WorkState.Queued
            }

            WorkSnapshotState.RUNNING -> WorkState.Running

            WorkSnapshotState.SUCCEEDED -> WorkState.Done(finishedAt = observedAt)

            WorkSnapshotState.FAILED -> WorkState.Failed(FailReason.fromKey(reasonKey), detail)
        }
        val actions = buildSet {
            when (state) {
                WorkState.Queued, WorkState.Running -> {
                    add(WorkAction.STOP)
                }

                is WorkState.Waiting -> {
                    add(WorkAction.STOP)
                    if (WorkAction.SEND_NOW in extraActions) add(WorkAction.SEND_NOW)
                }

                is WorkState.Failed -> {
                    if (WorkAction.TRY_AGAIN in extraActions) add(WorkAction.TRY_AGAIN)
                }

                is WorkState.Done -> {
                    Unit
                }
            }
        }
        val count = if (done != null && total != null && total > 0) WorkCount(done.coerceAtMost(total), total) else null
        return WorkItem(
            key = WorkLedger.keyOf(source, id),
            kind = kind,
            state = state,
            document = WorkTags.documentOf(tags)?.let { WorkDocument(id = it, title = title) },
            progress = count,
            actions = actions,
            updatedAt = observedAt,
        )
    }
}
