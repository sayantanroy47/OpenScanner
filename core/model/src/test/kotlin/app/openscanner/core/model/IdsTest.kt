// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Ids made in a tight loop are distinct and keep their creation order (R14c-016): a backup import or a 500-page split makes many ids in
 * one millisecond, and two equal ids would replace one another's rows.
 */
class IdsTest {
    @Test
    fun idsMadeInOneMillisecondAreDistinct() {
        val ids = List(5_000) { Ids.page().value }

        assertThat(ids.toSet()).hasSize(ids.size)
    }

    @Test
    fun idsKeepTheirPrefixAndTheDocumentFolderShape() {
        val id = Ids.document().value

        assertThat(id).matches("d[0-9A-Z]{16}")
    }

    @Test
    fun idsMadeLaterSortLater() {
        val first = Ids.page().value
        val second = Ids.page().value

        assertThat(second > first).isTrue()
    }
}
