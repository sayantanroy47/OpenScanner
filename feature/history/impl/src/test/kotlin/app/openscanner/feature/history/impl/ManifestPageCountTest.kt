// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The page count read from a scan document's saved page list (FR-LIB-012): the array under `pages`, or nothing when it is not one. */
class ManifestPageCountTest {
    @Test
    fun `the count is the number of entries under pages`() {
        assertThat(manifestPageCount("""{"pages":[{"id":"a"},{"id":"b"},{"id":"c"}]}""")).isEqualTo(3)
    }

    @Test
    fun `an empty page list counts zero pages`() {
        assertThat(manifestPageCount("""{"pages":[]}""")).isEqualTo(0)
    }

    @Test
    fun `a page list with no pages key has no count`() {
        assertThat(manifestPageCount("""{"other":[1,2]}""")).isNull()
    }

    @Test
    fun `text that is not JSON has no count`() {
        assertThat(manifestPageCount("not a page list")).isNull()
        assertThat(manifestPageCount("")).isNull()
    }

    @Test
    fun `a JSON array or a scalar at the top has no count`() {
        assertThat(manifestPageCount("[1,2,3]")).isNull()
        assertThat(manifestPageCount("\"pages\"")).isNull()
    }

    @Test
    fun `a pages value that is not an array has no count`() {
        assertThat(manifestPageCount("""{"pages":3}""")).isNull()
    }
}
