// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Colour (FR-SIG-003: recolour the ink) and stamps (FR-SIG-002: the stamp kind; FR-SIG-003: a date stamp is text). */
class StampAndColourTest {
    private val blueInk = SignatureBitmap.argb(255, 20, 40, 160)
    private val softInk = SignatureBitmap.argb(90, 20, 40, 160)
    private val clear = SignatureBitmap.argb(0, 250, 250, 250)

    @Test
    fun recolouring_sets_every_inked_pixel_to_the_new_colour_and_keeps_its_alpha() {
        val picture = SignatureBitmap(3, 1, intArrayOf(blueInk, softInk, clear))
        val red = picture.recoloured(0xB3261E)
        assertThat(red.colourAt(0, 0)).isEqualTo(0xB3261E)
        assertThat(red.alphaAt(0, 0)).isEqualTo(255)
        // A soft edge stays soft: only the colour changes.
        assertThat(red.colourAt(1, 0)).isEqualTo(0xB3261E)
        assertThat(red.alphaAt(1, 0)).isEqualTo(90)
    }

    @Test
    fun the_paper_stays_transparent_when_a_picture_is_recoloured() {
        val picture = SignatureBitmap(1, 1, intArrayOf(clear))
        val recoloured = picture.recoloured(SignatureColours.BLUE)
        assertThat(recoloured.argb[0]).isEqualTo(0)
        assertThat(recoloured.isBlank()).isTrue()
    }

    @Test
    fun recolouring_twice_is_the_same_as_once_and_does_not_change_the_source() {
        val picture = SignatureBitmap(1, 1, intArrayOf(blueInk))
        val once = picture.recoloured(SignatureColours.BLACK)
        assertThat(once.recoloured(SignatureColours.BLACK)).isEqualTo(once)
        assertThat(picture.colourAt(0, 0)).isEqualTo(0x1428A0)
    }

    @Test
    fun a_colour_outside_rgb_is_refused() {
        val failure = runCatching { SignatureBitmap(1, 1, intArrayOf(blueInk)).recoloured(0x1000000) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun the_colour_choices_are_distinct_rgb_values_with_navy_first() {
        assertThat(SignatureColours.ALL).hasSize(4)
        assertThat(SignatureColours.ALL.toSet()).hasSize(4)
        assertThat(SignatureColours.ALL.all { it in 0..0xFFFFFF }).isTrue()
        assertThat(SignatureColours.ALL.first()).isEqualTo(SignatureColours.NAVY)
    }

    @Test
    fun a_stamp_placement_is_text_with_no_library_entry_and_stays_on_the_page() {
        val stamp = PlacementGeometry.newStampPlacement(
            id = "s1",
            pageIndex = 1,
            text = "17 Oct 2026",
            widthPt = 120f,
            heightPt = 18f,
            pageWidthPt = 300f,
            pageHeightPt = 400f,
            colourRgb = SignatureColours.RED,
        )
        assertThat(stamp.isStamp).isTrue()
        assertThat(stamp.assetId).isNull()
        assertThat(stamp.stampText).isEqualTo("17 Oct 2026")
        assertThat(stamp.colourRgb).isEqualTo(SignatureColours.RED)
        assertThat(stamp.leftPt).isAtLeast(0f)
        assertThat(stamp.rightPt).isAtMost(300f)
        assertThat(stamp.bottomPt).isAtMost(400f)
    }

    @Test
    fun a_stamp_keeps_its_colour_through_a_move_and_a_turn() {
        val stamp = PlacementGeometry.newStampPlacement("s1", 0, "2026-10-17", 100f, 18f, 300f, 400f, colourRgb = null)
        val moved = PlacementGeometry.moved(stamp, 10f, 10f, 300f, 400f)
        val turned = PlacementGeometry.rotated(moved, 30f)
        assertThat(turned.stampText).isEqualTo("2026-10-17")
        assertThat(turned.colourRgb).isNull()
        assertThat(turned.isStamp).isTrue()
    }

    @Test
    fun a_placement_is_a_library_picture_or_a_stamp_and_never_both_or_neither() {
        val picture = SignaturePlacement("p", 0, 10f, 10f, 20f, 10f, 0f, assetId = "a1")
        assertThat(picture.isStamp).isFalse()
        assertThat(runCatching { SignaturePlacement("x", 0, 10f, 10f, 20f, 10f, 0f, assetId = null) }.isFailure).isTrue()
        assertThat(
            runCatching { SignaturePlacement("x", 0, 10f, 10f, 20f, 10f, 0f, assetId = "a1", stampText = "NO") }.isFailure,
        ).isTrue()
        assertThat(runCatching { SignaturePlacement("p", 0, 10f, 10f, 20f, 10f, 0f, assetId = "") }.isFailure).isTrue()
    }

    @Test
    fun a_placement_colour_must_be_rgb() {
        assertThat(
            runCatching { SignaturePlacement("p", 0, 10f, 10f, 20f, 10f, 0f, assetId = "a1", colourRgb = -1) }.isFailure,
        ).isTrue()
    }

    @Test
    fun the_stamp_kind_is_read_back_from_its_name() {
        assertThat(SignatureKind.fromName("STAMP")).isEqualTo(SignatureKind.STAMP)
        assertThat(SignatureKind.entries).containsExactly(
            SignatureKind.SIGNATURE,
            SignatureKind.INITIALS,
            SignatureKind.STAMP,
        ).inOrder()
    }
}
