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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.app.OpenScannerApplication
import app.openscanner.app.rememberGlassPolicy
import app.openscanner.app.shell.OpenScannerShell
import app.openscanner.app.systemAnimatorScale
import app.openscanner.core.datastore.appearance.AppearanceSettings
import app.openscanner.core.designsystem.theme.LocalHapticsEnabled
import app.openscanner.core.designsystem.theme.MotionTokens
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.ReturnRoute
import app.openscanner.core.navigation.rememberAppBackStack
import app.openscanner.core.ui.keyboard.LocalShortcutDispatcher
import app.openscanner.core.ui.keyboard.ShortcutRouter
import app.openscanner.feature.applock.impl.WindowSecurityEffect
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
    /**
     * The request this activity is answering. Each request has its own activity, so the return sheet reads it from here rather than
     * from the shared holder, which another request may have replaced.
     */
    var request: ScanIntentRequest? = null
        private set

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
        val asked = ScanIntentRequest.from(intent, ownProviderAuthorities())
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
            // The system's "Remove animations" counts as reduce motion here too, as it does in MainActivity (WCAG 2.3.3).
            val animatorScale = remember { systemAnimatorScale(this@ScanForResultActivity) }
            // The scan is a picture of the person's documents, so this window keeps the lock's screenshot rules and an
            // organisation's secure-screen requirement, as MainActivity's does (FR-SEC-004, FR-SEC-006, M7 7.6).
            val security by container.appLockController.securitySettings.collectAsStateWithLifecycle()
            val policy by container.enterprisePolicy.collectAsStateWithLifecycle()
            WindowSecurityEffect(security.copy(blockScreenshots = security.blockScreenshots || policy.secureScreenRequired))
            OpenScannerTheme(
                themeMode = ThemeMode.fromId(settings.themeMode),
                themeFamily = settings.themeFamily,
                glassTier = rememberGlassPolicy(
                    preference = settings.glassTier,
                    liteTier = container.tierPolicy.frostedGlassOnly,
                ).resolve(),
                reduceMotion = MotionTokens.reduceMotionRequested(settings.reduceMotion, animatorScale),
            ) {
                // The bar icons follow the app's theme, as MainActivity's do: a person who picked Dark on a light phone would
                // otherwise get dark icons on the dark paper, and the clock would disappear.
                val darkTheme = OsTheme.spec.dark
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !darkTheme
                        isAppearanceLightNavigationBars = !darkTheme
                    }
                }
                CompositionLocalProvider(
                    LocalShortcutDispatcher provides shortcuts.dispatcher,
                    LocalHapticsEnabled provides settings.hapticsEnabled,
                ) {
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

    /**
     * The content authorities of this app's own providers, read from the package rather than listed by hand, so a provider
     * added later is covered too. A caller's output must never name one of them (see [ScanIntentRequest.from]).
     */
    @Suppress("DEPRECATION")
    private fun ownProviderAuthorities(): Set<String> = runCatching {
        packageManager.getPackageInfo(packageName, PackageManager.GET_PROVIDERS)
            .providers?.toList().orEmpty()
            .flatMap { provider -> provider.authority.orEmpty().split(';') }
            .toSet()
    }.getOrDefault(emptySet())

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
