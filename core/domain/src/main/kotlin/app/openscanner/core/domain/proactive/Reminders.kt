// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.openscanner.core.domain.work.WorkerResolver
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * The explicit user event that allows a reminder to be set or taken back (NFR-AI-003, FR-AI-011).
 *
 * The only way to make one is [fromTap], and the only code that calls it is the handler of a button the person pressed. Every
 * scheduling call takes one, so a reminder cannot be set by a pipeline, a suggestion, a rule or a worker: none of them can produce
 * the value the call needs. A test checks that the scheduler refuses anything but a tap.
 */
class UserConfirmation private constructor(val source: Source) {
    enum class Source { TAP }

    companion object {
        /** The person pressed the control that sets or takes back a reminder. */
        fun fromTap(): UserConfirmation = UserConfirmation(Source.TAP)
    }
}

/** When a reminder fires (FR-AI-011): at nine in the morning the day before the date, or on the day if that has passed. */
object ReminderPlan {
    /** The hour of the day a reminder fires, in the phone's own time zone. */
    const val HOUR: Int = 9

    /** The time a reminder for [date] fires, as epoch milliseconds, or null when neither of its times is still ahead of [now]. */
    fun fireAt(date: LocalDate, zone: ZoneId, now: Long): Long? {
        val dayBefore = date.minusDays(1).atTime(HOUR, 0).atZone(zone).toInstant().toEpochMilli()
        if (dayBefore > now) return dayBefore
        val onDay = date.atTime(HOUR, 0).atZone(zone).toInstant().toEpochMilli()
        return onDay.takeIf { it > now }
    }

    /**
     * The time a reminder for a request with no date fires: nine in the morning of the next day, in the phone's zone. A request has
     * no date of its own, so the next morning is the time the person is asked to confirm.
     */
    fun tomorrowAt(now: Long, zone: ZoneId): Long {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return today.plusDays(1).atTime(HOUR, 0).atZone(zone).toInstant().toEpochMilli()
    }
}

/** Which kind of thing a reminder is for: a dated line, or a request. Each has its own work and its own notification wording. */
enum class ReminderSource { DUE, ACTION }

/** What a reminder's notification needs, carried on the work so the worker needs nothing else. */
data class ReminderData(
    val id: Long,
    /** `DueKind.name` for a date; empty for a request. */
    val kind: String,
    /** The date, as an ISO local date; empty for a request. */
    val date: String,
    /** The text the date or the request was read from. */
    val literal: String,
    /** The document the date or the request was read from, so a tap on the reminder opens it (A13a-023); null for a reminder made before this. */
    val documentId: String? = null,
    val source: ReminderSource = ReminderSource.DUE,
)

/** Puts reminder work on the queue and takes it off. The app's is WorkManager; a test records calls. */
interface ReminderQueue {
    fun enqueue(name: String, delayMillis: Long, data: ReminderData)

    fun cancel(name: String)
}

/** Sets and takes back reminders for due dates and requests (FR-AI-011). Each needs a [UserConfirmation]. */
class ReminderScheduler(
    private val store: ProactiveStore,
    private val queue: ReminderQueue,
) {
    /**
     * Sets a reminder for [due] at [fireAt]. False, and nothing changes, when [fireAt] is not after [now]. The due date is marked
     * [DueState.REMINDER_SET] with its time, so the document shows it and a second tap does not set another.
     */
    suspend fun schedule(confirmation: UserConfirmation, due: DueRecord, fireAt: Long, now: Long): Boolean {
        require(confirmation.source == UserConfirmation.Source.TAP) { "a reminder needs the person's tap" }
        if (fireAt <= now) return false
        queue.enqueue(
            name = workName(due.id),
            delayMillis = fireAt - now,
            data = ReminderData(
                id = due.id,
                kind = due.kind.name,
                date = due.date.toString(),
                literal = due.literal,
                source = ReminderSource.DUE,
                documentId = due.documentId.value,
            ),
        )
        store.setDueState(due.id, DueState.REMINDER_SET, fireAt, now)
        return true
    }

    /** Takes back a reminder: its work is cancelled and the date is a suggestion again. */
    suspend fun cancel(confirmation: UserConfirmation, due: DueRecord, now: Long) {
        require(confirmation.source == UserConfirmation.Source.TAP) { "a reminder is taken back by the person's tap" }
        queue.cancel(workName(due.id))
        store.setDueState(due.id, DueState.SUGGESTED, null, now)
    }

    /** Sets a reminder for a request at [fireAt]. The same rules as [schedule]. */
    suspend fun scheduleAction(confirmation: UserConfirmation, action: ActionRecord, fireAt: Long, now: Long): Boolean {
        require(confirmation.source == UserConfirmation.Source.TAP) { "a reminder needs the person's tap" }
        if (fireAt <= now) return false
        queue.enqueue(
            name = actionWorkName(action.id),
            delayMillis = fireAt - now,
            data = ReminderData(
                id = action.id,
                kind = "",
                date = "",
                literal = action.literal,
                source = ReminderSource.ACTION,
                documentId = action.documentId.value,
            ),
        )
        store.setActionState(action.id, DueState.REMINDER_SET, fireAt, now)
        return true
    }

    /** Takes back a request's reminder: its work is cancelled and the request is a suggestion again. */
    suspend fun cancelAction(confirmation: UserConfirmation, action: ActionRecord, now: Long) {
        require(confirmation.source == UserConfirmation.Source.TAP) { "a reminder is taken back by the person's tap" }
        queue.cancel(actionWorkName(action.id))
        store.setActionState(action.id, DueState.SUGGESTED, null, now)
    }

    companion object {
        /** The unique work name of a due date's reminder, so setting one again replaces it rather than adding a second. */
        fun workName(dueId: Long): String = "due-reminder-$dueId"

        /** The unique work name of a request's reminder. Its own namespace, because a request and a date can share an id. */
        fun actionWorkName(actionId: Long): String = "action-reminder-$actionId"
    }
}

/**
 * Shows a reminder's notification. The app's wording lives there, so this module needs no strings.
 *
 * Returns true only when the notification was really posted. With notifications switched off or not allowed for the app the
 * notifier returns false, and the reminder is not marked as fired (see [DueReminderWorker]).
 */
fun interface DueReminderNotifier {
    fun show(data: ReminderData): Boolean
}

/**
 * Fires one reminder: shows its notification (FR-AI-011). It runs when its delay has passed, without the app being open.
 *
 * Once shown, the reminder is marked [DueState.FIRED] in [store], so the list no longer reads "reminder set" and a second tap sets a
 * new one. When the notifier could not post it (notifications denied), the reminder is left as it was, still set, rather than
 * reported as fired that the person never saw. Without a [store] the state is left as it was.
 */
class DueReminderWorker(
    context: Context,
    params: WorkerParameters,
    private val notifier: DueReminderNotifier,
    private val store: ProactiveStore? = null,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, NO_ID)
        if (id == NO_ID) return Result.failure()
        val source = ReminderSource.entries.firstOrNull { it.name == inputData.getString(KEY_SOURCE) } ?: ReminderSource.DUE
        val posted = notifier.show(
            ReminderData(
                id = id,
                kind = inputData.getString(KEY_KIND).orEmpty(),
                date = inputData.getString(KEY_DATE).orEmpty(),
                literal = inputData.getString(KEY_LITERAL).orEmpty(),
                source = source,
                documentId = inputData.getString(KEY_DOCUMENT)?.takeIf { it.isNotEmpty() },
            ),
        )
        // Not posted: the person was not told, so the reminder keeps its state. No retry: with notifications switched off a retry
        // would only run again and fail again.
        if (!posted) return Result.success()
        val now = System.currentTimeMillis()
        if (source == ReminderSource.ACTION) {
            store?.setActionState(id, DueState.FIRED, reminderAt = null, now = now)
        } else {
            store?.setDueState(id, DueState.FIRED, reminderAt = null, now = now)
        }
        return Result.success()
    }

    companion object {
        const val KEY_ID = "due_id"
        const val KEY_SOURCE = "due_source"
        const val KEY_KIND = "due_kind"
        const val KEY_DATE = "due_date"
        const val KEY_LITERAL = "due_literal"
        const val KEY_DOCUMENT = "due_document"
        private const val NO_ID = -1L

        /** Joins the worker registry beside the other workers, with the notifier and, when the app gives one, the store the app supplies. */
        fun resolver(notifier: () -> DueReminderNotifier?, store: () -> ProactiveStore? = { null }): WorkerResolver =
            WorkerResolver { context, params ->
                notifier()?.let { DueReminderWorker(context, params, it, store()) }
            }
    }
}

/** The WorkManager queue for reminders: one unique job per due date or request, delayed until its time. */
class WorkManagerReminderQueue(private val context: Context) : ReminderQueue {
    override fun enqueue(name: String, delayMillis: Long, data: ReminderData) {
        val request = OneTimeWorkRequestBuilder<DueReminderWorker>()
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .setInputData(
                Data.Builder()
                    .putLong(DueReminderWorker.KEY_ID, data.id)
                    .putString(DueReminderWorker.KEY_SOURCE, data.source.name)
                    .putString(DueReminderWorker.KEY_KIND, data.kind)
                    .putString(DueReminderWorker.KEY_DATE, data.date)
                    .putString(DueReminderWorker.KEY_LITERAL, data.literal)
                    .putString(DueReminderWorker.KEY_DOCUMENT, data.documentId)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
    }

    override fun cancel(name: String) {
        WorkManager.getInstance(context).cancelUniqueWork(name)
    }
}
