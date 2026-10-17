// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import app.openscanner.core.domain.proactive.DueReminderNotifier
import app.openscanner.core.domain.proactive.ReminderData
import app.openscanner.core.domain.proactive.ReminderSource
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The notification a due-date reminder shows when its time comes (M6 6.3, FR-AI-011).
 *
 * It says what the date is, the date in the phone's own format, and the words it was read from, so the person can tell which
 * paper it is without opening the app. Tapping it opens the app; it does not mark anything done. Its own channel at default
 * importance, because a reminder is meant to be noticed, and it is only ever shown for a reminder the person set.
 */
class DueReminderNotifications(private val context: Context) : DueReminderNotifier {
    override fun show(data: ReminderData) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)
        val title = if (data.source == ReminderSource.ACTION) {
            context.getString(R.string.due_reminder_action_title)
        } else {
            val kind = kindLabel(data.kind)
            val date = data.date.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val dateText = date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault()))
                ?: data.date
            context.getString(R.string.due_reminder_title, kind, dateText)
        }
        val text = context.getString(R.string.due_reminder_text, data.literal)
        val contentIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
            PendingIntent.getActivity(
                context,
                data.id.toInt(),
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_reminder)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
        if (contentIntent != null) builder.setContentIntent(contentIntent)
        manager.notify(NOTIFICATION_TAG, data.id.toInt(), builder.build())
    }

    private fun kindLabel(kind: String): String = context.getString(
        when (kind) {
            "EXPIRY" -> R.string.due_reminder_kind_expiry
            "APPOINTMENT" -> R.string.due_reminder_kind_appointment
            "RENEWAL" -> R.string.due_reminder_kind_renewal
            else -> R.string.due_reminder_kind_due
        },
    )

    private fun ensureChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.due_reminder_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private companion object {
        const val CHANNEL = "due-reminders"
        const val NOTIFICATION_TAG = "due-reminder"
    }
}
