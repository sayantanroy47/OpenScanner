// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.inbox.impl

import app.openscanner.core.domain.suggest.SuggestionKinds
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What a history row shows for a stored value: a date shows the date only, and every other kind shows its value as stored. */
class HistoryValueTest {
    @Test
    fun `a date change shows the date, without the confidence that is stored after the separator`() {
        val stored = "2026-10-03" + '\u001F' + "0.5"
        assertThat(plainHistoryValue(SuggestionKinds.DATE, stored)).isEqualTo("2026-10-03")
    }

    @Test
    fun `a date change that had no date before shows an empty value, which the row words as nothing before`() {
        val stored = "" + '\u001F' + "0.0"
        assertThat(plainHistoryValue(SuggestionKinds.DATE, stored)).isEmpty()
    }

    @Test
    fun `a title or a name is shown as it is stored`() {
        assertThat(plainHistoryValue(SuggestionKinds.TITLE, "Invoice 4411")).isEqualTo("Invoice 4411")
        assertThat(plainHistoryValue(SuggestionKinds.NAME, "Scan 14:03")).isEqualTo("Scan 14:03")
    }
}
