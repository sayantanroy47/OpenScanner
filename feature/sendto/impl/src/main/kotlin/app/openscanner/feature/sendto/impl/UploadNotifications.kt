// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import app.openscanner.core.navigation.SendingLaunch

/**
 * The sends in the notification shade (phase 2.4, FR-SND-007): a quiet line while a file is going, and one line when it has
 * arrived or needs the person.
 *
 * Progress is one notification that is updated in place, at low importance, with no sound, because the person started the send
 * and wants to see it, not be interrupted by it. A result is a normal notification of its own, so it can be read later. Both open
 * the Sending list. The app posts a result only when the system lets it: on API 33 and later that is the person's permission.
 */
class UploadNotifications(private val context: Context) {
    /** The foreground notice for a send in progress, for WorkManager to hold while the file goes. */
    @SuppressLint("SpecifyForegroundServiceType") // Pre-Q branch has no service type; the Q+ branch sets DATA_SYNC.
    fun progress(notice: UploadNotice.Sending): ForegroundInfo {
        ensureChannels()
        val text = notice.percent?.let {
            context.getString(R.string.os_feature_sendto_impl_notify_sending_percent, notice.destination, it)
        } ?: context.getString(R.string.os_feature_sendto_impl_notify_sending_text, notice.destination)
        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(context.getString(R.string.os_feature_sendto_impl_notify_sending, notice.name))
            .setContentText(text)
            .setProgress(UploadNotice.PERCENT, notice.percent ?: 0, notice.percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openSending())
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(PROGRESS_ID, notification)
        }
    }

    /**
     * Posts the result of the send [jobId] when [notice] says one is needed. Nothing is posted for a send in progress, for a
     * cancelled one, or when the system does not allow notifications to this app.
     */
    @SuppressLint("MissingPermission")
    fun post(jobId: Long, notice: UploadNotice?) {
        if (notice == null || notice is UploadNotice.Sending || !canPost()) return
        ensureChannels()
        val (title, text, icon) = when (notice) {
            is UploadNotice.Sent -> Triple(
                context.getString(R.string.os_feature_sendto_impl_notify_sent, notice.destination),
                notice.name,
                android.R.drawable.stat_sys_upload_done,
            )

            is UploadNotice.NeedsAttention -> if (notice.signIn) {
                Triple(
                    context.getString(R.string.os_feature_sendto_impl_notify_sign_in, notice.destination),
                    context.getString(R.string.os_feature_sendto_impl_notify_sign_in_text, notice.name),
                    android.R.drawable.stat_notify_error,
                )
            } else {
                Triple(
                    context.getString(R.string.os_feature_sendto_impl_notify_failed, notice.name),
                    context.getString(R.string.os_feature_sendto_impl_notify_failed_text, notice.destination),
                    android.R.drawable.stat_notify_error,
                )
            }

            is UploadNotice.Sending -> return
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openSending())
            .build()
        NotificationManagerCompat.from(context).notify(resultIdFor(jobId), notification)
    }

    /** True when this app may post notifications right now: the permission is granted (API 33 and later) and the person has not turned them off. */
    fun canPost(): Boolean {
        val granted = Build.VERSION.SDK_INT < NotificationPermission.RUNTIME_FROM_API ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun openSending(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN,
        SendingLaunch.intent(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun ensureChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_PROGRESS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PROGRESS,
                    context.getString(R.string.os_feature_sendto_impl_notify_channel_progress),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = context.getString(R.string.os_feature_sendto_impl_notify_channel_progress_desc) },
            )
        }
        if (manager.getNotificationChannel(CHANNEL_RESULTS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_RESULTS,
                    context.getString(R.string.os_feature_sendto_impl_notify_channel_results),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = context.getString(R.string.os_feature_sendto_impl_notify_channel_results_desc) },
            )
        }
    }

    companion object {
        const val CHANNEL_PROGRESS = "uploads-progress"
        const val CHANNEL_RESULTS = "uploads-results"

        /** One progress notification for the sends in flight: the newest one updates it. Distinct from the pack download's. */
        const val PROGRESS_ID = 4200

        private const val RESULT_BASE = 4300
        private const val RESULT_SPAN = 10_000L
        private const val REQUEST_OPEN = 0

        /** A result's notification id, one per send, so a later result does not replace an earlier one still unread. */
        fun resultIdFor(jobId: Long): Int = RESULT_BASE + (jobId % RESULT_SPAN).toInt()
    }
}
