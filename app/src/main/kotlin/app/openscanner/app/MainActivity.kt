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
import androidx.lifecycle.lifecycleScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.common.CrashConsent
import app.openscanner.core.common.CrashReporter
import app.openscanner.core.datastore.appearance.AppearanceSettings
import app.openscanner.core.datastore.onboarding.OnboardingSettings
import app.openscanner.core.designsystem.theme.GlassPolicy
import app.openscanner.core.designsystem.theme.GlassTierPreference
import app.openscanner.core.designsystem.theme.LocalHapticsEnabled
import app.openscanner.core.designsystem.theme.MotionTokens
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.CrashReportRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.ExternalViewerRoute
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.OnboardingRoute
import app.openscanner.core.navigation.rememberAppBackStack
import app.openscanner.core.ui.KeyEventDispatcher
import app.openscanner.core.ui.LocalKeyEventDispatcher
import app.openscanner.core.ui.keyboard.LocalShortcutDispatcher
import app.openscanner.core.ui.keyboard.ShortcutRouter
import app.openscanner.feature.applock.impl.WindowSecurityEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    /**
     * Counts the intents routed so far. A content check started for one intent may finish after a later intent has set the route,
     * and then it must not overwrite that route: it applies only while it is still the newest request.
     */
    private var routeGeneration = 0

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
        requestRouteFor(intent)
    }

    /**
     * Sets the screen [intent] asks for. A PDF sent with a generic type is confirmed from its first bytes first, read off the main
     * thread, and opens as a PDF only when the content is one.
     */
    private fun requestRouteFor(intent: Intent?) {
        val generation = ++routeGeneration
        pendingRoute = LaunchRoutes.routeFor(intent)
        if (intent == null || !LaunchRoutes.needsContentCheck(intent)) return
        val uri = intent.data ?: return
        lifecycleScope.launch {
            if (LaunchRoutes.hasPdfSignature(contentResolver, uri) && generation == routeGeneration) {
                pendingRoute = ExternalViewerRoute(uri = uri.toString())
            }
        }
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
        if (savedInstanceState == null) requestRouteFor(intent)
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
                value = try {
                    // get() falls back to the default (not done) on a read error; getOrNull() tells the error apart, and an
                    // unreadable store is treated as seen so a returning user is not sent through onboarding again.
                    onboarding.getOrNull()?.done ?: true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // A failed read says nothing about the person: a returning user is not shown the first-run screens again on a guess.
                    true
                }
                firstRunKnown = true
            }
            androidx.compose.runtime.LaunchedEffect(seen) {
                // The first screen the person will see is decided and on its way: the platform's "fully drawn" time for the
                // start-up measurement (M1 1.26-04).
                if (seen != null) {
                    reportFullyDrawn()
                    // The library in the system's search starts once the first screen is on its way, never on the cold-start path (FR-INT-006).
                    container.applicationScope.launch {
                        (application as OpenScannerApplication).graphOrNull()?.also { it.libraryAppSearch.start() }
                    }
                }
                if (FirstRun.shouldShow(seen, restored)) {
                    container.navigator.replaceAll(OnboardingRoute)
                } else if (seen == true && !askedForARoute && !restored && withContext(Dispatchers.IO) { crashReportToOffer() }) {
                    // The app closed unexpectedly last time and the person had allowed a report: put it in front of them once,
                    // to read, and to share or delete (M1 1.25-03).
                    container.navigator.goTo(CrashReportRoute)
                }
            }
            val settings by appearance.flow
                .collectAsStateWithLifecycle(initialValue = AppearanceSettings.Default)
            // Read once per composition: the system setting is a binder call and does not change while the app is shown.
            val animatorScale = androidx.compose.runtime.remember { systemAnimatorScale(this@MainActivity) }
            val glassPolicy = rememberGlassPolicy(
                preference = settings.glassTier,
                liteTier = container.tierPolicy.frostedGlassOnly,
            )

            OpenScannerTheme(
                themeMode = ThemeMode.fromId(settings.themeMode),
                themeFamily = settings.themeFamily,
                glassTier = glassPolicy.resolve(),
                // The person's own switch, or the system's "Remove animations" (WCAG 2.3.3): either asks for no motion.
                reduceMotion = MotionTokens.reduceMotionRequested(settings.reduceMotion, animatorScale),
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
                    // The Haptics switch in Appearance reaches every cue in the app through this one local (FR-UX-002).
                    LocalHapticsEnabled provides settings.hapticsEnabled,
                ) {
                    OpenScannerApp(container = container, modifier = Modifier.fillMaxSize())
                }
                // Something outside asked for a screen (the share target, a shortcut, the tile): it opens once, on top. When the
                // first-run screens are due they come first, and the screen waits until the person has left them.
                androidx.compose.runtime.LaunchedEffect(pendingRoute, seen) {
                    val route = pendingRoute ?: return@LaunchedEffect
                    if (seen == null) return@LaunchedEffect
                    if (FirstRun.shouldShow(seen, restored)) {
                        val current = androidx.compose.runtime.snapshotFlow { container.navigator.current }
                        current.first { it is OnboardingRoute }
                        current.first { it !is OnboardingRoute }
                    }
                    // A document the route names must still be live: a shortcut can outlive the document it opens (R15a-004). This is resolved
                    // before pendingRoute is cleared, because clearing it restarts this effect and would cancel the navigation (R15a-005).
                    val openable = withContext(Dispatchers.IO) {
                        LaunchRoutes.openableRoute(route) { id ->
                            runCatching { container.documentRepository.document(DocumentId(id))?.isTrashed == false }.getOrDefault(false)
                        }
                    }
                    pendingRoute = null
                    when (openable) {
                        is CameraRoute -> container.navigator.replaceAll(openable)
                        is DocumentRoute -> container.navigator.replaceAll(LibraryRoute, openable)
                        LibraryRoute -> container.navigator.replaceAll(LibraryRoute)
                        else -> container.navigator.goTo(openable)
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

    // Read once per composition, not on every recomposition: the system setting is a binder call and does not change while a screen is shown.
    val reducedTransparency = remember(context) { reducedTransparencyEnabled(context) }
    return GlassPolicy(
        apiLevel = Build.VERSION.SDK_INT,
        batterySaver = batterySaver,
        reducedTransparency = reducedTransparency,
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
private fun reducedTransparencyEnabled(context: Context): Boolean = systemAnimatorScale(context) == 0f

/**
 * The system's animator duration scale: zero when "Remove animations" is on, which asks for no motion. [MotionTokens.reduceMotionRequested]
 * reads it as reduce motion as well as the glass signal above (WCAG 2.3.3; the app's own switch alone ignored it).
 */
internal fun systemAnimatorScale(context: Context): Float = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
}.getOrDefault(1f)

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
