// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.datastore.onboarding.OnboardingSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import app.openscanner.feature.camera.impl.R as CameraR
import app.openscanner.feature.editor.impl.R as EditorR
import app.openscanner.feature.library.impl.R as LibraryR

/**
 * The first launch, which is the first scan (Milestone R, R.12, O2; FR-UX-012).
 *
 * There are no slides: the first launch opens the camera in its first-run mode, and with the camera already allowed it goes
 * straight to the live first scan. The intro ("Turn on the camera", "Look around first") shows only while the camera is not
 * allowed, which an instrumented test cannot arrange without killing its own process (`pm revoke` does), so the intro and the
 * refused-camera path are covered by `FirstRunFlowTest` on the JVM instead.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class FirstRunTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val container get() = (context as OpenScannerApplication).container

    private val onboarding
        get() = container.settingsStoreFactory.create(
            name = OnboardingSettings.STORE,
            serializer = OnboardingSettings.serializer(),
            default = OnboardingSettings.Default,
        )

    private val staysOnPhone get() = context.getString(CameraR.string.os_feature_camera_impl_stays_on_phone)
    private val preview get() = context.getString(CameraR.string.os_feature_camera_impl_cd_preview)
    private val library get() = context.getString(LibraryR.string.os_feature_library_impl_library_title)

    @Before
    fun aFirstLaunch() {
        // The system's permission dialog would cover the camera this test is about; a person who allowed it has the same grant.
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm grant ${context.packageName} android.permission.CAMERA").close()
        runBlocking { onboarding.update { OnboardingSettings(done = false) } }
    }

    private fun waitForText(text: String) = compose.waitUntilAtLeastOneExists(hasText(text), TIMEOUT)

    private fun waitForDescription(text: String) =
        compose.waitUntilAtLeastOneExists(hasContentDescription(text), TIMEOUT)

    @Test
    fun theFirstLaunchIsTheCameraAndNeverAgain() {
        ActivityScenario.launch(MainActivity::class.java).use {
            // The first-run camera: the live viewfinder with its "Stays on this phone" chip, no slides before it.
            waitForDescription(preview)
            waitForText(staysOnPhone)
        }
        assertTrue("the flag was not written", runBlocking { onboarding.get().done })

        // The next launch goes to the library, and the first-run camera is not shown again.
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText(library)
            // Give a late first-run redirect time to show itself; it does not.
            Thread.sleep(SETTLE_MILLIS)
            assertEquals(0, compose.onAllNodes(hasText(staysOnPhone)).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun theFirstScanIsTakenReviewedAndSavedWithThePromise() {
        val capture = context.getString(CameraR.string.os_feature_camera_impl_capture)
        val done = context.getString(CameraR.string.os_feature_camera_impl_finish)
        val rotate = context.getString(EditorR.string.os_feature_editor_impl_cd_rotate)
        val toSummary = context.getString(EditorR.string.os_feature_editor_impl_to_summary)
        val save = context.resources.getQuantityString(EditorR.plurals.os_feature_editor_impl_save_pages, 1, 1)
        val keep = context.getString(EditorR.string.os_feature_editor_impl_first_save_keep)
        val before = runBlocking { container.documentRepository.observeRecent(LIMIT).first().size }

        ActivityScenario.launch(MainActivity::class.java).use {
            waitForDescription(capture)

            // The emulator's scene camera takes the page; the shutter is pressed until it has (the camera starts after the
            // button is drawn).
            val until = System.currentTimeMillis() + TIMEOUT
            while (compose.onAllNodes(hasText(done)).fetchSemanticsNodes().isEmpty() &&
                System.currentTimeMillis() < until
            ) {
                compose.onNodeWithContentDescription(capture).performClick()
                compose.mainClock.advanceTimeBy(SHUTTER_RETRY_MS)
                Thread.sleep(SHUTTER_RETRY_MS)
            }
            compose.onNodeWithText(done).performClick()

            // The Review: Done goes to the summary, whose one Save saves the page.
            waitForText(rotate)
            compose.onNodeWithText(toSummary).performClick()
            waitForText(save)
            compose.onNodeWithText(save).performClick()

            // The first save shows the promise once.
            waitForText(keep)
            compose.onNodeWithText(keep).performClick()

            // Saved: the library holds one document more, with the page in it.
            compose.waitUntil(TIMEOUT) {
                runBlocking { container.documentRepository.observeRecent(LIMIT).first().size } == before + 1
            }
        }
        val newest = runBlocking { container.documentRepository.observeRecent(LIMIT).first().first() }
        assertEquals(1, newest.pageCount)
    }

    private companion object {
        const val TIMEOUT = 20_000L
        const val SETTLE_MILLIS = 1_500L
        const val SHUTTER_RETRY_MS = 2_000L
        const val LIMIT = 500
    }
}
