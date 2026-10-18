// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * The hand-off of selected text to the apps that take `PROCESS_TEXT` (M3 3.2, FR-VWR-005): what the intent says, which apps the
 * sheet lists, and that a chosen one starts with the text read-only.
 */
@RunWith(RobolectricTestRunner::class)
class TextHandoffTest {
    private val app = RuntimeEnvironment.getApplication()
    private val packageManager = app.packageManager

    /** An app's `PROCESS_TEXT` activity, by the label it gives itself. */
    private fun handler(label: String, packageName: String = "com.example.$label", className: String = "$packageName.Lookup"): ResolveInfo =
        ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                this.packageName = packageName
                name = className
                applicationInfo = ApplicationInfo().apply { this.packageName = packageName }
                nonLocalizedLabel = label
            }
        }

    @Test
    fun the_intent_carries_the_text_as_read_only_plain_text() {
        val intent = TextHandoff.intentFor("hello")

        assertThat(intent.action).isEqualTo(Intent.ACTION_PROCESS_TEXT)
        assertThat(intent.type).isEqualTo("text/plain")
        assertThat(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT).toString()).isEqualTo("hello")
        assertThat(intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)).isTrue()
    }

    @Test
    fun with_no_app_that_takes_text_there_is_nothing_to_list() {
        assertThat(TextHandoff.handlers(packageManager, "hello")).isEmpty()
    }

    @Test
    fun the_apps_that_take_the_text_are_listed_by_the_label_they_give_themselves() {
        shadowOf(packageManager).addResolveInfoForIntent(
            TextHandoff.intentFor("hello"),
            listOf(
                handler("Dictionary", packageName = "com.example.dictionary"),
                handler("Translate", packageName = "com.example.translate"),
            ),
        )

        val handlers = TextHandoff.handlers(packageManager, "hello")

        assertThat(handlers.map { it.label }).containsExactly("Dictionary", "Translate").inOrder()
        assertThat(handlers.first().packageName).isEqualTo("com.example.dictionary")
    }

    @Test
    fun the_list_is_sorted_by_label_without_regard_to_case() {
        shadowOf(packageManager).addResolveInfoForIntent(
            TextHandoff.intentFor("hello"),
            listOf(
                handler("zeta", packageName = "com.example.zeta"),
                handler("Alpha", packageName = "com.example.alpha"),
            ),
        )

        assertThat(TextHandoff.handlers(packageManager, "hello").map { it.label }).containsExactly("Alpha", "zeta").inOrder()
    }

    @Test
    fun a_chosen_app_starts_with_the_text_read_only() {
        val chosen = TextHandler(label = "Dictionary", packageName = "com.example.dictionary", className = "com.example.dictionary.Lookup")

        assertThat(TextHandoff.launch(app, chosen, "hello")).isTrue()

        val started = shadowOf(app).nextStartedActivity
        assertThat(started.component?.className).isEqualTo("com.example.dictionary.Lookup")
        assertThat(started.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT).toString()).isEqualTo("hello")
        assertThat(started.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)).isTrue()
    }
}
