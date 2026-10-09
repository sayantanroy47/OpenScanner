// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.datastore.appearance.AppearanceSettings
import app.openscanner.core.designsystem.theme.GlassPolicy
import app.openscanner.core.designsystem.theme.GlassTierPreference
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.navigation.ImportRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.rememberAppBackStack

/**
 * The single activity (ARD 6).
 *
 * It installs the splash screen, goes edge-to-edge, resolves the theme from the user's appearance
 * settings plus the device state, and hosts the navigation display. Nothing else: screens are
 * contributed by their features.
 */
class MainActivity : ComponentActivity() {
    /** The import to show progress for, when the app was opened by the share target (M1 1.12-05); consumed once. */
    private var pendingImport by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingImport = importIn(intent)
    }

    private fun importIn(intent: Intent?): String? =
        if (intent?.action == ACTION_IMPORT_PROGRESS) intent.getStringExtra(EXTRA_WORK_ID) ?: "" else null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Must run before super.onCreate so the splash covers the first frame.
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val container = (application as OpenScannerApplication).container
        if (savedInstanceState == null) pendingImport = importIn(intent)
        val appearance = container.settingsStoreFactory.create(
            name = "appearance",
            serializer = AppearanceSettings.serializer(),
            default = AppearanceSettings.Default,
        )

        setContent {
            val settings by appearance.flow
                .collectAsStateWithLifecycle(initialValue = AppearanceSettings.Default)
            val glassPolicy = rememberGlassPolicy(preference = settings.glassTier)

            OpenScannerTheme(
                themeMode = ThemeMode.fromId(settings.themeMode),
                themeFamily = settings.themeFamily,
                glassTier = glassPolicy.resolve(),
                reduceMotion = settings.reduceMotion,
            ) {
                OpenScannerApp(container = container, modifier = Modifier.fillMaxSize())
                // The share target hands over an import that is already running; the screen for it opens once, on top.
                androidx.compose.runtime.LaunchedEffect(pendingImport) {
                    val work = pendingImport ?: return@LaunchedEffect
                    pendingImport = null
                    container.navigator.goTo(ImportRoute(workId = work.ifBlank { null }))
                }
            }
        }
    }

    companion object {
        /** Set by [ImportActivity] when it has queued an import and wants the app to show it. */
        const val ACTION_IMPORT_PROGRESS = "app.openscanner.action.IMPORT_PROGRESS"
        const val EXTRA_WORK_ID = "app.openscanner.extra.WORK_ID"
    }
}

/**
 * Reads the device state that limits the glass tier (ADR-0011, FR-UX-018).
 *
 * Battery saver and the low-RAM flag are watched live, because both can change while the app runs
 * and both must lower the tier immediately. The user's own setting can lower the tier further but
 * never raise it above what the device supports.
 */
@Composable
private fun rememberGlassPolicy(preference: String): GlassPolicy {
    val context = LocalContext.current
    val powerManager = remember(context) {
        context.getSystemService(Context.POWER_SERVICE) as PowerManager
    }
    val activityManager = remember(context) {
        context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    }
    var batterySaver by remember { mutableStateOf(powerManager.isPowerSaveMode) }

    DisposableEffect(context, powerManager) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                batterySaver = powerManager.isPowerSaveMode
            }
        }
        context.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    return GlassPolicy(
        apiLevel = Build.VERSION.SDK_INT,
        batterySaver = batterySaver,
        reducedTransparency = reducedTransparencyEnabled(context),
        lowRamDevice = activityManager.isLowRamDevice,
        userPreference = GlassTierPreference.fromId(preference),
    )
}

/**
 * True when the user turned animations off entirely.
 *
 * Android has no public "remove transparency" flag for apps, so a zero animator duration scale is
 * the closest system-wide signal that the user wants less visual effect (FR-UX-001, FR-UX-018).
 */
private fun reducedTransparencyEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

/** The app's entry composable: the navigation host with the shell around it. */
@Composable
private fun OpenScannerApp(container: AppContainer, modifier: Modifier = Modifier) {
    val backStack = rememberAppBackStack(LibraryRoute)
    app.openscanner.app.shell.OpenScannerShell(
        container = container,
        backStack = backStack,
        modifier = modifier,
    )
}
