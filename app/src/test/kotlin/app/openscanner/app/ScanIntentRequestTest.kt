// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Intent
import android.provider.MediaStore
import androidx.core.net.toUri
import app.openscanner.app.result.ScanIntentRequest
import app.openscanner.feature.camera.contract.ScanFormat
import app.openscanner.feature.camera.contract.ScanIntents
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What another app's intent is taken to mean (M1 1.13-05). Every field is untrusted, and the tests say how. */
@RunWith(RobolectricTestRunner::class)
class ScanIntentRequestTest {
    @Test
    fun the_apps_own_action_carries_every_option() {
        val output = "content://caller/out".toUri()
        val intent = Intent(ScanIntents.ACTION_SCAN)
            .putExtra(ScanIntents.EXTRA_MODE, "receipt")
            .putExtra(ScanIntents.EXTRA_FORMAT, "image")
            .putExtra(ScanIntents.EXTRA_MAX_BYTES, 300_000L)
            .putExtra(ScanIntents.EXTRA_KEEP_COPY, true)
            .putExtra(MediaStore.EXTRA_OUTPUT, output)

        val request = ScanIntentRequest.from(intent)!!

        assertThat(request.kind).isEqualTo(ScanIntentRequest.Kind.SCAN)
        assertThat(request.mode).isEqualTo("receipt")
        assertThat(request.format).isEqualTo(ScanFormat.IMAGE)
        assertThat(request.maxBytes).isEqualTo(300_000L)
        assertThat(request.keepCopy).isTrue()
        assertThat(request.output).isEqualTo(output)
    }

    @Test
    fun a_bare_scan_asks_for_a_pdf_with_no_cap_and_keeps_nothing() {
        val request = ScanIntentRequest.from(Intent(ScanIntents.ACTION_SCAN))!!

        assertThat(request.format).isEqualTo(ScanFormat.PDF)
        assertThat(request.maxBytes).isNull()
        assertThat(request.keepCopy).isFalse()
        assertThat(request.output).isNull()
        assertThat(request.mode).isNull()
    }

    @Test
    fun a_mode_that_is_not_a_plain_identifier_is_dropped_and_so_is_an_absurd_cap() {
        val intent = Intent(ScanIntents.ACTION_SCAN)
            .putExtra(ScanIntents.EXTRA_MODE, "document; DROP TABLE")
            .putExtra(ScanIntents.EXTRA_MAX_BYTES, 12L)

        val request = ScanIntentRequest.from(intent)!!

        assertThat(request.mode).isNull()
        assertThat(request.maxBytes).isNull()
        val long = Intent(ScanIntents.ACTION_SCAN).putExtra(ScanIntents.EXTRA_MODE, "x".repeat(200))
        assertThat(ScanIntentRequest.from(long)!!.mode).isNull()
    }

    @Test
    fun image_capture_is_a_picture_to_the_callers_output() {
        val output = "content://caller/photo".toUri()
        val capture = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, output)
        val request = ScanIntentRequest.from(capture)!!

        assertThat(request.kind).isEqualTo(ScanIntentRequest.Kind.IMAGE_CAPTURE)
        assertThat(request.format).isEqualTo(ScanFormat.IMAGE)
        assertThat(request.output).isEqualTo(output)
        assertThat(request.keepCopy).isFalse()
    }

    @Test
    fun a_picker_request_is_answered_only_when_the_caller_can_open_the_result() {
        fun pick(action: String, type: String?, openable: Boolean) = Intent(action).apply {
            this.type = type
            if (openable) addCategory(Intent.CATEGORY_OPENABLE)
        }

        fun formatOf(action: String, type: String?) = ScanIntentRequest.from(pick(action, type, true))!!.format

        assertThat(formatOf(Intent.ACTION_GET_CONTENT, "image/*")).isEqualTo(ScanFormat.IMAGE)
        assertThat(formatOf(Intent.ACTION_OPEN_DOCUMENT, "application/pdf")).isEqualTo(ScanFormat.PDF)
        assertThat(formatOf(Intent.ACTION_GET_CONTENT, "*/*")).isEqualTo(ScanFormat.PDF)
        // A caller that cannot open what it is given, or that wants something a scan cannot be, is not answered.
        assertThat(ScanIntentRequest.from(pick(Intent.ACTION_GET_CONTENT, "image/*", false))).isNull()
        assertThat(ScanIntentRequest.from(pick(Intent.ACTION_GET_CONTENT, "text/plain", true))).isNull()
        assertThat(ScanIntentRequest.from(pick(Intent.ACTION_GET_CONTENT, "image/*", true))!!.kind)
            .isEqualTo(ScanIntentRequest.Kind.PICK)
    }

    @Test
    fun any_other_intent_is_not_a_scan_request() {
        assertThat(ScanIntentRequest.from(Intent(Intent.ACTION_VIEW))).isNull()
        assertThat(ScanIntentRequest.from(Intent())).isNull()
        assertThat(ScanIntentRequest.from(null)).isNull()
    }

    @Test
    fun a_file_output_or_one_on_the_apps_own_provider_is_not_kept() {
        val file = Intent(ScanIntents.ACTION_SCAN).putExtra(MediaStore.EXTRA_OUTPUT, "file:///data/x.pdf".toUri())
        assertThat(ScanIntentRequest.from(file)!!.output).isNull()

        val own = Intent(ScanIntents.ACTION_SCAN)
            .putExtra(MediaStore.EXTRA_OUTPUT, "content://app.openscanner.fileprovider/x".toUri())
        assertThat(ScanIntentRequest.from(own, setOf("app.openscanner.fileprovider"))!!.output).isNull()
        assertThat(ScanIntentRequest.from(own)!!.output).isNotNull()
    }
}
