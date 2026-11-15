// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import app.openscanner.core.domain.proactive.ReminderData
import app.openscanner.core.domain.proactive.ReminderSource
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The notification a reminder shows (FR-AI-011): on its own channel, saying what the date is and the words it was read from, and for a
 * request saying there is something to do with the line itself.
 */
@RunWith(RobolectricTestRunner::class)
// A plain Application: posting a notification needs nothing of the app's. Starting the real one here is the suspect for leaving Robolectric's
// native runtime half-loaded for the rest of the JVM, which broke every native-graphics test after it.
@Config(sdk = [android.os.Build.VERSION_CODES.O], application = android.app.Application::class)
class DueReminderNotificationsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(NotificationManager::class.java)

    private fun posted(): Notification = shadowOf(manager).allNotifications.single()

    @Test
    fun a_date_reminder_is_posted_on_the_due_date_channel_with_its_kind_and_date() {
        DueReminderNotifications(context).show(
            ReminderData(id = 7L, kind = "DUE", date = "2026-11-01", literal = "1 Nov 2026", source = ReminderSource.DUE),
        )

        val notification = posted()
        assertThat(notification.channelId).isEqualTo("due-reminders")
        assertThat(notification.extras.getString(Notification.EXTRA_TITLE)).contains("Due")
        assertThat(notification.extras.getString(Notification.EXTRA_TITLE)).contains("2026")
        assertThat(notification.extras.getString(Notification.EXTRA_TEXT)).contains("1 Nov 2026")
    }

    @Test
    fun the_channel_is_created_once_at_default_importance() {
        DueReminderNotifications(context).show(
            ReminderData(id = 7L, kind = "DUE", date = "2026-11-01", literal = "1 Nov 2026"),
        )

        val channel = manager.getNotificationChannel("due-reminders")
        assertThat(channel).isNotNull()
        assertThat(channel.importance).isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)
    }

    @Test
    fun a_request_reminder_says_there_is_something_to_do_and_quotes_the_line() {
        DueReminderNotifications(context).show(
            ReminderData(id = 8L, kind = "", date = "", literal = "Please sign and return the form", source = ReminderSource.ACTION),
        )

        val notification = posted()
        assertThat(notification.extras.getString(Notification.EXTRA_TITLE)).isEqualTo("Something to do")
        assertThat(notification.extras.getString(Notification.EXTRA_TEXT)).contains("Please sign and return the form")
    }

    @Test
    fun a_kind_this_build_does_not_name_falls_back_to_due() {
        DueReminderNotifications(context).show(
            ReminderData(id = 9L, kind = "NOT_A_KIND", date = "2026-11-01", literal = "x"),
        )

        assertThat(posted().extras.getString(Notification.EXTRA_TITLE)).contains("Due")
    }

    @Test
    fun show_reports_that_the_reminder_was_posted_so_the_worker_can_keep_it_set_when_it_was_not() {
        val posted = DueReminderNotifications(context).show(
            ReminderData(id = 11L, kind = "DUE", date = "2026-11-01", literal = "1 Nov 2026"),
        )

        assertThat(posted).isTrue()
    }

    @Test
    fun a_tap_on_a_reminder_opens_its_document_not_the_library() {
        DueReminderNotifications(context).show(
            ReminderData(id = 10L, kind = "DUE", date = "2026-11-01", literal = "1 Nov 2026", documentId = "doc-42"),
        )

        val tapped = shadowOf(posted().contentIntent).savedIntent
        assertThat(tapped.action).isEqualTo(LaunchRoutes.ACTION_OPEN)
        assertThat(tapped.getStringExtra(LaunchRoutes.EXTRA_DOCUMENT)).isEqualTo("doc-42")
    }
}
