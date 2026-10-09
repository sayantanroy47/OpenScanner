// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/**
 * The launcher shortcuts the app changes at run time, and the optional launcher icon (M1 1.13-01).
 *
 * The static shortcuts (one per mode) are in `res/xml/shortcuts.xml`. This is the part that cannot be static: "Continue
 * <last document>" names a document, so it is published when the last document changes; and the second launcher icon is a
 * component the person switches on and off.
 */
object ScanShortcuts {
    private const val CONTINUE_ID = "continue_last"

    /** Offers "Continue [title]" on the launcher, or withdraws it when there is no document to continue ([documentId] null). */
    fun publishContinue(context: Context, documentId: String?, title: String?, id: String = CONTINUE_ID) {
        if (documentId == null || title.isNullOrBlank()) {
            ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(id))
            return
        }
        val shortcut = ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(context.getString(R.string.shortcut_continue_short, title))
            .setLongLabel(context.getString(R.string.shortcut_continue_long, title))
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(LaunchRoutes.scanIntent(context.packageName, documentId = documentId))
            .setRank(0)
            .build()
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, shortcut) }
    }

    private fun alias(context: Context) = ComponentName(context.packageName, LaunchRoutes.SCAN_ALIAS)

    /** True when the second launcher icon is on. */
    fun isScanIconEnabled(context: Context): Boolean =
        context.packageManager.getComponentEnabledSetting(alias(context)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Switches the second launcher icon on or off; the launcher shows the change after a moment. */
    fun setScanIconEnabled(context: Context, enabled: Boolean) {
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        context.packageManager.setComponentEnabledSetting(alias(context), state, PackageManager.DONT_KILL_APP)
    }
}
