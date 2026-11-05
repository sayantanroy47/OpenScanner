// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The source address the About row and the licence notices show: the link without its scheme (A11c-020). */
class SourceLinkTest {
    @Test
    fun `the repository address is shown without its scheme`() {
        assertThat(sourceAddressShown("https://github.com/sayantanroy47/OpenScanner")).isEqualTo("github.com/sayantanroy47/OpenScanner")
    }

    @Test
    fun `a release page for one build is shown with its path, and a trailing slash is dropped`() {
        assertThat(sourceAddressShown("https://github.com/sayantanroy47/OpenScanner/releases/tag/v1.2.0/"))
            .isEqualTo("github.com/sayantanroy47/OpenScanner/releases/tag/v1.2.0")
    }

    @Test
    fun `a plain http address keeps its host`() {
        assertThat(sourceAddressShown("http://example.org/source ")).isEqualTo("example.org/source")
    }
}
