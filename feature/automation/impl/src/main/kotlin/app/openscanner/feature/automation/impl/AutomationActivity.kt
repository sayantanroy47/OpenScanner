// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import android.app.Activity
import android.os.Bundle

/**
 * The scan command (M7 7.5, decision D10): opens the camera, in the mode the caller named, and returns nothing.
 *
 * It has no screen. It is started by an automation app in the foreground, which is the only way a scan can start from outside the app
 * on modern Android, so it is an activity rather than a receiver. It is reached two ways: explicitly with the key in
 * `app.openscanner.extra.KEY`, or through [AutomationContract.PERMITTED_SCAN_ACTIVITY], an alias that requires the permission.
 */
class AutomationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        val service = (applicationContext as? AutomationHost)?.automationService
        if (incoming == null || service == null) {
            finish()
            return
        }
        val permissionEnforced = incoming.component?.className == AutomationContract.PERMITTED_SCAN_ACTIVITY
        service.submit(
            action = incoming.action,
            extras = IntentCommandExtras(incoming),
            permissionEnforced = permissionEnforced,
            scanOnly = true,
        ) { runOnUiThread { finish() } }
    }
}
