// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * A background task that failed and that the person should hear about (A9c-X03).
 *
 * [tag] names the place that failed (`history.restore`, `kit.save`): a short fixed name, never a title, a path or a word from a page.
 * [kind] is the exception's class, the same thing the log keeps. Neither carries the exception's message.
 */
data class FailureNotice(val tag: String, val kind: String)

/**
 * The one channel a failed background task reports into. The application shell collects [notices] and shows a short message, so a
 * failed save is said out loud rather than ending the app or disappearing.
 *
 * Notices wait in a buffer until they are collected, so one raised while a screen is being rebuilt is still shown. The buffer holds
 * [CAPACITY] notices; a burst past that is dropped, and the log still has every one.
 */
object FailureNotices {
    const val CAPACITY: Int = 32

    private val pending = Channel<FailureNotice>(CAPACITY)

    /** Every notice reported so far that has not been collected yet, as they come. A single collector takes each one once. */
    val notices: Flow<FailureNotice> = pending.receiveAsFlow()

    /** Records [failure] from [tag]: the log gets the class and the place, and the shell gets a notice. Never throws. */
    fun report(tag: String, failure: Throwable) {
        OsLog.e(tag, "A background task failed", failure)
        pending.trySend(FailureNotice(tag = tag, kind = failure.javaClass.simpleName))
    }
}

/**
 * The handler that reports an uncaught failure of a coroutine launched with it, instead of letting it reach the thread's handler (which
 * ends the app). It takes effect only in a scope whose job is a supervisor, as a ViewModel's `viewModelScope` is: there a failed child
 * is handed to its own handler and the other children and the scope carry on. Cancellation is never passed to a handler.
 */
fun safeLaunchHandler(tag: String): CoroutineExceptionHandler = CoroutineExceptionHandler { _, failure ->
    FailureNotices.report(tag, failure)
}

/**
 * Launches [block] in this scope with [safeLaunchHandler] for [tag]: a repository write that throws is reported as a [FailureNotice]
 * and the app keeps running (A9c-X03). Use it for every launch that writes to storage and is not already wrapped in `try`.
 *
 * Only failures of the launched coroutine itself are caught. A `Deferred` from `async` is not covered: its failure surfaces at `await`.
 */
fun CoroutineScope.launchSafely(tag: String, block: suspend CoroutineScope.() -> Unit): Job =
    launch(safeLaunchHandler(tag), block = block)
