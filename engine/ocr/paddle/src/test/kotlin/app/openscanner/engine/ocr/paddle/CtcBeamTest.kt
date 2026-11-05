// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The beam search behind a word's other readings (M1 1.21-02). */
class CtcBeamTest {
    /** Class 0 is the blank; 1, 2, 3 are a, b, c. */
    private val names = mapOf(1 to "a", 2 to "b", 3 to "c")
    private val textOf: (Int) -> String? = { names[it] }

    private fun tops(vararg steps: List<Pair<Int, Float>>) = CtcBeam.StepTops(
        steps.map { step -> step.map { it.first }.toIntArray() }.toTypedArray(),
        steps.map { step -> step.map { it.second }.toFloatArray() }.toTypedArray(),
    )

    @Test
    fun readings_that_differ_in_two_places_are_found() {
        // Greedy reads "aa"; "bc" needs both places changed, which swapping one character at a time never offers.
        val tops = tops(
            listOf(1 to 0.55f, 2 to 0.45f),
            listOf(0 to 1f),
            listOf(1 to 0.55f, 3 to 0.45f),
        )

        val readings = CtcBeam.search(tops, 0, 2, textOf).map { it.first }

        assertThat(readings.first()).isEqualTo("aa")
        assertThat(readings).contains("bc")
    }

    @Test
    fun a_character_held_over_two_steps_is_one_and_a_blank_between_makes_two() {
        val held = CtcBeam.search(tops(listOf(1 to 1f), listOf(1 to 1f)), 0, 1, textOf)
        val twice = CtcBeam.search(tops(listOf(1 to 1f), listOf(0 to 1f), listOf(1 to 1f)), 0, 2, textOf)

        assertThat(held.map { it.first }).containsExactly("a")
        assertThat(twice.map { it.first }).containsExactly("aa")
    }

    @Test
    fun the_shares_add_up_to_one_and_an_empty_range_reads_nothing() {
        val readings = CtcBeam.search(tops(listOf(1 to 0.7f, 2 to 0.3f)), 0, 0, textOf)

        assertThat(readings.sumOf { it.second.toDouble() }).isWithin(1e-4).of(1.0)
        assertThat(CtcBeam.search(tops(listOf(1 to 1f)), 1, 0, textOf)).isEmpty()
    }

    @Test
    fun two_classes_that_write_the_same_character_are_one_character_held_over_steps() {
        // Classes 1 and 2 both write "x" (the dictionary lists it twice). Held across two steps with no blank, it is one "x".
        val duplicated = mapOf(1 to "x", 2 to "x", 3 to "y")
        val tops = tops(
            listOf(1 to 0.6f, 2 to 0.4f),
            listOf(2 to 0.6f, 1 to 0.4f),
        )

        val readings = CtcBeam.search(tops, 0, 1, textOf = { duplicated[it] }).map { it.first }

        assertThat(readings).containsExactly("x").inOrder()
    }
}
