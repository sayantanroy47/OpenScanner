// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.app.OpenScannerApplication
import app.openscanner.app.rememberGlassPolicy
import app.openscanner.app.shell.OpenScannerShell
import app.openscanner.core.datastore.appearance.AppearanceSettings
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.ReturnRoute
import app.openscanner.core.navigation.rememberAppBackStack
import app.openscanner.core.ui.keyboard.LocalShortcutDispatcher
import app.openscanner.core.ui.keyboard.ShortcutRouter
import app.openscanner.feature.camera.contract.ScanIntents

/**
  * The scanner as a service to other apps (M1 1.13-05, FR-INT-001): they send an intent, the person scans, and what
  * comes back is a file the caller can read.
 *
  * It runs the app's own camera and review screens on a back stack of its own, so the person sees the scanner they know
  * - and then, instead of landing in the library, a sheet that says what is about to be sent and to whom. It answers
  * three intents ([ScanIntentRequest.Kind]); anything else finishes at once with `RESULT_CANCELED`.
 *
  * The caller is shown by name so the person knows where the scan is going, and **nothing is returned until they
  * confirm**: a caller cannot read a scan out of the app by starting this activity.
 */
class ScanForResultActivity : ComponentActivity() {
    private var request: ScanIntentRequest? = null

    /**
     * The hardware shortcuts (FR-UX-008), routed the same way as the library's activity; a root screen never closes on
     * Escape.
     */
    private val shortcuts = ShortcutRouter(
        canGoBack = { (application as OpenScannerApplication).container.navigator.canGoBack },
        back = { onBackPressedDispatcher.onBackPressed() },
    )

    /** The name of the app that started this, for the return screen. */
    var callerLabel: String? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as OpenScannerApplication).container
        val asked = ScanIntentRequest.from(intent)
        if (asked == null) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        request = asked
        container.scanRequests.request = asked
        callerLabel = labelOf(callingPackage ?: referrer?.host)

        val appearance = container.settingsStoreFactory.create(
            name = "appearance",
            serializer = AppearanceSettings.serializer(),
            default = AppearanceSettings.Default,
        )
        setContent {
            val backStack = rememberAppBackStack(CameraRoute(modeId = asked.mode, oneDocument = true))
            val settings by appearance.flow.collectAsStateWithLifecycle(initialValue = AppearanceSettings.Default)
            OpenScannerTheme(
                themeMode = ThemeMode.fromId(settings.themeMode),
                themeFamily = settings.themeFamily,
                glassTier = rememberGlassPolicy(
                    preference = settings.glassTier,
                    liteTier = container.tierPolicy.frostedGlassOnly,
                ).resolve(),
                reduceMotion = settings.reduceMotion,
            ) {
                CompositionLocalProvider(LocalShortcutDispatcher provides shortcuts.dispatcher) {
                    OpenScannerShell(
                        container = container,
                        backStack = backStack,
                        modifier = Modifier.fillMaxSize(),
                        showDock = false,
                    )
                }
                // The review screen ends by opening the document; here that means "the scan is done, send it".
                LaunchedEffect(container.navigator.current) {
                    when (val current = container.navigator.current) {
                        is DocumentRoute -> container.navigator.replaceAll(ReturnRoute(current.documentId))

                        // Leaving the camera without scanning anything is leaving the whole request.
                        LibraryRoute -> cancel()

                        else -> Unit
                    }
                }
            }
        }
    }

    /** Hands [answer] to the caller and closes. */
    fun finishWith(answer: Intent) {
        setResult(Activity.RESULT_OK, answer)
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        shortcuts.onKeyDown(keyCode, event) || super.onKeyDown(keyCode, event)

    /** Closes without sending anything. */
    fun cancel() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    override fun onDestroy() {
        // Only the activity that put the request there takes it away: a second request may already have replaced it.
        val holder = (application as OpenScannerApplication).container.scanRequests
        if (isFinishing && holder.request === request) holder.request = null
        super.onDestroy()
    }

    private fun labelOf(packageName: String?): String? = packageName?.let { name ->
        runCatching {
            val info = packageManager.getApplicationInfo(name, PackageManager.GET_META_DATA)
            packageManager.getApplicationLabel(info).toString()
        }.getOrNull()
    }

    companion object {
        /** Used by tests and by the caller helper to name the activity without a reference to the class. */
        const val NAME = "app.openscanner.app.result.ScanForResultActivity"
        val ACTIONS = listOf(ScanIntents.ACTION_SCAN)
    }
}
