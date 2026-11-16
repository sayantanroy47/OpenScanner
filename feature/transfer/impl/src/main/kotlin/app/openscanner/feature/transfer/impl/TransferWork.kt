// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import app.openscanner.core.domain.work.FailReason
import app.openscanner.core.domain.work.WorkAction
import app.openscanner.core.domain.work.WorkCount
import app.openscanner.core.domain.work.WorkItem
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkLedger
import app.openscanner.core.domain.work.WorkReporter
import app.openscanner.core.domain.work.WorkState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

/**
 * The send-to-a-computer session as the app holds it, for the work chip (Milestone R, P2). The session's view model publishes each
 * phase here as the controller moves through it, and Stop reaches the controller through [stopSession]. A session is only ever
 * running while its screen is open (the controller stops on leaving), so this state is current whenever it matters.
 */
@SingleIn(AppScope::class)
@Inject
class TransferWorkState {
    private val phase = MutableStateFlow<TransferPhase>(TransferPhase.Idle)

    /** The current phase of the one session, as the ledger reads it. */
    val session: StateFlow<TransferPhase> = phase.asStateFlow()

    /** Stops the session the screen is running, or null when no session is registered. */
    @Volatile
    var stopSession: (() -> Unit)? = null

    /** Records [next] as the session's phase. */
    fun publish(next: TransferPhase) {
        phase.value = next
    }

    /** The person's Stop from the work sheet: the controller ends the session the same way its own Stop does. */
    fun stop() {
        stopSession?.invoke()
    }
}

/**
 * The transfer session as a [WorkReporter] (Milestone R, P2): a running send to a computer is one job of kind [WorkKind.TRANSFER], with
 * the number of downloads out of the documents offered, and a failed one stays in the sheet after its screen closes, until the next session
 * starts (it has no action of its own). It is not a WorkManager
 * job, so it reports here and is listed once.
 */
@ContributesIntoSet(AppScope::class, binding = binding<WorkReporter>())
@SingleIn(AppScope::class)
@Inject
class TransferWorkReporter(
    private val state: TransferWorkState,
) : WorkReporter {
    override val source: String = SOURCE

    override val items: Flow<List<WorkItem>> = state.session.map { phase -> transferWorkItems(phase) }

    /** Stop is the only action a session offers; it is carried out by the controller, through [TransferWorkState.stop]. */
    override suspend fun perform(item: WorkItem, action: WorkAction): Boolean {
        if (action != WorkAction.STOP) return false
        state.stop()
        return true
    }

    companion object {
        const val SOURCE: String = "transfer"
    }
}

/**
 * The ledger's rows for one phase of the session (pure, so the mapping is tested on the host). Choosing documents and ending on purpose
 * (stopped, the time limit, idle) are not work; exporting and serving are, with the downloads as a real number; an ending that failed
 * stays in the sheet as a failure with no action of its own (the person starts again from the screen).
 */
fun transferWorkItems(phase: TransferPhase): List<WorkItem> = when (phase) {
    TransferPhase.Idle -> emptyList()

    TransferPhase.Preparing -> listOf(item(WorkState.Running, progress = null, actions = setOf(WorkAction.STOP)))

    is TransferPhase.Serving -> listOf(
        item(
            state = WorkState.Running,
            progress = if (phase.offered.isEmpty()) {
                null
            } else {
                WorkCount(phase.downloads.coerceIn(0, phase.offered.size), phase.offered.size)
            },
            actions = setOf(WorkAction.STOP),
        ),
    )

    is TransferPhase.Ended -> when (phase.reason) {
        TransferEnd.STOPPED, TransferEnd.IDLE, TransferEnd.TIME_LIMIT -> emptyList()
        TransferEnd.WIFI_LOST, TransferEnd.NO_WIFI -> listOf(item(WorkState.Failed(FailReason.NO_CONNECTION), null, emptySet()))
        TransferEnd.TOO_MANY_PINS -> listOf(item(WorkState.Failed(FailReason.REFUSED), null, emptySet()))
        TransferEnd.EXPORT_FAILED, TransferEnd.START_FAILED -> listOf(item(WorkState.Failed(FailReason.UNKNOWN), null, emptySet()))
    }
}

/** The one session's row: its key is the source's prefix and a fixed id, as there is only ever one session at a time. */
private fun item(state: WorkState, progress: WorkCount?, actions: Set<WorkAction>): WorkItem = WorkItem(
    key = WorkLedger.keyOf(TransferWorkReporter.SOURCE, SESSION_ID),
    kind = WorkKind.TRANSFER,
    state = state,
    progress = progress,
    actions = actions,
)

private const val SESSION_ID: String = "session"
