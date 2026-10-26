// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo

/**
 * The scheduled backup in the notification shade (FR-SND-013): a quiet progress line while it runs, and one notification when
 * it fails, which says why and opens the app. A backup that works says nothing; Settings shows when it last ran.
 *
 * Its own channels, so the person can silence backups without silencing sends (the same pattern as `UploadNotifications`).
 */
class BackupNotifications(private val context: Context) {
    /** The foreground notice while a backup runs; [percent] is null until the size is known. */
    @SuppressLint("SpecifyForegroundServiceType") // Pre-Q branch has no service type; the Q+ branch sets DATA_SYNC.
    fun progress(percent: Int?): ForegroundInfo {
        ensureChannels()
        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(context.getString(R.string.os_feature_backup_impl_notify_running))
            .setProgress(PERCENT, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(PROGRESS_ID, notification)
        }
    }

    /** Posts why the scheduled backup failed, when the system lets the app post. */
    @SuppressLint("MissingPermission")
    fun failed(reason: String) {
        if (!canPost()) return
        ensureChannels()
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(context.getString(R.string.os_feature_backup_impl_notify_failed))
            .setContentText(context.getString(BackupWords.reason(reason)))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        NotificationManagerCompat.from(context).notify(FAILED_ID, notification)
    }

    private fun canPost(): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun openApp(): PendingIntent? {
        val launch: Intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        return PendingIntent.getActivity(context, REQUEST_OPEN, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun ensureChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_PROGRESS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PROGRESS,
                    context.getString(R.string.os_feature_backup_impl_notify_channel_progress),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        if (manager.getNotificationChannel(CHANNEL_RESULTS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_RESULTS,
                    context.getString(R.string.os_feature_backup_impl_notify_channel_results),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
    }

    companion object {
        const val CHANNEL_PROGRESS = "backup-progress"
        const val CHANNEL_RESULTS = "backup-results"

        /** Past the sends' result ids (4300 to 14299) and the pack download's (4101), so no other notice replaces a backup's. */
        const val PROGRESS_ID = 15_100
        const val FAILED_ID = 15_101
        private const val REQUEST_OPEN = 47
        private const val PERCENT = 100
    }
}
