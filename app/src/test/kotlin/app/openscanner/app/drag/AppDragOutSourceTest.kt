// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.drag

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The URI a drag carries (FR-UX-014): a content address under the app's authority, holding a token issued for that drag. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class AppDragOutSourceTest {
    private val authority = "app.openscanner.dragout.test"

    @Test
    fun `a dragged document is a content URI whose token is redeemable for that document`() {
        val grants = DragGrants(newToken = { "tok-doc" })
        val source = AppDragOutSource(grants, authority)

        val uri = source.documentUri("doc-1")

        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo(authority)
        assertThat(uri.pathSegments).containsExactly("doc", "doc-1", "tok-doc").inOrder()
        assertThat(grants.redeem("tok-doc", DragItem.Document("doc-1"))).isTrue()
    }

    @Test
    fun `a dragged page is a content URI whose token is redeemable for that page only`() {
        val grants = DragGrants(newToken = { "tok-page" })
        val source = AppDragOutSource(grants, authority)

        val uri = source.pageUri("doc-1", "page-2")

        assertThat(uri.pathSegments).containsExactly("page", "doc-1", "page-2", "tok-page").inOrder()
        assertThat(grants.redeem("tok-page", DragItem.Page("doc-1", "page-2"))).isTrue()
        assertThat(grants.redeem("tok-page", DragItem.Page("doc-1", "page-3"))).isFalse()
    }
}
