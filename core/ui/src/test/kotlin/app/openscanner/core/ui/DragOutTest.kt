// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import android.net.Uri
import android.view.View
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The clip a dragged document carries (FR-UX-014): one URI, its type and label, with the grant flags another window needs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class DragOutTest {
    @Test
    fun `a dragged document is one URI offered as a PDF`() {
        val uri = Uri.parse("content://app.test.dragout/doc/d1/token")

        val clip = dragOutClip(uri, DRAG_OUT_DOCUMENT_MIME, "Receipts")

        assertThat(clip.itemCount).isEqualTo(1)
        assertThat(clip.getItemAt(0).uri).isEqualTo(uri)
        assertThat(clip.description.label).isEqualTo("Receipts")
        assertThat(clip.description.getMimeType(0)).isEqualTo("application/pdf")
    }

    @Test
    fun `a dragged page is offered as the picture it is`() {
        val clip = dragOutClip(Uri.parse("content://app.test.dragout/page/d1/p2/t"), DRAG_OUT_PAGE_MIME, "Page 2")

        assertThat(clip.description.getMimeType(0)).isEqualTo("image/jpeg")
    }

    @Test
    fun `the drag is global and lets the receiver read the URI, so a drop in another window can open it`() {
        assertThat(DRAG_OUT_FLAGS and View.DRAG_FLAG_GLOBAL).isNotEqualTo(0)
        assertThat(DRAG_OUT_FLAGS and View.DRAG_FLAG_GLOBAL_URI_READ).isNotEqualTo(0)
    }
}
