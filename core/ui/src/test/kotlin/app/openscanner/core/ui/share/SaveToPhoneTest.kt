// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.share

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The "Save to phone" target of a one-file chooser (DF1-024): an explicit intent to the save activity, first among the chooser's initial
 * targets, carrying the file's URI, its type and name, and a read grant on the URI.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class SaveToPhoneTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val uri = "content://app.openscanner.test.fileprovider/exports/Invoice.pdf".toUri()

    @Test
    fun the_save_target_is_an_initial_intent_to_the_save_activity_with_the_file_and_a_read_grant() {
        val chooser = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf"), null)

        val result = SaveToPhone.withAction(chooser, context, uri, "application/pdf", "Invoice.pdf")

        val initial = result.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS)
        assertThat(initial).hasLength(1)
        val save = initial!!.single() as Intent
        assertThat(save.component?.className).isEqualTo(SaveToPhone.ACTIVITY_CLASS_NAME)
        assertThat(save.data).isEqualTo(uri)
        assertThat(save.getStringExtra(SaveToPhone.EXTRA_MIME)).isEqualTo("application/pdf")
        assertThat(save.getStringExtra(SaveToPhone.EXTRA_NAME)).isEqualTo("Invoice.pdf")
        assertThat(save.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
    }

    // EXTRA_CHOOSER_CUSTOM_ACTIONS is an API 34 key; the test only checks that it is absent, which holds on every API.
    @SuppressLint("InlinedApi")
    @Test
    fun the_chooser_stays_a_chooser_and_is_not_given_a_custom_action() {
        val chooser = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf"), null)

        val result = SaveToPhone.withAction(chooser, context, uri, "application/pdf", "Invoice.pdf")

        assertThat(result.action).isEqualTo(Intent.ACTION_CHOOSER)
        assertThat(result.hasExtra(Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS)).isFalse()
    }
}
