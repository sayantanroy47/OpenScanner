// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** An export's file name never carries a path separator into a document provider or the reply cache (M7 7.5). */
class AutomationDeliveryNameTest {
    @Test
    fun `a name keeps its letters, digits, dots, dashes and spaces`() {
        assertThat(safeAutomationFileName("Invoice 2026-11.pdf")).isEqualTo("Invoice 2026-11.pdf")
    }

    @Test
    fun `a path separator or any other symbol becomes an underscore`() {
        assertThat(safeAutomationFileName("../../etc/passwd")).isEqualTo(".._.._etc_passwd")
        assertThat(safeAutomationFileName("a\\b:c*d")).isEqualTo("a_b_c_d")
        assertThat(safeAutomationFileName("../../etc/passwd")).doesNotContain("/")
    }

    @Test
    fun `a name that cleans to nothing is export`() {
        assertThat(safeAutomationFileName("")).isEqualTo("export")
        assertThat(safeAutomationFileName("   ")).isEqualTo("export")
    }

    @Test
    fun `a long name is cut to 120 characters`() {
        assertThat(safeAutomationFileName("x".repeat(200))).hasLength(120)
    }
}
