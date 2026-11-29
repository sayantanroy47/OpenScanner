// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import androidx.core.net.toUri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The drop target's plain decisions (FR-UX-014): which drags are taken, which URIs a drop yields, and how a context finds its activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class FileDropTargetTest {
    @Test
    fun `the drop accepts the same kinds of file the import picker offers`() {
        assertThat(DroppableFileTypes).containsExactly("application/pdf", "image/*", "image/tiff").inOrder()
    }

    @Test
    fun `a drag with a PDF is offered, and so is a drag with a picture by its wildcard type`() {
        assertThat(acceptsFiles(ClipDescription("pdf", arrayOf("application/pdf")))).isTrue()
        assertThat(acceptsFiles(ClipDescription("photo", arrayOf("image/jpeg")))).isTrue()
    }

    @Test
    fun `a drag with text or no clip at all is not offered`() {
        assertThat(acceptsFiles(ClipDescription("text", arrayOf("text/plain")))).isFalse()
        assertThat(acceptsFiles(null)).isFalse()
    }

    @Test
    fun `a drop yields its content URIs in the order the source gave them`() {
        val first = "content://a/1".toUri()
        val second = "content://a/2".toUri()
        val clip = ClipData(ClipDescription("two", arrayOf("application/pdf")), ClipData.Item(first)).apply {
            addItem(ClipData.Item(second))
        }

        assertThat(urisOf(clip)).containsExactly(first, second).inOrder()
    }

    @Test
    fun `an item without a URI, and a missing clip, yield no files`() {
        val text = ClipData.newPlainText("note", "hello")

        assertThat(urisOf(text)).isEmpty()
        assertThat(urisOf(null)).isEmpty()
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
