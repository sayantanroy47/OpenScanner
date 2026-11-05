// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.ui.share.SaveToPhone
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SaveCopyActivityTest {
    /**
     * The chooser action in core:ui names the activity by a string. This pins the string to the class, so a rename cannot break
     * the save action silently.
     */
    @Test
    fun `the chooser action names the save activity by the class that exists`() {
        assertThat(SaveToPhone.ACTIVITY_CLASS_NAME).isEqualTo(SaveCopyActivity::class.java.name)
    }
}
