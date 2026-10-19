// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.RecipesRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The share sheet's "Run a recipe" option (FR-WFL-003): it opens the recipe list with the shared document chosen, which is the same
 * route the library's selection opens for its documents.
 */
class ShareRecipeRouteTest {
    @Test
    fun `the option opens the recipe list with the shared document chosen`() {
        val route = recipeRouteFor(DocumentId("doc-42"))

        assertThat(route).isEqualTo(RecipesRoute(documentIds = listOf("doc-42")))
    }

    @Test
    fun `the option passes exactly one document, the one being shared`() {
        val route = recipeRouteFor(DocumentId("doc-7")) as RecipesRoute

        assertThat(route.documentIds).containsExactly("doc-7").inOrder()
    }

    @Test
    fun `the library selection and the share option open the same list`() {
        // The library builds RecipesRoute(documentIds = <selected ids>); a one-document selection must equal the share option's route.
        val fromLibrary = RecipesRoute(documentIds = listOf(DocumentId("doc-7")).map { it.value })

        assertThat(recipeRouteFor(DocumentId("doc-7"))).isEqualTo(fromLibrary)
    }
}
