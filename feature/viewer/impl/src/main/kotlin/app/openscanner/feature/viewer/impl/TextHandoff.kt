// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** An app on this phone that takes a piece of text through the system's text action (M3 3.2, FR-VWR-005: define, translate). */
data class TextHandler(
    /** The name the handler gives itself in its own menu, such as "Translate" or a dictionary's name. */
    val label: String,
    val packageName: String,
    val className: String,
)

/**
 * Hands selected text to the apps the person has installed for it, through the platform's `PROCESS_TEXT` action (M3 3.2).
 *
 * This is how define and translate are offered: the app that defines or translates is the one the person already has, it works
 * offline if it does, and OpenScanner bundles no dictionary or translation model. The text is sent read-only, so the receiving app
 * cannot change the selection. Nothing is sent over the network by OpenScanner itself.
 */
object TextHandoff {
    /** The `PROCESS_TEXT` intent for [text]: plain text, read-only. The handlers are queried with this same intent. */
    fun intentFor(text: String): Intent = Intent(Intent.ACTION_PROCESS_TEXT)
        .setType(PLAIN_TEXT)
        .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
        .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)

    /** The apps that take [text] through the action, by the label they show, sorted by that label. Empty when none is installed. */
    fun handlers(packageManager: PackageManager, text: String): List<TextHandler> =
        packageManager.queryIntentActivities(intentFor(text), PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { info ->
                val activity = info.activityInfo ?: return@mapNotNull null
                TextHandler(
                    label = info.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() } ?: activity.packageName,
                    packageName = activity.packageName,
                    className = activity.name,
                )
            }
            .sortedBy { it.label.lowercase() }

    /** Opens [handler] with [text]. False when it is no longer installed or will not take the text. */
    fun launch(context: Context, handler: TextHandler, text: String): Boolean {
        val intent = intentFor(text)
            .setClassName(handler.packageName, handler.className)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (missing: ActivityNotFoundException) {
            false
        }
    }

    private const val PLAIN_TEXT = "text/plain"
}
