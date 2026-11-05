// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.domain.rules.SkipReason
import app.openscanner.core.domain.rules.UndoResult
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The words an Undo and a skipped step are given: a result is only called what it was. */
class RuleMessagesTest {
    @Test
    fun `an undo that took changes back says it is undone`() {
        assertThat(undoMessageRes(UndoResult.Undone(reverted = 2, kept = 0))).isEqualTo(R.string.os_feature_rules_impl_undone)
    }

    @Test
    fun `an undo that kept a name the person set since says so`() {
        assertThat(undoMessageRes(UndoResult.Undone(reverted = 1, kept = 1))).isEqualTo(R.string.os_feature_rules_impl_undone_kept)
    }

    @Test
    fun `an entry that is gone is not called undone`() {
        assertThat(undoMessageRes(UndoResult.NotFound)).isEqualTo(R.string.os_feature_rules_impl_undo_failed)
    }

    @Test
    fun `an entry with nothing to take back is not called undone`() {
        assertThat(undoMessageRes(UndoResult.NotUndoable)).isEqualTo(R.string.os_feature_rules_impl_undo_failed)
    }

    @Test
    fun `a reason this build does not know is named plainly, not as another reason`() {
        assertThat(skipReasonNamed("SOMETHING_NEWER")).isNull()
        assertThat(skipLabelRes(skipReasonNamed("SOMETHING_NEWER"))).isEqualTo(R.string.os_feature_rules_impl_skip_unknown)
    }

    @Test
    fun `a known reason is named by its own words`() {
        assertThat(skipReasonNamed("NO_TOTAL")).isEqualTo(SkipReason.NO_TOTAL)
        assertThat(skipLabelRes(SkipReason.NO_TOTAL)).isEqualTo(R.string.os_feature_rules_impl_skip_no_total)
        assertThat(skipLabelRes(SkipReason.NAME_EMPTY)).isNotEqualTo(R.string.os_feature_rules_impl_skip_unknown)
    }
}
