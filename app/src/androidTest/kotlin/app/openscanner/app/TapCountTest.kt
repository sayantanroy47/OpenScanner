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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import app.openscanner.feature.camera.impl.R as CameraR
import app.openscanner.feature.editor.impl.R as EditorR

/**
 * Capture to share in three taps (M1 1.11-14, FR-UX-003, PRD flow F1): **Done** (1) opens the review, **Share** (2) saves the
 * pages and opens the system's share chooser, and picking the app is (3).
 *
 * It runs on the emulator's scene camera. The page is taken with the shutter, which stands in for auto-capture (F1 counts no
 * tap for it: the camera takes the page as it is held still). The third tap is the person's choice of app, so the test stops
 * when the chooser is in front, which is what makes the third tap the last one.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TapCountTest {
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
    fun doneThenShareBringsUpTheChooserSoTheAppIsTheThirdTap() {
        val capture = context.getString(CameraR.string.os_feature_camera_impl_capture)
        val done = context.getString(CameraR.string.os_feature_camera_impl_finish)
        val share = context.getString(EditorR.string.os_feature_editor_impl_share)

        ActivityScenario.launch<MainActivity>(LaunchRoutes.scanIntent(context.packageName)).use {
            compose.waitUntilAtLeastOneExists(hasContentDescription(capture), TIMEOUT)
            // The page: the shutter, standing in for auto-capture.
            compose.onNodeWithContentDescription(capture).performClick()
            compose.waitUntilAtLeastOneExists(hasText(done), TIMEOUT)

            var taps = 0
            compose.onNodeWithText(done).performClick()
            taps++
            compose.waitUntilAtLeastOneExists(hasContentDescription(share), TIMEOUT)
            compose.onNodeWithContentDescription(share).performClick()
            taps++

            // The chooser is in front: the next tap is the app, the third.
            val deadline = System.currentTimeMillis() + TIMEOUT
            var chooser = false
            while (!chooser && System.currentTimeMillis() < deadline) {
                chooser = "ChooserActivity" in topActivity()
                if (!chooser) Thread.sleep(POLL_MS)
            }
            assertTrue("the share chooser did not open after $taps taps", chooser)
            assertTrue(taps + 1 <= MAX_TAPS)
            // Leave the chooser so the next test starts clean.
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        }
    }

    private fun topActivity(): String {
        val out = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("dumpsys activity activities")
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(out).bufferedReader().use { reader ->
            reader.lineSequence().firstOrNull { "topResumedActivity" in it || "mResumedActivity" in it }.orEmpty()
        }
    }

    private companion object {
        const val TIMEOUT = 30_000L
        const val POLL_MS = 250L
        const val MAX_TAPS = 3
    }
}
