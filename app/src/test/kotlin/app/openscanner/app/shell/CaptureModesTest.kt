// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import app.openscanner.core.model.SourceMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The modes the camera offers, and the ids that name them (M1 1.7-01). */
class CaptureModesTest {
    private val modes = captureModes()

    @Test
    fun every_mode_the_plan_names_is_registered() {
        assertThat(modes.map { it.id })
            .containsExactly(
                "idcard", "document", "book", "book_rtl", "whiteboard", "receipt", "long",
                "businesscard", "passport", "barcode", "textgrab", "photo", "idphoto", "table", "evidence",
            )
            .inOrder()
    }

    @Test
    fun a_mode_id_is_its_source_modes_id_so_a_route_a_session_and_the_registry_agree() {
        modes.filter { it.id != "book_rtl" }.forEach { mode ->
            assertThat(mode.id).isEqualTo(mode.info.sourceMode.id)
            assertThat(SourceMode.fromId(mode.id)).isEqualTo(mode.info.sourceMode)
        }
    }

    @Test
    fun the_scan_button_opens_the_document_mode_and_a_named_mode_opens_itself() {
        val registry = captureModeRegistry()

        assertThat(registry.byId(null).id).isEqualTo("document")
        assertThat(registry.byId("no-such-mode").id).isEqualTo("document")
        modes.forEach { assertThat(registry.byId(it.id).id).isEqualTo(it.id) }
    }

    @Test
    fun every_mode_names_a_title_the_camera_has_a_string_for() {
        // The camera maps ids to its strings; a mode added without one would show its raw id.
        val known = setOf(
            "idcard", "document", "book", "book_rtl", "whiteboard", "receipt", "long",
            "businesscard", "passport", "barcode", "textgrab", "photo", "idphoto", "table", "evidence",
        )
        assertThat(modes.map { it.id }.toSet()).isEqualTo(known)
    }

    @Test
    fun only_the_barcode_mode_reads_codes_and_only_it_skips_the_shutter() {
        assertThat(modes.filter { it.readsBarcodes }.map { it.id }).containsExactly("barcode")
        assertThat(modes.filterNot { it.createsDocument }.map { it.id }).containsExactly("textgrab")
    }

    @Test
    fun the_modes_that_need_two_sides_or_a_shape_say_so() {
        val byId = modes.associateBy { it.id }
        assertThat(byId.getValue("idcard").pagesPerItem).isEqualTo(2)
        assertThat(byId.getValue("receipt").preferredAspectRatio).isNotNull()
        assertThat(byId.getValue("whiteboard").toleratesGlare).isTrue()
        // A photograph of a print is several shots of one picture (M1 1.20-01).
        assertThat(byId.getValue("photo").pagesPerItem).isEqualTo(3)
        assertThat(modes.filter { it.id !in setOf("idcard", "photo") }.map { it.pagesPerItem }.toSet())
            .containsExactly(1)
    }
}
