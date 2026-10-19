// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ml.onnx

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class ModelSpecTest {
    private val bytes = "weights".toByteArray()

    // sha256("weights")
    private val hash = "6bb35ac72b4f4a1f8a4d7e60b1f7e4ea3b0e0e9bd1e1b1f1c0f1d4e4c9a3a5b7"

    @Test
    fun a_file_that_hashes_to_the_recorded_value_loads() {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val actual = digest.joinToString("") { "%02x".format(it) }
        assertThat(ModelSpec("m", actual).verified(bytes)).isSameInstanceAs(bytes)
    }

    @Test
    fun a_changed_file_is_refused_and_the_error_names_the_model() {
        val error =
            assertThrows(ModelIntegrityException::class.java) { ModelSpec("page_corners", hash).verified(bytes) }
        assertThat(error.modelId).isEqualTo("page_corners")
        assertThat(error.message).contains("page_corners")
    }
}
