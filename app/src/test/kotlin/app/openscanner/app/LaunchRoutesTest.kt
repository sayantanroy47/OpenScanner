// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.ComponentName
import android.content.Intent
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.ImportRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What an intent from outside the app asks the app to open (M1 1.12-05, 1.13-01, 1.13-03). */
@RunWith(RobolectricTestRunner::class)
class LaunchRoutesTest {
    @Test
    fun a_scan_intent_opens_the_camera_in_its_mode() {
        val intent = LaunchRoutes.scanIntent("app.openscanner", modeId = "idcard")

        assertThat(LaunchRoutes.routeFor(intent)).isEqualTo(CameraRoute(modeId = "idcard"))
    }

    @Test
    fun a_scan_intent_with_a_document_continues_it() {
        val intent = LaunchRoutes.scanIntent("app.openscanner", documentId = "d-9")

        assertThat(LaunchRoutes.routeFor(intent)).isEqualTo(CameraRoute(documentId = "d-9"))
    }

    @Test
    fun the_second_launcher_icon_opens_the_camera() {
        val intent = Intent(Intent.ACTION_MAIN).setComponent(ComponentName("app.openscanner", LaunchRoutes.SCAN_ALIAS))

        assertThat(LaunchRoutes.routeFor(intent)).isEqualTo(CameraRoute())
    }

    @Test
    fun an_import_in_progress_opens_its_screen() {
        val intent = Intent(LaunchRoutes.ACTION_IMPORT_PROGRESS).putExtra(LaunchRoutes.EXTRA_WORK_ID, "w-1")

        assertThat(LaunchRoutes.routeFor(intent)).isEqualTo(ImportRoute(workId = "w-1"))
    }

    @Test
    fun the_plain_launcher_intent_and_no_intent_open_nothing_in_particular() {
        assertThat(LaunchRoutes.routeFor(Intent(Intent.ACTION_MAIN))).isNull()
        assertThat(LaunchRoutes.routeFor(null)).isNull()
    }
}
