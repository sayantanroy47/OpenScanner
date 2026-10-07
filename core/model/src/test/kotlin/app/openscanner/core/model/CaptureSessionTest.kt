// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.test.Test
import kotlin.time.Clock

/**
 * The capture session is the tray's model (FR-CAP-009), so its ordering rules are worth pinning
 * down: the tray's order becomes the document's order when the session finishes.
 */
class CaptureSessionTest {
    private fun page(id: String) = CapturedPage(
        id = PageId(id),
        originalPath = "/tmp/$id.jpg",
        originalHash = "hash-$id",
        width = 100,
        height = 140,
        capturedAt = Clock.System.now(),
    )

    private fun session(vararg ids: String) = CaptureSession(
        documentId = DocumentId("doc"),
        modeId = SourceMode.DOCUMENT,
        startedAt = Clock.System.now(),
        pages = ids.map(::page),
    )

    @Test
    fun `pages append in capture order`() {
        val session = session().withPage(page("a")).withPage(page("b")).withPage(page("c"))
        assertThat(session.pages.map { it.id.value }).containsExactly("a", "b", "c").inOrder()
        assertThat(session.pageCounter).isEqualTo(3)
        assertThat(session.isEmpty).isFalse()
    }

    @Test
    fun `moving a page rewrites the order`() {
        val session = session("a", "b", "c").moved(from = 0, to = 2)
        assertThat(session.pages.map { it.id.value }).containsExactly("b", "c", "a").inOrder()
    }

    @Test
    fun `a move past either end is clamped rather than throwing`() {
        val session = session("a", "b", "c")
        assertThat(session.moved(0, -5).pages.map { it.id.value })
            .containsExactly("a", "b", "c").inOrder()
        assertThat(session.moved(2, 99).pages.map { it.id.value })
            .containsExactly("a", "b", "c").inOrder()
        // An out-of-range source is a no-op as well.
        assertThat(session.moved(9, 0).pages.map { it.id.value })
            .containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun `removing a page keeps the rest in order`() {
        val session = session("a", "b", "c").withoutPage(PageId("b"))
        assertThat(session.pages.map { it.id.value }).containsExactly("a", "c").inOrder()
    }
}
