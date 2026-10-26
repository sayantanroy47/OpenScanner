// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class SeparatorsTest {
    private val content = PageReading()
    private val separator = PageReading(separator = true)

    @Test
    fun the_separator_code_makes_a_separator_and_so_does_a_code_that_says_who_printed_it() {
        assertThat(SeparatorReader.read(listOf("OS:SEP")).separator).isTrue()
        assertThat(SeparatorReader.read(listOf("OS:SEP:office-printer")).separator).isTrue()
        assertThat(SeparatorReader.read(listOf("OS:SEPARATE")).separator).isFalse()
    }

    @Test
    fun the_patch_makes_a_separator_without_a_code() {
        assertThat(SeparatorReader.read(emptyList(), patchT = true).separator).isTrue()
        assertThat(SeparatorReader.read(emptyList(), patchT = false).separator).isFalse()
    }

    @Test
    fun an_asn_label_is_a_number_whatever_its_padding_and_case() {
        assertThat(SeparatorReader.read(listOf("ASN00123")).asn).isEqualTo(123L)
        assertThat(SeparatorReader.read(listOf("asn7")).asn).isEqualTo(7L)
        assertThat(SeparatorReader.read(listOf("ASN 000042")).asn).isEqualTo(42L)
        assertThat(SeparatorReader.read(listOf("ASNxyz")).asn).isNull()
        assertThat(SeparatorReader.asnLabel(123)).isEqualTo("ASN00123")
    }

    @Test
    fun any_other_code_is_the_barcode_for_the_file_name_and_the_first_one_wins() {
        val reading = SeparatorReader.read(listOf("OS:SEP", "INV-2024-0042", "9780306406157"))

        assertThat(reading.barcode).isEqualTo("INV-2024-0042")
        assertThat(reading.separator).isTrue()
    }

    @Test
    fun three_separators_cut_a_stack_into_four_documents() {
        val pages = listOf(
            "a1" to content, "a2" to content, "s1" to separator,
            "b1" to content, "s2" to separator,
            "c1" to content, "c2" to content, "c3" to content, "s3" to separator,
            "d1" to content,
        )

        val groups = SessionSplit.split(pages)

        assertThat(groups.map { it.pages }).containsExactly(
            listOf("a1", "a2"), listOf("b1"), listOf("c1", "c2", "c3"), listOf("d1"),
        ).inOrder()
    }

    @Test
    fun a_separator_at_the_start_or_end_and_two_in_a_row_make_no_empty_document() {
        val pages = listOf(
            "s0" to separator, "a1" to content, "s1" to separator, "s2" to separator,
            "b1" to content, "s3" to separator,
        )

        assertThat(SessionSplit.split(pages).map { it.pages }).containsExactly(listOf("a1"), listOf("b1")).inOrder()
    }

    @Test
    fun a_label_on_the_first_of_two_separators_in_a_row_still_names_the_next_document() {
        val pages = listOf(
            "a1" to content, "s1" to PageReading(separator = true, asn = 42L), "s2" to separator, "b1" to content,
        )

        assertThat(SessionSplit.split(pages).map { it.asn }).containsExactly(null, 42L).inOrder()
    }

    @Test
    fun a_stack_with_no_separator_is_one_document() {
        val groups = SessionSplit.split(listOf("a" to content, "b" to content))

        assertThat(groups).hasSize(1)
        assertThat(SessionSplit.hasSeparator(listOf(content, content))).isFalse()
    }

    @Test
    fun a_label_on_a_separator_is_for_the_document_after_it_and_a_label_on_a_page_is_for_its_own() {
        val pages = listOf(
            "a1" to PageReading(asn = 5),
            "s1" to PageReading(separator = true, asn = 6),
            "b1" to content,
            "b2" to PageReading(asn = 99),
            "s2" to separator,
            "c1" to PageReading(barcode = "INV-1"),
        )

        val groups = SessionSplit.split(pages)

        assertThat(groups.map { it.asn }).containsExactly(5L, 6L, null).inOrder()
        assertThat(groups.map { it.barcode }).containsExactly(null, null, "INV-1").inOrder()
    }

    @Test
    fun the_sheet_we_print_is_read_as_a_separator_and_a_blank_page_is_not() {
        val width = 600
        val height = 840
        val sheet = LumaImage(width, height, SeparatorSheet.render(width, height))
        val blank = LumaImage(width, height, ByteArray(width * height) { -1 })

        assertThat(PatchT.detect(sheet)).isTrue()
        assertThat(PatchT.detect(blank)).isFalse()
    }

    @Test
    fun the_patch_survives_a_soft_noisy_photograph_of_the_sheet() {
        val width = 600
        val height = 840
        val random = Random(7)
        val clean = SeparatorSheet.render(width, height)
        // Paper is not white and ink is not black, and every pixel is a little off.
        val noisy = ByteArray(clean.size) { i ->
            val base = if (clean[i].toInt() == 0) 35 else 215
            (base + random.nextInt(-18, 19)).coerceIn(0, 255).toByte()
        }

        assertThat(PatchT.detect(LumaImage(width, height, noisy))).isTrue()
    }

    @Test
    fun a_page_of_text_is_not_a_patch() {
        val width = 600
        val height = 840
        val pixels = ByteArray(width * height) { -1 }
        // Lines of text 14 rows high with gaps, across the whole page: dark in places but never three solid bars.
        for (line in 0 until 30) {
            val y0 = 30 + line * 26
            for (y in y0 until y0 + 8) for (x in 60 until 540) if ((x / 6 + line) % 3 != 0) pixels[y * width + x] = 20
        }
        assertThat(PatchT.detect(LumaImage(width, height, pixels))).isFalse()
    }

    @Test
    fun two_bars_or_four_are_not_the_patch() {
        val width = 600
        val height = 840
        fun bars(count: Int): LumaImage {
            val pixels = ByteArray(width * height) { -1 }
            val unit = height / 36
            for (bar in 0 until count) {
                for (y in (34 + bar * 2 * unit) until (34 + bar * 2 * unit + unit)) {
                    for (x in 90 until 510) pixels[y * width + x] = 0
                }
            }
            return LumaImage(width, height, pixels)
        }

        assertThat(PatchT.detect(bars(3))).isTrue()
        assertThat(PatchT.detect(bars(2))).isFalse()
        assertThat(PatchT.detect(bars(4))).isFalse()
    }
}
