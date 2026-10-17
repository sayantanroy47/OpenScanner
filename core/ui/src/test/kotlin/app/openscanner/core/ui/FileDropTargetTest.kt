// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import android.app.Activity
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The drop target's plain decisions (FR-UX-014): which files it takes, and how a context finds its activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class FileDropTargetTest {
    @Test
    fun `the drop accepts the same kinds of file the import picker offers`() {
        assertThat(DroppableFileTypes).containsExactly("application/pdf", "image/*", "image/tiff").inOrder()
    }

    @Test
    fun `an application context has no activity to ask for a drop grant`() {
        assertThat(RuntimeEnvironment.getApplication().findActivity()).isNull()
    }

    @Test
    fun `an activity is its own activity, found through the wrappers around it`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        assertThat(activity.findActivity()).isSameInstanceAs(activity)
        assertThat(activity.applicationContext.findActivity()).isNull()
    }
}
