// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

import android.content.Context
import android.os.Build
import android.os.UserManager

/**
 * Whether this app runs inside a work profile that an organisation manages (FR-INT-005).
 *
 * On API 30 and later this is `UserManager.isManagedProfile()`, which the platform documents as public. The check is not made through
 * reflection, and no system permission is asked for. Below API 30 the platform has no public way to ask this, so the answer is false
 * there; on those versions the managed configuration ([ManagedConfig.isAnySet]) is the only signal, which is why the Settings section
 * shows on either.
 *
 * The work profile is not an enforcement point of its own. A managed profile is the organisation's device, and its administrator sets
 * the restrictions the rest of this module reads. This check only tells the person which it is, so the app does not present itself as
 * the person's own.
 */
object WorkProfile {
    /** True when this app runs in a managed profile. False on API 29 and earlier, and when the system service is missing. */
    fun isManaged(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val userManager = context.getSystemService(UserManager::class.java) ?: return false
        return userManager.isManagedProfile()
    }
}
