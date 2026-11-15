// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import app.openscanner.core.navigation.CameraRoute
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.ExternalViewerRoute
import app.openscanner.core.navigation.ImportRoute
import app.openscanner.core.navigation.LibraryRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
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
    fun a_shared_batch_with_repeats_opens_the_import_on_its_question() {
        // X7-012: the share target kept the batch because some of it is already in the library.
        val intent = Intent(LaunchRoutes.ACTION_IMPORT_HELD).putExtra(LaunchRoutes.EXTRA_HELD_BATCH, "123")

        assertThat(LaunchRoutes.routeFor(intent)).isEqualTo(ImportRoute(held = "123"))
        assertThat(LaunchRoutes.routeFor(Intent(LaunchRoutes.ACTION_IMPORT_HELD))).isNull()
    }

    @Test
    fun the_plain_launcher_intent_and_no_intent_open_nothing_in_particular() {
        assertThat(LaunchRoutes.routeFor(Intent(Intent.ACTION_MAIN))).isNull()
        assertThat(LaunchRoutes.routeFor(null)).isNull()
    }

    @Test
    fun a_pdf_sent_by_another_app_opens_in_place_at_its_address() {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://gmail.attachments/44/pdf"), LaunchRoutes.PDF_MIME)

        assertThat(LaunchRoutes.routeFor(intent)).isEqualTo(ExternalViewerRoute("content://gmail.attachments/44/pdf"))
    }

    @Test
    fun a_pdf_from_the_files_app_opens_by_its_file_address() {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("file:///storage/emulated/0/Download/a.pdf"), "application/pdf")

        assertThat(LaunchRoutes.routeFor(intent)).isEqualTo(ExternalViewerRoute("file:///storage/emulated/0/Download/a.pdf"))
    }

    @Test
    fun a_view_of_something_that_is_not_a_pdf_opens_nothing() {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://x/photo.jpg"), "image/jpeg")

        assertThat(LaunchRoutes.isPdfView(intent)).isFalse()
        assertThat(LaunchRoutes.routeFor(intent)).isNull()
    }

    @Test
    fun a_pdf_view_without_an_address_opens_nothing() {
        val intent = Intent(Intent.ACTION_VIEW).setType(LaunchRoutes.PDF_MIME)

        assertThat(LaunchRoutes.isPdfView(intent)).isFalse()
        assertThat(LaunchRoutes.routeFor(intent)).isNull()
    }

    @Test
    fun a_pdf_named_file_sent_with_a_generic_type_opens_in_place() {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://mail.attachments/44/Invoice.PDF"), "application/octet-stream")

        assertThat(LaunchRoutes.isPdfView(intent)).isTrue()
        assertThat(LaunchRoutes.needsContentCheck(intent)).isFalse()
        assertThat(LaunchRoutes.routeFor(intent)).isEqualTo(ExternalViewerRoute("content://mail.attachments/44/Invoice.PDF"))
    }

    @Test
    fun a_file_with_no_name_to_go_by_is_checked_by_its_first_bytes_before_it_opens() {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://downloads/document/123"), "*/*")

        assertThat(LaunchRoutes.isPdfView(intent)).isFalse()
        assertThat(LaunchRoutes.needsContentCheck(intent)).isTrue()
        assertThat(LaunchRoutes.routeFor(intent)).isNull()
    }

    @Test
    fun a_generic_type_that_is_not_a_view_of_an_address_is_not_checked() {
        val intent = Intent(Intent.ACTION_SEND).setType("application/octet-stream")

        assertThat(LaunchRoutes.needsContentCheck(intent)).isFalse()
    }

    @Test
    fun a_camera_for_a_trashed_document_opens_a_new_scan() {
        val route = CameraRoute(documentId = "trashed-1", modeId = "receipt")

        val opened = runBlocking { LaunchRoutes.openableRoute(route) { false } }

        assertThat(opened).isEqualTo(CameraRoute(documentId = null, modeId = "receipt"))
    }

    @Test
    fun a_camera_for_a_live_document_keeps_it() {
        val route = CameraRoute(documentId = "live-1")

        val opened = runBlocking { LaunchRoutes.openableRoute(route) { true } }

        assertThat(opened).isEqualTo(route)
    }

    @Test
    fun a_camera_with_no_document_is_not_checked() {
        var asked = false

        val opened = runBlocking {
            LaunchRoutes.openableRoute(CameraRoute(modeId = "book")) {
                asked = true
                true
            }
        }

        assertThat(asked).isFalse()
        assertThat(opened).isEqualTo(CameraRoute(modeId = "book"))
    }

    @Test
    fun a_document_route_for_a_purged_document_goes_to_the_library() {
        val opened = runBlocking { LaunchRoutes.openableRoute(DocumentRoute("gone-1")) { false } }

        assertThat(opened).isEqualTo(LibraryRoute)
    }
}
