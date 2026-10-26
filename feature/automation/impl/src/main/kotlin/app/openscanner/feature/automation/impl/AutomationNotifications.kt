// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo

/**
 * The quiet notice an automation export shows while it runs as a foreground job. An export that finishes says nothing here; the
 * reply to the app that asked is the result. Its own channel, so the person can silence automation exports without
 * silencing sends or backups (the same pattern as `BackupNotifications`).
 */
internal class AutomationNotifications(private val context: Context) {
    /** The foreground notice for one running export. */
    @SuppressLint("SpecifyForegroundServiceType") // Pre-Q branch has no service type; the Q+ branch sets DATA_SYNC.
    fun exporting(): ForegroundInfo {
        ensureChannel()
        val notification = NotificationCompat.Builder(context, CHANNEL_EXPORT)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(context.getString(R.string.os_feature_automation_impl_notify_exporting))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(EXPORT_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(EXPORT_ID, notification)
        }
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_EXPORT) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_EXPORT,
                    context.getString(R.string.os_feature_automation_impl_notify_channel_export),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    companion object {
        const val CHANNEL_EXPORT = "automation-export"

        /** Past the other notices' ids (the sends' 4300 to 14299, the backup's 15100 and 15101), so none replaces an export's. */
        const val EXPORT_ID = 16_200
    }
}
