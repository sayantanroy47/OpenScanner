// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.openscanner.core.designsystem.layout.ListEndAir
import app.openscanner.core.designsystem.layout.LocalDockClearance
import app.openscanner.core.designsystem.layout.listEndClearance
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * The app draws edge to edge (targetSdk 35+ enforces it), so the system's navigation bar lies over the foot of every screen unless
 * the screen's frame pads for it. The owner's phone showed lists and buttons under the three-button bar (N1, 2026-11-05).
 *
 * Each test gives the window a 48 dp three-button navigation bar and checks that the frame's content, or its pinned action, ends
 * above it.
 */
@RunWith(RobolectricTestRunner::class)
// API 33: the platform's typed insets, so a navigation bar can be dispatched on its own.
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NavigationBarInsetsTest {
    @get:Rule
    val rule = createComposeRule()

    private lateinit var view: View

    /** Shows [content] in a full-screen root, then dispatches a [navigationBar]-tall navigation bar at the bottom of the window. */
    private fun show(navigationBar: Dp, content: @Composable () -> Unit) {
        rule.setContent {
            view = LocalView.current
            OpenScannerTheme(glassTier = GlassTier.FROSTED) {
                Box(Modifier.fillMaxSize().testTag(ROOT)) { content() }
            }
        }
        rule.runOnIdle {
            val px = (navigationBar.value * view.resources.displayMetrics.density).roundToInt()
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px))
                .build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        rule.waitForIdle()
    }

    private fun rootBottom(): Dp = rule.onNodeWithTag(ROOT).getBoundsInRoot().bottom

    private fun assertEndsAbove(bottom: Dp, limit: Dp) {
        assertTrue("ends at $bottom, below the navigation bar's top at $limit", bottom <= limit + TOLERANCE)
    }

    @Test
    fun a_list_frame_without_an_action_stops_its_list_above_the_navigation_bar() {
        show(NAV_BAR) {
            OsWorkbenchListFrame(title = "People", onBack = {}) { modifier ->
                Box(modifier.testTag(CONTENT))
            }
        }

        assertEndsAbove(rule.onNodeWithTag(CONTENT).getBoundsInRoot().bottom, rootBottom() - NAV_BAR)
    }

    @Test
    fun a_list_frame_with_an_action_keeps_the_action_above_the_navigation_bar() {
        show(NAV_BAR) {
            OsWorkbenchListFrame(title = "Expenses", onBack = {}, primaryLabel = "Read a receipt", onPrimary = {}) { modifier ->
                Box(modifier.testTag(CONTENT))
            }
        }

        assertEndsAbove(rule.onNodeWithText("Read a receipt").getBoundsInRoot().bottom, rootBottom() - NAV_BAR)
        // The list ends at the action's glass bar, not under it; it is not padded for the navigation bar twice.
        val content = rule.onNodeWithTag(CONTENT).getBoundsInRoot().bottom
        assertTrue("the list ends $content, far above the action", content > rootBottom() - NAV_BAR - ACTION_BAR_MAX)
    }

    @Test
    fun a_screen_frame_stops_its_body_above_the_navigation_bar() {
        show(NAV_BAR) {
            OsScreen(title = "Storage") { modifier -> Box(modifier.fillMaxSize().testTag(CONTENT)) }
        }

        assertEndsAbove(rule.onNodeWithTag(CONTENT).getBoundsInRoot().bottom, rootBottom() - NAV_BAR)
    }

    @Test
    fun a_page_with_no_dock_ends_with_air_above_the_navigation_bar() {
        // A settings page pushed over the tabs has no dock: its last row sat 20 px above the keys (device pass D5-006, N2).
        show(NAV_BAR) {
            Spacer(Modifier.fillMaxWidth().testTag(CONTENT).navigationBarsPadding().height(listEndClearance()))
        }

        val height = rule.onNodeWithTag(CONTENT).getBoundsInRoot().let { it.bottom - it.top }
        assertEquals((NAV_BAR + ListEndAir).value, height.value, TOLERANCE.value)
    }

    @Test
    fun a_page_under_the_dock_ends_clear_of_the_dock_and_the_navigation_bar() {
        show(NAV_BAR) {
            CompositionLocalProvider(LocalDockClearance provides DOCK) {
                Spacer(Modifier.fillMaxWidth().testTag(CONTENT).navigationBarsPadding().height(listEndClearance()))
            }
        }

        val height = rule.onNodeWithTag(CONTENT).getBoundsInRoot().let { it.bottom - it.top }
        assertEquals((NAV_BAR + DOCK).value, height.value, TOLERANCE.value)
    }

    private companion object {
        const val ROOT = "root"
        const val CONTENT = "content"

        /** A three-button navigation bar. */
        val NAV_BAR = 48.dp

        /** The bottom dock's clearance on a phone: the bar, its orb and the air above them. */
        val DOCK = 108.dp

        /** Rounding of the dp to px conversion. */
        val TOLERANCE = 1.dp

        /**
         * The pinned action's glass bar above the navigation bar: a 48-56 dp button and 16 dp around it (88-104 dp). A bar that padded
         * for the navigation bar twice would reach 136-152 dp.
         */
        val ACTION_BAR_MAX = 130.dp
    }
}
