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
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.common.CrashConsent
import app.openscanner.core.common.CrashReporter
import app.openscanner.core.datastore.appearance.AppearanceSettings
import app.openscanner.core.datastore.onboarding.OnboardingSettings
import app.openscanner.core.designsystem.theme.GlassPolicy
import app.openscanner.core.designsystem.theme.GlassTierPreference
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.CrashReportRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.OnboardingRoute
import app.openscanner.core.navigation.rememberAppBackStack
import app.openscanner.core.ui.KeyEventDispatcher
import app.openscanner.core.ui.LocalKeyEventDispatcher
import app.openscanner.feature.applock.impl.WindowSecurityEffect
import app.openscanner.core.ui.keyboard.LocalShortcutDispatcher
import app.openscanner.core.ui.keyboard.ShortcutRouter

/**
 * The single activity (ARD 6).
 *
 * It installs the splash screen, goes edge-to-edge, resolves the theme from the user's appearance
 * settings plus the device state, and hosts the navigation display. Nothing else: screens are
 * contributed by their features.
 */
class MainActivity : FragmentActivity() {
    /** Where the app was asked to open, by the share target, a shortcut, the tile or the home-screen icon; consumed once. */
    private var pendingRoute by mutableStateOf<NavKey?>(null)

    /** The volume keys and the like, offered to the screen that wants them (M1 1.13-04). */
    private val keys = KeyEventDispatcher()

    /**
     * The hardware shortcuts (FR-UX-008): the screens that claim them answer; the routing is shared with
     * ScanForResultActivity.
     */
    private val shortcuts = ShortcutRouter(
        canGoBack = { (application as OpenScannerApplication).container.navigator.canGoBack },
        back = { onBackPressedDispatcher.onBackPressed() },
    )

    /** True when a crash report is waiting that the person has not been shown, and they still allow reports. */
    private fun crashReportToOffer(): Boolean =
        CrashConsent.isOn(this) &&
            CrashReporter(CrashReporter.directoryOf(this), consent = { true }, describe = { emptyList() }).pending() !=
            null

    /**
     * False until the first-run flag has been read, so the splash covers the wait and the library is not shown and then
     * replaced.
     */
    @Volatile
    private var firstRunKnown = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingRoute = LaunchRoutes.routeFor(intent)
    }

    /**
     * A hardware key reaches the activity only when the focused view did not use it, so a text field keeps its own
     * Backspace and Ctrl+A. The chords are then offered to the screens that claim them (FR-UX-008).
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event?.repeatCount == 0 && keys.dispatch(keyCode)) return true
        if (shortcuts.onKeyDown(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    /**
      * The list the system shows for Meta+/ (Ctrl+/ on ChromeOS and DeX) under "Keyboard shortcuts" (FR-UX-008). The
      * chords are the ones answered by the shell and by [ShortcutRouter]; a chord listed here and not answered would be
      * a lie.
     */
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        data += KeyboardShortcutGroup(
            getString(R.string.shortcut_group_title),
            listOf(
                KeyboardShortcutInfo(getString(R.string.shortcut_search), KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.shortcut_new_scan), KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.shortcut_library), KeyEvent.KEYCODE_1, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(
                    getString(R.string.shortcut_settings),
                    KeyEvent.KEYCODE_COMMA,
                    KeyEvent.META_CTRL_ON,
                ),
                KeyboardShortcutInfo(getString(R.string.shortcut_undo), KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo(getString(R.string.shortcut_delete), KeyEvent.KEYCODE_FORWARD_DEL, 0),
                KeyboardShortcutInfo(getString(R.string.shortcut_back), KeyEvent.KEYCODE_ESCAPE, 0),
            ),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Must run before super.onCreate so the splash covers the first frame.
        installSplashScreen().setKeepOnScreenCondition { !firstRunKnown }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val container = (application as OpenScannerApplication).container
        if (savedInstanceState == null) pendingRoute = LaunchRoutes.routeFor(intent)
        val appearance = container.settingsStoreFactory.create(
            name = "appearance",
            serializer = AppearanceSettings.serializer(),
            default = AppearanceSettings.Default,
        )

        val onboarding = container.settingsStoreFactory.create(
            name = OnboardingSettings.STORE,
            serializer = OnboardingSettings.serializer(),
            default = OnboardingSettings.Default,
        )
        val restored = savedInstanceState != null
        val askedForARoute = pendingRoute != null

        setContent {
            val seen by produceState<Boolean?>(initialValue = null) {
                value = onboarding.get().done
                firstRunKnown = true
            }
            androidx.compose.runtime.LaunchedEffect(seen) {
                // The first screen the person will see is decided and on its way: the platform's "fully drawn" time for
                // the
                // start-up measurement (M1 1.26-04).
                if (seen != null) reportFullyDrawn()
                if (FirstRun.shouldShow(seen, askedForARoute, restored)) {
                    container.navigator.replaceAll(OnboardingRoute)
                } else if (seen == true && !askedForARoute && !restored && crashReportToOffer()) {
                    // The app closed unexpectedly last time and the person had allowed a report: put it in front of
                    // them once,
                    // to read, and to share or delete (M1 1.25-03).
                    container.navigator.goTo(CrashReportRoute)
                }
            }
            val settings by appearance.flow
                .collectAsStateWithLifecycle(initialValue = AppearanceSettings.Default)
            val glassPolicy = rememberGlassPolicy(
                preference = settings.glassTier,
                liteTier = container.tierPolicy.frostedGlassOnly,
            )

            OpenScannerTheme(
                themeMode = ThemeMode.fromId(settings.themeMode),
                themeFamily = settings.themeFamily,
                glassTier = glassPolicy.resolve(),
                reduceMotion = settings.reduceMotion,
            ) {
                // The bar icons follow the app's theme, not the system's: a person who picked Dark on a light phone
                // otherwise got dark icons on the dark paper (and the clock disappeared).
                val darkTheme = OsTheme.spec.dark
                androidx.compose.runtime.SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !darkTheme
                        isAppearanceLightNavigationBars = !darkTheme
                    }
                }
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalKeyEventDispatcher provides keys,
                    LocalShortcutDispatcher provides shortcuts.dispatcher,
                ) {
                    OpenScannerApp(container = container, modifier = Modifier.fillMaxSize())
                }
                // Something outside asked for a screen (the share target, a shortcut, the tile): it opens once, on top.
                androidx.compose.runtime.LaunchedEffect(pendingRoute) {
                    val route = pendingRoute ?: return@LaunchedEffect
                    pendingRoute = null
                    when (route) {
                        is CameraRoute -> container.navigator.replaceAll(route)
                        is DocumentRoute -> container.navigator.replaceAll(LibraryRoute, route)
                        else -> container.navigator.goTo(route)
                    }
                }
            }
        }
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
internal fun rememberGlassPolicy(preference: String, liteTier: Boolean = false): GlassPolicy {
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
        // The device's own low-RAM flag, and the Lite tier (M1 1.24-01), which is the same judgement from the phone's
        // memory.
        lowRamDevice = activityManager.isLowRamDevice || liteTier,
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
    // The window's screenshot, recents and secure-flag policy follows the lock and the Settings switch, live (FR-SEC-004, FR-SEC-006).
    val security by container.appLockController.securitySettings.collectAsStateWithLifecycle()
    // An organisation can require the secure flag whatever the person's own switch says (M7 7.6, FR-INT-004).
    val policy by container.enterprisePolicy.collectAsStateWithLifecycle()
    WindowSecurityEffect(security.copy(blockScreenshots = security.blockScreenshots || policy.secureScreenRequired))
    val backStack = rememberAppBackStack(LibraryRoute)
    // An organisation that requires an app lock (M7 7.6): with none set, the lock's settings open once per start, until one is.
    var lockAsked by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val lockState by container.appLockController.state.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(policy.appLockRequired, security.lockEnabled, lockState) {
        // Not before the lock has read its settings: until then "no lock" is only the default.
        val known = lockState != app.openscanner.feature.applock.api.AppLockState.Unknown
        if (known && policy.appLockRequired && !security.lockEnabled && !lockAsked) {
            lockAsked = true
            backStack.add(app.openscanner.core.navigation.SettingsSectionRoute("app_lock"))
        }
    }
    app.openscanner.app.shell.OpenScannerShell(
        container = container,
        backStack = backStack,
        modifier = modifier,
    )
}
