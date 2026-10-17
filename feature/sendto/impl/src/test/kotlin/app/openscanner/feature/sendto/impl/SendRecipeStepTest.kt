// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.domain.recipe.StepOutcome
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/** The send recipe step: its destination parameter, and how the send queue's answer becomes the step's outcome (phase 5.5). */
class SendRecipeStepTest {
    private fun params(destination: String?): JsonObject =
        JsonObject(if (destination == null) emptyMap() else mapOf("destination" to JsonPrimitive(destination)))

    @Test
    fun `a destination is required, and a blank one is not a destination`() {
        assertThat(SendRecipeStep.problemOf(params("folder-1"))).isNull()
        assertThat(SendRecipeStep.problemOf(params(null))).isEqualTo("destination is required")
        assertThat(SendRecipeStep.problemOf(params("  "))).isEqualTo("destination is required")
    }

    @Test
    fun `the destination is read as the text the Send screen names it`() {
        assertThat(SendRecipeStep.destinationOf(params("drive"))).isEqualTo("drive")
        assertThat(SendRecipeStep.destinationOf(JsonObject(mapOf("destination" to JsonPrimitive(42))))).isNull()
    }

    @Test
    fun `a document the queue has no destination for fails the step with that reason`() {
        assertThat(SendRecipeStep.outcomeOf(app.openscanner.feature.sendto.impl.SendRequest.NoDestination))
            .isEqualTo(StepOutcome.Failed(SendRecipeStep.REASON_NO_DESTINATION))
    }

    @Test
    fun `a document that no longer exists fails the step with that reason`() {
        assertThat(SendRecipeStep.outcomeOf(app.openscanner.feature.sendto.impl.SendRequest.NoDocument))
            .isEqualTo(StepOutcome.Failed(SendRecipeStep.REASON_NO_DOCUMENT))
    }
}
