// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.openscanner.core.security.KeystoreSecretVault

/**
 * The page Microsoft's sign-in sends the browser back to, `<scheme>://auth` (FR-SND-009).
 *
 * It records the reply through [MicrosoftRedirect] and closes at once; it shows nothing and makes no request. The
 * screen that opened the
 * browser finishes the sign-in when it is back in front.
 *
 * The vault is the app's [KeystoreSecretVault] with its default key and file, the same one the app graph provides: an
 * Activity started by
 * a browser has no graph to be injected from.
 */
class MicrosoftRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.dataString?.let { MicrosoftRedirect.record(it, KeystoreSecretVault(applicationContext)) }
        // When the app's own task is gone (the process was reclaimed while the browser was open), bring the app back
        // rather than leaving
        // the person in the browser.
        if (isTaskRoot) {
            packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
            }
        }
        finish()
    }
}
