// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import com.google.common.truth.Truth.assertThat
import org.junit.AfterClass
import org.junit.Test

/**
 * CTC greedy decoding over a dictionary that lists one character twice, as the shipped Latin dictionary does for the Latin-1
 * letters (M1 1.8-02). Decoding needs no session, only the dictionary and the model's rows of probabilities.
 */
class CtcDecodeTest {
    private val spec = ModelSpec(id = "test_rec", sha256 = "0".repeat(64))

    // Classes: 0 blank, 1 and 2 both write "x", 3 writes "y", 4 is the space.
    private val recogniser = CtcRecogniser(runtime, { ByteArray(0) }, spec, listOf("x", "x", "y"))

    private val classes = 5

    private fun row(vararg probabilities: Float): List<Float> = probabilities.toList()

    private fun flat(vararg rows: List<Float>): FloatArray = rows.flatMap { it }.toFloatArray()

    @Test
    fun one_character_the_model_splits_between_two_duplicate_classes_reads_once() {
        val line = recogniser.decode(
            flat(
                row(0f, 0.6f, 0.3f, 0.05f, 0.05f),
                row(0f, 0.1f, 0.7f, 0.1f, 0.1f),
            ),
            0,
            2,
            classes,
        )

        assertThat(line.chars.map { it.text }).containsExactly("x").inOrder()
    }

    @Test
    fun the_same_character_after_a_blank_is_a_second_character() {
        val line = recogniser.decode(
            flat(
                row(0f, 0.6f, 0.3f, 0.05f, 0.05f),
                row(0.9f, 0.02f, 0.02f, 0.03f, 0.03f),
                row(0f, 0.1f, 0.8f, 0.05f, 0.05f),
            ),
            0,
            3,
            classes,
        )

        assertThat(line.chars.map { it.text }).containsExactly("x", "x").inOrder()
    }

    @Test
    fun a_duplicate_of_the_chosen_character_is_not_offered_as_an_alternative() {
        val line = recogniser.decode(flat(row(0f, 0.6f, 0.3f, 0.08f, 0.02f)), 0, 1, classes)

        // "x" again (class 2) is the same reading, the space is never an alternative, so only "y" is left.
        assertThat(line.chars.single().text).isEqualTo("x")
        assertThat(line.chars.single().alternatives.map { it.first }).containsExactly("y")
    }

    companion object {
        private val runtime = OrtRuntime(DeviceTier.T2_FLAGSHIP)

        @JvmStatic
        @AfterClass
        fun close() = runtime.close()
    }
}
