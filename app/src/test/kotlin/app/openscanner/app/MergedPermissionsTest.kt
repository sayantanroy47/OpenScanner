// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The permissions the installed app holds, as the merged manifest gives them (M1 1.26-07, NFR-PRIV-001).
 *
 * `ZeroEgressTest` reads the app's own manifest, which is what the app asks for itself. The phone sees the **merged** one, with
 * what the libraries add; this test reads that, through the package manager of the build under test, so a dependency that slips
 * in a permission fails here rather than in an Exodus report after release.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class MergedPermissionsTest {
    @Test
    fun the_app_holds_exactly_the_permissions_it_explains() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = info.requestedPermissions.orEmpty().toList()

        // The offline build takes these two out of its manifest (M7 7.6): with no INTERNET it cannot reach the network at all.
        val network = if (BuildConfig.OFFLINE) {
            emptyList()
        } else {
            listOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE")
        }

        val explained = listOf(
            // The app's own (see its manifest): the camera, the microphone for voice notes (M2 6.6) and voice comments on an
            // annotation (M4 4.3), consented language-pack downloads, and Evidence mode's place.
            "android.permission.CAMERA",
            "android.permission.RECORD_AUDIO",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            // A pack download in the foreground with its progress in the shade (1.9-05); the notice is asked for, not assumed.
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.POST_NOTIFICATIONS",
            // WorkManager's: wake locks and reboot rescheduling for background work, and its foreground service.
            "android.permission.WAKE_LOCK",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.FOREGROUND_SERVICE",
            // The app lock's system prompt (FR-SEC-004, ARD 15.3), declared by androidx.biometric: USE_BIOMETRIC on current
            // devices, and USE_FINGERPRINT, the older name it also declares for devices before Android 9.
            "android.permission.USE_BIOMETRIC",
            "android.permission.USE_FINGERPRINT",
            // AndroidX's own signature permission guarding its non-exported dynamic receivers.
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        assertThat(requested).containsExactlyElementsIn(explained + network)
    }

    @Test
    fun no_library_starts_a_provider_of_its_own_at_launch() {
        // ONNX Runtime's AAR adds a provider that loads the runtime on the main thread at every start and sets up its telemetry; the
        // manifest removes it (D3-001: the cold-start ANR's main-thread stack, and the zero-egress promise).
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
        val providers = info.providers.orEmpty().map { it.name }
        assertThat(providers).doesNotContain("ai.onnxruntime.TelemetryInitializer")
    }
}
