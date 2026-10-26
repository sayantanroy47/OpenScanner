// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.core.domain.filter.AutoEnhance
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DuplexTest {
    private val fronts = listOf("F1", "F2", "F3", "F4")

    @Test
    fun a_stack_turned_over_has_its_backs_last_sheet_first() {
        val backs = listOf("B4", "B3", "B2", "B1")

        assertThat(Duplex.interleave(fronts, backs, Duplex.BackOrder.REVERSED))
            .containsExactly("F1", "B1", "F2", "B2", "F3", "B3", "F4", "B4").inOrder()
    }

    @Test
    fun sheets_turned_one_by_one_have_their_backs_in_order() {
        val backs = listOf("B1", "B2", "B3", "B4")

        assertThat(Duplex.interleave(fronts, backs, Duplex.BackOrder.SAME))
            .containsExactly("F1", "B1", "F2", "B2", "F3", "B3", "F4", "B4").inOrder()
    }

    @Test
    fun ten_double_sided_sheets_make_twenty_ordered_pages() {
        val tenFronts = (1..10).map { "F$it" }
        val tenBacks = (10 downTo 1).map { "B$it" }

        val merged = Duplex.interleave(tenFronts, tenBacks)

        assertThat(merged).hasSize(20)
        val inOrder = merged.chunked(2).mapIndexed { i, pair -> pair == listOf("F${i + 1}", "B${i + 1}") }
        assertThat(inOrder.all { it }).isTrue()
    }

    @Test
    fun a_stack_whose_last_backs_were_not_scanned_keeps_every_front() {
        val merged = Duplex.interleave(fronts, listOf("B2", "B1"), Duplex.BackOrder.REVERSED)

        assertThat(merged).containsExactly("F1", "B1", "F2", "B2", "F3", "F4").inOrder()
    }

    @Test
    fun backs_with_no_front_are_kept_after_the_pairs() {
        val merged = Duplex.interleave(listOf("F1"), listOf("B3", "B2", "B1"), Duplex.BackOrder.REVERSED)

        assertThat(merged).containsExactly("F1", "B1", "B2", "B3").inOrder()
    }

    @Test
    fun blank_backs_are_dropped_and_blank_fronts_never_are() {
        val blank = setOf("B2", "B4", "F3")

        val plan = Duplex.plan(fronts, listOf("B4", "B3", "B2", "B1"), isBlank = { it in blank })

        assertThat(plan.order).containsExactly("F1", "B1", "F2", "F3", "B3", "F4").inOrder()
        assertThat(plan.dropped.map { it.page }).containsExactly("B2", "B4").inOrder()
    }

    @Test
    fun undo_puts_the_dropped_backs_back_where_they_were() {
        val blank = setOf("B2", "B4")
        val plan = Duplex.plan(fronts, listOf("B4", "B3", "B2", "B1"), isBlank = { it in blank })

        val restored = Duplex.restore(plan.order, plan.dropped)

        assertThat(restored).containsExactly("F1", "B1", "F2", "B2", "F3", "B3", "F4", "B4").inOrder()
    }

    @Test
    fun keeping_blank_backs_is_a_choice() {
        val plan = Duplex.plan(fronts, listOf("B4", "B3", "B2", "B1"), dropBlankBacks = false, isBlank = { true })

        assertThat(plan.order).hasSize(8)
        assertThat(plan.dropped).isEmpty()
    }

    @Test
    fun a_page_with_almost_no_ink_is_blank_and_a_page_with_a_paragraph_is_not() {
        val paper = AutoEnhance.statsOf(40, 40, ByteArray(1600) { 240.toByte() })
        val oneLine = ByteArray(1600) { 240.toByte() }.also { for (x in 0 until 40) it[20 * 40 + x] = 20 }
        val written = AutoEnhance.statsOf(40, 40, oneLine)

        assertThat(Duplex.isBlank(paper)).isTrue()
        assertThat(Duplex.isBlank(written)).isFalse()
    }

    @Test
    fun a_back_with_only_a_page_number_on_a_small_picture_is_not_blank() {
        // A 400-pixel picture of paper with a 30 by 6 pixel page number at the foot: about a tenth of a per cent of its pixels.
        val number = ByteArray(400 * 400) { 240.toByte() }
        for (y in 370 until 376) for (x in 185 until 215) number[y * 400 + x] = 20

        assertThat(Duplex.isBlank(AutoEnhance.statsOf(400, 400, number))).isFalse()
    }

    @Test
    fun a_page_that_could_not_be_measured_is_never_called_blank() {
        assertThat(Duplex.isBlank(AutoEnhance.statsOf(0, 0, ByteArray(0)))).isFalse()
    }
}
