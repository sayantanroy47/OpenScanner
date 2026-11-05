// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.share

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcelable

/**
 * "Save to phone" in the system share sheet (DF1-024).
 *
 * A chooser that shares one file gets an initial target: an explicit intent to the send feature's `SaveCopyActivity`, which asks where
 * to save and copies the bytes. It is an initial intent, not a `ACTION_CREATE_DOCUMENT`: the chooser starts a create-document intent
 * without taking its result, so the file would be created empty. The activity is ours and not exported; the chooser starts it as this
 * app, and the read grant on the shared file goes with it.
 *
 * The send feature owns that activity and depends on this module, not the other way round, so the activity is named here by its class
 * name. The send feature's test pins the name to the class.
 */
object SaveToPhone {
    /** The class name of the activity that saves a copy; it is not exported, and only the chooser's own target starts it. */
    const val ACTIVITY_CLASS_NAME = "app.openscanner.feature.sendto.impl.SaveCopyActivity"

    /** The MIME type the copy is saved as. */
    const val EXTRA_MIME = "app.openscanner.extra.SAVE_MIME"

    /** The name the copy is offered under. */
    const val EXTRA_NAME = "app.openscanner.extra.SAVE_NAME"

    /**
     * [chooser] with "Save to phone" offered first for the file at [uri]. [mimeType] and [displayName] describe the file, as the copy is
     * saved. The target is added on every Android version the app runs on.
     */
    fun withAction(chooser: Intent, context: Context, uri: Uri, mimeType: String, displayName: String): Intent {
        val save = Intent()
            .setComponent(ComponentName(context.packageName, ACTIVITY_CLASS_NAME))
            .setData(uri)
            .putExtra(EXTRA_MIME, mimeType)
            .putExtra(EXTRA_NAME, displayName)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The clip carries the URI too, so the read grant reaches the activity whichever way the system passes it on.
        save.clipData = ClipData.newRawUri(displayName, uri)
        return chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf<Parcelable>(save))
    }
}
