// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.datastore.annotation.AnnotationStyleSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnotateReviewerTest {
    @Test
    fun a_reviewer_name_is_trimmed_and_kept_to_the_longest_length() {
        assertThat(RecentStyles().withReviewer("  Ada  ").reviewer).isEqualTo("Ada")
        assertThat(RecentStyles().withReviewer("x".repeat(100)).reviewer).hasLength(RecentStyles.MAX_REVIEWER_LENGTH)
    }

    @Test
    fun a_blank_name_clears_the_reviewer() {
        assertThat(RecentStyles(reviewer = "Ada").withReviewer("   ").reviewer).isEmpty()
    }

    @Test
    fun the_reviewer_survives_the_settings_round_trip() {
        val styles = RecentStyles().withReviewer("Ada")
        assertThat(styles.toSettings().reviewer).isEqualTo("Ada")
        assertThat(styles.toSettings().toRecentStyles().reviewer).isEqualTo("Ada")
    }

    @Test
    fun settings_written_before_the_reviewer_existed_read_as_no_reviewer() {
        assertThat(AnnotationStyleSettings().toRecentStyles().reviewer).isEmpty()
    }

    @Test
    fun changing_the_reviewer_keeps_the_colours_and_widths() {
        val before = RecentStyles().withWidth(6f)
        val after = before.withReviewer("Ada")
        assertThat(after.widths).isEqualTo(before.widths)
        assertThat(after.colors).isEqualTo(before.colors)
    }
}
