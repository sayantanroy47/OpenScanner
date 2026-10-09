// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.navigation.CameraRoute
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The ways into the app that are not the launcher icon (M1 1.13-01, 1.13-03): the static shortcuts, the dynamic one, the second
 * icon, the tile, and what the app does when one of them starts it.
 */
@RunWith(AndroidJUnit4::class)
class QuickEntryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun restore() {
        ScanShortcuts.setScanIconEnabled(context, false)
        ScanShortcuts.publishContinue(context, null, null, "continue_test")
    }

    @Test
    fun everyCaptureModeHasAStaticShortcutThatOpensTheCameraInThatMode() {
        val shortcuts = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_MANIFEST)

        val modes = shortcuts.associate { it.id to it.intent }
        assertEquals(
            setOf("scan_document", "scan_idcard", "scan_book", "scan_whiteboard", "scan_receipt", "scan_barcode"),
            modes.keys,
        )
        modes.forEach { (id, intent) ->
            assertEquals(LaunchRoutes.ACTION_SCAN, intent.action)
            assertEquals(id.removePrefix("scan_"), intent.getStringExtra(LaunchRoutes.EXTRA_MODE))
            assertEquals("app.openscanner.app.MainActivity", intent.component?.className)
            assertEquals(context.packageName, intent.component?.packageName)
        }
    }

    @Test
    fun theContinueShortcutNamesTheLastDocumentAndIsWithdrawnWithoutOne() {
        // Its own id: the app publishes `continue_last` itself as the library changes, and the pipeline of an earlier
        // test can still be changing it while this one runs.
        val id = "continue_test"
        ScanShortcuts.publishContinue(context, "doc-1", "Tax return", id)

        val shortcut = ShortcutManagerCompat.getDynamicShortcuts(context).single { it.id == id }
        assertTrue("label was ${shortcut.shortLabel}", shortcut.shortLabel.toString().contains("Tax return"))
        assertEquals("doc-1", shortcut.intent.getStringExtra(LaunchRoutes.EXTRA_DOCUMENT))

        ScanShortcuts.publishContinue(context, null, null, id)
        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(context).none { it.id == id })
    }

    @Test
    fun theSecondLauncherIconIsOffUntilTurnedOnAndTheStateIsReadBackFromTheSystem() {
        val alias = ComponentName(context.packageName, LaunchRoutes.SCAN_ALIAS)
        assertFalse(ScanShortcuts.isScanIconEnabled(context))

        ScanShortcuts.setScanIconEnabled(context, true)
        assertTrue(ScanShortcuts.isScanIconEnabled(context))
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            context.packageManager.getComponentEnabledSetting(alias),
        )

        ScanShortcuts.setScanIconEnabled(context, false)
        assertFalse(ScanShortcuts.isScanIconEnabled(context))
    }

    @Test
    fun theTileIsDeclaredWithThePermissionOnlyTheSystemHolds() {
        val service = context.packageManager.getServiceInfo(
            ComponentName(context.packageName, "app.openscanner.app.ScanTileService"),
            0,
        )

        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", service.permission)
        assertTrue(service.exported)
    }

    @Test
    fun bothWidgetsAreRegisteredWithTheLauncherAtASensibleSize() {
        val providers = android.appwidget.AppWidgetManager.getInstance(context)
            .installedProviders.filter { it.provider.packageName == context.packageName }

        assertEquals(
            setOf(
                "app.openscanner.app.widget.QuickScanWidgetReceiver",
                "app.openscanner.app.widget.RecentDocumentsWidgetReceiver",
            ),
            providers.map { it.provider.className }.toSet(),
        )
        providers.forEach { info ->
            assertTrue(
                "${info.provider.className} is smaller than two cells",
                Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    (info.targetCellWidth >= 2 && info.targetCellHeight >= 1),
            )
            assertEquals("a widget that polls", 0L, info.updatePeriodMillis.toLong())
        }
    }

    @Test
    fun aTapOnARecentDocumentOpensItWithTheLibraryUnderneath() {
        val intent = LaunchRoutes.openIntent(context.packageName, "doc-42")

        assertEquals(app.openscanner.core.navigation.DocumentRoute("doc-42"), LaunchRoutes.routeFor(intent))
    }

    @Test
    fun aScanIntentOpensTheCameraInTheModeItNames() {
        val intent = LaunchRoutes.scanIntent(context.packageName, modeId = "receipt")

        ActivityScenario.launch<MainActivity>(intent).use {
            val container = (context as android.app.Application as OpenScannerApplication).container
            var route: Any? = null
            val deadline = System.currentTimeMillis() + TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                route = container.navigator.current
                if (route is CameraRoute) break
                Thread.sleep(100)
            }
            assertNotNull(route)
            assertTrue("expected the camera, got $route", route is CameraRoute)
            assertEquals("receipt", (route as CameraRoute).modeId)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
