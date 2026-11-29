// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Which activity the system offers for a PDF sent by each source the viewer must open from (M3 3.2, FR-VWR-008), asked of the
 * merged manifest through the package manager. A source that resolves to nothing here would not offer the app in its "Open with"
 * list, so these are the intent-resolution tests for the `VIEW` filter.
 */
@RunWith(RobolectricTestRunner::class)
class PdfViewIntentResolutionTest {
    private val packageManager = RuntimeEnvironment.getApplication().packageManager

    /** The activities the system would offer for [intent], by class name. */
    private fun offeredBy(intent: Intent): Set<String> =
        packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.name }
            .toSet()

    private fun view(address: String, mime: String = LaunchRoutes.PDF_MIME): Intent =
        Intent(Intent.ACTION_VIEW).setDataAndType(address.toUri(), mime)

    private val main = MainActivity::class.java.name

    @Test
    fun gmail_attachment_offers_the_app() {
        assertThat(offeredBy(view("content://com.google.android.gm.attachment/attachments/42/0"))).contains(main)
    }

    @Test
    fun whatsapp_document_offers_the_app() {
        assertThat(offeredBy(view("content://com.whatsapp.provider.media/item/318"))).contains(main)
    }

    @Test
    fun the_files_app_document_offers_the_app() {
        val address = "content://com.android.externalstorage.documents/document/primary%3ADownload%2Fletter.pdf"
        assertThat(offeredBy(view(address))).contains(main)
    }

    @Test
    fun a_chrome_download_by_its_file_address_offers_the_app() {
        assertThat(offeredBy(view("file:///storage/emulated/0/Download/receipt.pdf"))).contains(main)
    }

    @Test
    fun a_pdf_offered_as_a_file_provider_grant_offers_the_app() {
        assertThat(offeredBy(view("content://app.openscanner.fileprovider/cache/shared/a.pdf"))).contains(main)
    }

    @Test
    fun an_image_viewed_from_outside_is_not_offered_to_the_app() {
        assertThat(offeredBy(view("content://media/external/images/9", mime = "image/jpeg"))).doesNotContain(main)
    }

    @Test
    fun a_pdf_sent_as_a_stream_rather_than_viewed_is_not_a_view() {
        val send = Intent(Intent.ACTION_SEND).setType(LaunchRoutes.PDF_MIME)
        assertThat(offeredBy(send)).doesNotContain(main)
    }
}
