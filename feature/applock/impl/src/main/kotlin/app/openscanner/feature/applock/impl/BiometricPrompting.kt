// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * A function that opens the biometric prompt for this screen, calling [onSuccess] when the person passes it.
 *
 * Does nothing when the composition is not hosted by a [FragmentActivity], which the app's activity always is.
 */
@Composable
fun rememberBiometricPrompt(onSuccess: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val title = stringResource(R.string.os_feature_applock_impl_biometric_prompt_title)
    val subtitle = stringResource(R.string.os_feature_applock_impl_biometric_prompt_subtitle)
    val cancel = stringResource(R.string.os_feature_applock_impl_biometric_prompt_use_pin)
    val latestSuccess by rememberUpdatedState(onSuccess)
    return remember(context, title, subtitle, cancel) {
        {
            context.fragmentActivity()?.let { activity ->
                BiometricPrompting.show(
                    activity = activity,
                    title = title,
                    subtitle = subtitle,
                    cancelText = cancel,
                    onSuccess = { latestSuccess() },
                    onStopped = {},
                )
            }
        }
    }
}

/** The [FragmentActivity] this context belongs to, or null. The biometric prompt needs one, and the app's activity is one. */
fun Context.fragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is android.content.ContextWrapper -> baseContext.fragmentActivity()
    else -> null
}

/**
 * The system biometric prompt, for unlocking and for confirming a change (FR-SEC-004).
 *
 * It asks for a **strong** biometric only. The device's own PIN, pattern or password is not offered as an alternative,
 * because the app PIN is the fallback, and a second fallback would be a second way in that the app does not control.
 */
object BiometricPrompting {
    /** True when a strong biometric is enrolled and usable now. */
    fun canUse(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /**
     * Shows the prompt over [activity]. [onSuccess] runs once the person is authenticated; [onStopped] runs when they cancel,
     * when the prompt gives up, or when it cannot be shown. A single failed reading is not reported: the prompt stays up for
     * another try.
     */
    fun show(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        cancelText: String,
        onSuccess: () -> Unit,
        onStopped: () -> Unit,
    ) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onStopped()
            }
        }
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setNegativeButtonText(cancelText)
            .build()
        prompt.authenticate(info)
    }
}
