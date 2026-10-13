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
import app.openscanner.feature.onboarding.impl.R as OnboardingR

/**
 * The first launch, from the first screen to the camera (M1 1.25-01, FR-UX-012).
 *
 * The camera is not driven past opening: there is no hand to hold a page up to the emulator's camera (the same reason
 * `ScanForResultTest` starts from an imported page), so the walk ends where the first scan begins - the viewfinder on the
 * screen and the first-run flag written - and what happens to a scan afterwards is covered by the capture, review and library
 * tests.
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

    private val privacyTitle get() = context.getString(OnboardingR.string.os_feature_onboarding_impl_privacy_title)
    private val cameraTitle get() = context.getString(OnboardingR.string.os_feature_onboarding_impl_camera_title)
    private val cameraOn get() = context.getString(OnboardingR.string.os_feature_onboarding_impl_camera_on)
    private val scanTitle get() = context.getString(OnboardingR.string.os_feature_onboarding_impl_scan_title)
    private val next get() = context.getString(OnboardingR.string.os_feature_onboarding_impl_next)
    private val scanNow get() = context.getString(OnboardingR.string.os_feature_onboarding_impl_scan_now)
    private val skip get() = context.getString(OnboardingR.string.os_feature_onboarding_impl_skip)
    private val preview get() = context.getString(CameraR.string.os_feature_camera_impl_cd_preview)
    private val library get() = context.getString(LibraryR.string.os_feature_library_impl_library_title)

    @Before
    fun aFirstLaunch() {
        // The camera's own permission dialog would cover the screens this test is about; the person who allowed it on the
        // second screen has the same permission.
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm grant ${context.packageName} android.permission.CAMERA").close()
        runBlocking { onboarding.update { OnboardingSettings(done = false) } }
    }

    private fun waitForText(text: String) = compose.waitUntilAtLeastOneExists(hasText(text), TIMEOUT)

    private fun waitForDescription(text: String) =
        compose.waitUntilAtLeastOneExists(hasContentDescription(text), TIMEOUT)

    @Test
    fun threeScreensThenTheCameraAndNeverAgain() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText(privacyTitle)
            compose.onNodeWithText(next).performClick()

            waitForText(cameraTitle)
            // The camera was allowed before the screens, so the second screen says so and goes straight on.
            waitForText(cameraOn)
            compose.onNodeWithText(next).performClick()

            waitForText(scanTitle)
            compose.onNodeWithText(scanNow).performClick()

            // The first scan: the camera is open.
            waitForDescription(preview)
        }
        assertTrue("the flag was not written", runBlocking { onboarding.get().done })

        // The next launch goes to the library: none of the three screens is shown again.
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText(library)
            // The library is up and stays up: give a late first-run redirect time to show itself, and it does not.
            Thread.sleep(SETTLE_MILLIS)
            assertEquals(0, compose.onAllNodes(hasText(privacyTitle)).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun theFirstScanIsTakenReviewedAndSavedToTheLibrary() {
        val capture = context.getString(CameraR.string.os_feature_camera_impl_capture)
        val done = context.getString(CameraR.string.os_feature_camera_impl_finish)
        val save = context.resources.getQuantityString(EditorR.plurals.os_feature_editor_impl_save_pages, 1)
        val before = runBlocking { container.documentRepository.observeRecent(LIMIT).first().size }

        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText(privacyTitle)
            compose.onNodeWithText(next).performClick()
            waitForText(cameraTitle)
            compose.onNodeWithText(next).performClick()
            waitForText(scanTitle)
            compose.onNodeWithText(scanNow).performClick()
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
            waitForText(save)
            compose.onNodeWithText(save).performClick()

            // Saved: the library holds one document more, with the page in it.
            compose.waitUntil(TIMEOUT) {
                runBlocking { container.documentRepository.observeRecent(LIMIT).first().size } == before + 1
            }
        }
        val newest = runBlocking { container.documentRepository.observeRecent(LIMIT).first().first() }
        assertEquals(1, newest.pageCount)
    }

    @Test
    fun skippingFromTheFirstScreenGoesToTheLibraryAndIsRemembered() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText(privacyTitle)
            compose.onNodeWithText(skip).performClick()

            // The screens are gone and the flag is on disk; "Library" alone is also the dock's label, so it proves nothing.
            compose.waitUntil(TIMEOUT) { compose.onAllNodes(hasText(privacyTitle)).fetchSemanticsNodes().isEmpty() }
        }
        assertTrue(runBlocking { onboarding.get().done })
    }

    private companion object {
        const val TIMEOUT = 20_000L
        const val SETTLE_MILLIS = 1_500L
        const val SHUTTER_RETRY_MS = 2_000L
        const val LIMIT = 500
    }
}
