// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

/**
 * A failed background write is reported and the scope it ran in carries on (A9c-X03).
 *
 * The notice collector runs unconfined: `advanceUntilIdle` does not run the tasks of `backgroundScope`, so a collector on the test
 * dispatcher would never start and would collect nothing.
 */
class SafeLaunchTest {
    @Test
    fun a_failing_write_is_reported_and_the_scope_and_its_other_tasks_carry_on() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val received = mutableListOf<FailureNotice>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            FailureNotices.notices.collect { received += it }
        }
        var survivorRan = false

        scope.launchSafely("history.restore") { throw IOException("No space left on device") }
        scope.launchSafely("kit.save") { survivorRan = true }
        advanceUntilIdle()

        assertThat(scope.isActive).isTrue()
        assertThat(survivorRan).isTrue()
        assertThat(received).containsExactly(FailureNotice(tag = "history.restore", kind = "IOException"))
        collector.cancel()
    }

    @Test
    fun the_notice_holds_the_place_and_the_class_and_never_the_message() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val received = mutableListOf<FailureNotice>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            FailureNotices.notices.collect { received += it }
        }

        scope.launchSafely("person.save") { throw IOException("/storage/emulated/0/Passport John Smith.pdf") }
        advanceUntilIdle()

        assertThat(received).containsExactly(FailureNotice(tag = "person.save", kind = "IOException"))
        assertThat(received.single().toString()).doesNotContain("Passport")
        collector.cancel()
    }

    @Test
    fun a_cancelled_task_is_not_a_failure_and_is_not_reported() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val received = mutableListOf<FailureNotice>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            FailureNotices.notices.collect { received += it }
        }

        val job = scope.launchSafely("notes.purge") { delay(10_000) }
        runCurrent()
        job.cancel()
        advanceUntilIdle()

        assertThat(received).isEmpty()
        collector.cancel()
    }
}
