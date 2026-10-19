// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import app.openscanner.core.domain.pack.PackDownloadNotifier
import java.util.UUID

/**
 * The language-pack download in the notification shade (M1 1.9-05): the pack, how far it has got, and Cancel.
 *
 * Its own channel at low importance: it makes no sound and does not pop up, because the person started it a moment ago and
 * wants to see it, not to be interrupted by it.
 */
class PackNotifications(private val context: Context) : PackDownloadNotifier {
    override fun progress(workId: UUID, packId: String, fraction: Float?): ForegroundInfo {
        ensureChannel()
        val cancel = WorkManager.getInstance(context).createCancelPendingIntent(workId)
        val percent = fraction?.let { (it * PERCENT).toInt().coerceIn(0, PERCENT) }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(
                context.getString(R.string.pack_download_title, packId.replaceFirstChar { it.uppercase() }),
            )
            .setContentText(
                percent?.let { context.getString(R.string.pack_download_progress, it) }
                    ?: context.getString(R.string.pack_download_starting),
            )
            .setProgress(PERCENT, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(null, context.getString(R.string.pack_download_cancel), cancel).build(),
            )
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) != null) return
        val channel = NotificationChannel(
            CHANNEL,
            context.getString(R.string.pack_download_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL = "pack-downloads"
        const val NOTIFICATION_ID = 4101
        const val PERCENT = 100
    }
}
