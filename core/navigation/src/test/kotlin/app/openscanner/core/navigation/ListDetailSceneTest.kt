// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.ui.adaptive.ProvideOsWindowSize
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertTrue

/*
 * The scene decision, rendered (FR-UX-008, FR-VWR-011). The same stack is a single pane on a phone and a list beside
 * its detail on a wide window. Each window is its own class, because the window size is a qualifier of the activity
 * and cannot change under a running test.
 */

/**
 * A stand-in list and detail, installed the way the features install theirs, so the scene is the only thing under test.
 */
private class ListDetailInstaller : EntryInstaller {
    override fun EntryProviderScope<NavKey>.install() {
        entry<LibraryRoute>(metadata = listPaneMetadata()) {
            Box(Modifier.testTag(LIST_TAG)) { Text("library") }
        }
        entry<DocumentRoute>(metadata = detailPaneMetadata()) {
            Box(Modifier.testTag(DETAIL_TAG)) { Text("document") }
        }
    }
}

private const val LIST_TAG = "list"
private const val DETAIL_TAG = "detail"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompactSceneTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun a_phone_draws_the_detail_alone_with_the_list_under_it_in_the_stack() {
        val stack = backStackOf(LibraryRoute, DocumentRoute("doc"))
        rule.setContent {
            ProvideOsWindowSize {
                OpenScannerNavHost(backStack = stack, installers = listOf(ListDetailInstaller()))
            }
        }

        rule.onNodeWithTag(DETAIL_TAG).assertIsDisplayed()
        rule.onNodeWithTag(LIST_TAG).assertDoesNotExist()
    }

    @Test
    fun a_phone_shows_the_list_again_once_back_pops_the_detail() {
        val stack = backStackOf(LibraryRoute, DocumentRoute("doc"))
        rule.setContent {
            ProvideOsWindowSize {
                OpenScannerNavHost(backStack = stack, installers = listOf(ListDetailInstaller()))
            }
        }

        rule.runOnIdle { stack.removeAt(stack.lastIndex) }

        rule.onNodeWithTag(LIST_TAG).assertIsDisplayed()
        rule.onNodeWithTag(DETAIL_TAG).assertDoesNotExist()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O], qualifiers = "w1280dp-h800dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExpandedSceneTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun a_wide_window_draws_the_list_and_its_detail_side_by_side() {
        val stack = backStackOf(LibraryRoute, DocumentRoute("doc"))
        rule.setContent {
            ProvideOsWindowSize {
                OpenScannerNavHost(backStack = stack, installers = listOf(ListDetailInstaller()))
            }
        }

        rule.onNodeWithTag(LIST_TAG).assertIsDisplayed()
        rule.onNodeWithTag(DETAIL_TAG).assertIsDisplayed()
        val listLeft = rule.onNodeWithTag(LIST_TAG).fetchSemanticsNode().boundsInRoot.left
        val detailLeft = rule.onNodeWithTag(DETAIL_TAG).fetchSemanticsNode().boundsInRoot.left
        assertTrue(listLeft < detailLeft, "the list pane is on the leading side of the detail pane")
    }

    @Test
    fun a_wide_window_with_only_the_list_shows_the_list_alone() {
        val stack = backStackOf(LibraryRoute)
        rule.setContent {
            ProvideOsWindowSize {
                OpenScannerNavHost(backStack = stack, installers = listOf(ListDetailInstaller()))
            }
        }

        rule.onNodeWithTag(LIST_TAG).assertIsDisplayed()
        rule.onNodeWithTag(DETAIL_TAG).assertDoesNotExist()
    }
}
