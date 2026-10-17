// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.datastore.onboarding.OnboardingSettings
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import app.openscanner.feature.convert.impl.R as ConvertR
import app.openscanner.feature.library.impl.R as LibraryR
import app.openscanner.feature.tools.impl.R as ToolsR

/**
 * Every tool is at most two taps from Home (FR-LIB-009, the phase 3.6 exit): Home's Tools action (1) and the tool (2).
 *
 * **Not run in this environment**: it is an instrumented test, written for the emulator lane, which the orchestrator runs.
 * It opens the hub from Home, finds a tool by its name, and checks that the tool's own screen is up after the second tap.
 * The first test is a document-free conversion tool; the second is a capture mode, which opens the camera.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ToolsReachTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val container get() = (context as OpenScannerApplication).container

    @Before
    fun aReturningPersonWithTheCameraAllowed() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm grant ${context.packageName} android.permission.CAMERA").close()
        val onboarding = container.settingsStoreFactory.create(
            name = OnboardingSettings.STORE,
            serializer = OnboardingSettings.serializer(),
            default = OnboardingSettings.Default,
        )
        runBlocking { onboarding.update { OnboardingSettings(done = true) } }
    }

    @Test
    fun imagesToPdfIsTwoTapsFromHome() {
        val toolsAction = context.getString(LibraryR.string.os_feature_library_impl_tools_action)
        val searchHint = context.getString(ToolsR.string.os_feature_tools_impl_search_placeholder)
        val imagesTool = context.getString(ConvertR.string.os_feature_convert_impl_tool_images_to_pdf_title)
        val addPictures = context.getString(ConvertR.string.os_feature_convert_impl_images_add)

        ActivityScenario.launch(MainActivity::class.java).use {
            // Home is the library: its Tools action is the first tap.
            compose.waitUntilAtLeastOneExists(hasText(toolsAction), TIMEOUT)
            compose.onNodeWithText(toolsAction).performClick()
            compose.waitUntilAtLeastOneExists(hasContentDescription(searchHint), TIMEOUT)

            // The tool itself is the second tap.
            compose.onNodeWithText(imagesTool).performClick()
            compose.waitUntilAtLeastOneExists(hasText(addPictures), TIMEOUT)
            compose.onNodeWithText(addPictures).assertExists()
        }
    }

    @Test
    fun documentScanIsTwoTapsFromHome() {
        val toolsAction = context.getString(LibraryR.string.os_feature_library_impl_tools_action)
        val searchHint = context.getString(ToolsR.string.os_feature_tools_impl_search_placeholder)
        val scanTool = context.getString(ToolsR.string.os_feature_tools_impl_tool_scan_document_title)
        val capture = context.getString(app.openscanner.feature.camera.impl.R.string.os_feature_camera_impl_capture)

        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntilAtLeastOneExists(hasText(toolsAction), TIMEOUT)
            compose.onNodeWithText(toolsAction).performClick()
            compose.waitUntilAtLeastOneExists(hasContentDescription(searchHint), TIMEOUT)

            compose.onNodeWithText(scanTool).performClick()
            compose.waitUntilAtLeastOneExists(hasContentDescription(capture), TIMEOUT)
        }
    }

    private companion object {
        const val TIMEOUT = 15_000L
    }
}
