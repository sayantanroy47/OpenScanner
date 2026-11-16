// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * The main activity is `singleTask`, so a shortcut, the Quick Settings tile, a widget or the share target that starts it while it
 * runs reaches `onNewIntent` rather than rebuilding the activity (the CLEAR_TOP those intents carry would otherwise finish a
 * standard activity and create a new one). Read from the source manifest, which is what the merged manifest is built from.
 */
class ManifestLaunchModeTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    /** The opening tag of the `<activity>` named [name], with its attributes. */
    private fun activityTag(name: String): String =
        Regex("<activity\\s+android:name=\"${Regex.escape(name)}\"[^>]*>", RegexOption.DOT_MATCHES_ALL)
            .find(manifest)?.value.orEmpty()

    @Test
    fun the_main_activity_is_single_task() {
        assertThat(activityTag(".MainActivity")).contains("android:launchMode=\"singleTask\"")
    }

    @Test
    fun the_scan_for_result_activity_keeps_its_own_task_per_request() {
        // Each request needs its own instance: a result goes back to the caller that started the instance (see the manifest).
        assertThat(activityTag(".result.ScanForResultActivity")).contains("android:launchMode=\"standard\"")
    }
}
