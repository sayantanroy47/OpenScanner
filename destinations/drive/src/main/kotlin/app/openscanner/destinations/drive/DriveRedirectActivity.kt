// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.openscanner.core.security.KeystoreSecretVault

/**
 * The page Google's consent screen sends the browser back to (FR-SND-006).
 *
 * It records the reply through [DriveRedirect] and closes at once; it shows nothing and makes no request. The screen
 * that opened the browser finishes the sign-in with `DriveDestination.finishConnect` when it is back in front.
 *
 * The vault is the app's [KeystoreSecretVault] with its default key and file, the same one the app graph provides: an
 * Activity started by a browser has no graph to be injected from.
 */
class DriveRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.dataString?.let { DriveRedirect.record(it, KeystoreSecretVault(applicationContext)) }
        // When the app's own task is gone (the process was reclaimed while the browser was open), bring the app back
        // rather than leaving the person in the browser.
        if (isTaskRoot) {
            packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
            }
        }
        finish()
    }
}
