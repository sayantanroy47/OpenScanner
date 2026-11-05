// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RemovedDocumentsTest {
    @Test
    fun `documents the backup does not hold are the ones a restore removes`() {
        val live = listOf("a", "b", "new-1", "new-2")
        assertThat(documentsOnlyHere(live, kept = setOf("a", "b"))).isEqualTo(2L)
    }

    @Test
    fun `a backup that holds every document here removes none`() {
        assertThat(documentsOnlyHere(listOf("a", "b"), kept = setOf("a", "b", "c"))).isEqualTo(0L)
    }

    @Test
    fun `an empty library removes nothing, and an empty backup removes all of it`() {
        assertThat(documentsOnlyHere(emptyList(), kept = setOf("a"))).isEqualTo(0L)
        assertThat(documentsOnlyHere(listOf("a", "b", "c"), kept = emptySet())).isEqualTo(3L)
    }
}
