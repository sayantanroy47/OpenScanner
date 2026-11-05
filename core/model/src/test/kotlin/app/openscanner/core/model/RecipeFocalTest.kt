// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The camera's focal length kept on a page's recipe at the shutter (S1-C05). */
class RecipeFocalTest {
    @Test
    fun `the focal length round-trips and an old recipe without it reads as unknown`() {
        val recipe = Recipe(focalOfLongEdge = 0.78f)

        assertThat(RecipeCodec.decode(RecipeCodec.encode(recipe)).focalOfLongEdge).isEqualTo(0.78f)
        // A recipe written before the field existed has no key for it.
        assertThat(RecipeCodec.decode("""{"recipeVersion":1,"rotation":0}""").focalOfLongEdge).isNull()
    }

    @Test
    fun `a known focal length changes the render key and an unknown one leaves the old key alone`() {
        val before = Recipe()

        assertThat(Recipe(focalOfLongEdge = null).contentHash()).isEqualTo(before.contentHash())
        assertThat(Recipe(focalOfLongEdge = 0.78f).contentHash()).isNotEqualTo(before.contentHash())
        assertThat(Recipe(focalOfLongEdge = 0.78f).isPristine).isTrue()
    }
}
