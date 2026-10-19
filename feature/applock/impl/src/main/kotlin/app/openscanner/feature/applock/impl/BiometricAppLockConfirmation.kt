// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import android.content.Context
import app.openscanner.feature.applock.api.AppLockConfirmation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The app lock's confirmation, asked with the strong-biometric prompt that [BiometricPrompting] already shows (FR-SEC-004).
 *
 * It is available when the lock is set (the stored switch says so) and a strong biometric is usable. The prompt runs over the
 * activity the caller's context belongs to; a context with no activity cannot show it, and the answer is then no.
 */
class BiometricAppLockConfirmation(
    /** True once the person has set a PIN, which is what makes an app lock exist (the stored switch, read on every check). */
    private val lockEnabled: () -> Boolean,
    private val biometricAvailable: () -> Boolean,
) : AppLockConfirmation {
    override suspend fun isAvailable(): Boolean = lockEnabled() && biometricAvailable()

    override suspend fun confirm(context: Context, title: String, subtitle: String, cancelText: String): Boolean {
        val activity = context.fragmentActivity() ?: return false
        return suspendCancellableCoroutine { continuation ->
            BiometricPrompting.show(
                activity = activity,
                title = title,
                subtitle = subtitle,
                cancelText = cancelText,
                onSuccess = { if (continuation.isActive) continuation.resume(true) },
                onStopped = { if (continuation.isActive) continuation.resume(false) },
            )
        }
    }
}
