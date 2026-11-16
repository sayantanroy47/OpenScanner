// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.drag

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File

/**
 * The drag-out gate and the export call (FR-UX-014). The library is a fake: what matters here is that an address is refused before
 * anything is made, and that an allowed address makes exactly one file.
 */
class DragOutRouterTest {
    /** Records every call, so a test can see that a refused address never reached the library. */
    private class FakeExports(
        private val documents: Set<String> = setOf("doc-1"),
        private val pages: Set<Pair<String, String>> = setOf("doc-1" to "page-1"),
    ) : DragExports {
        val described = mutableListOf<DragItem>()
        val produced = mutableListOf<DragItem>()

        override suspend fun describe(item: DragItem): DragDescription? {
            described += item
            return when (item) {
                is DragItem.Document -> if (item.documentId in documents) DragDescription("Receipts.pdf", "application/pdf", 42L) else null

                is DragItem.Page -> if (item.documentId to item.pageId in pages) {
                    DragDescription("Receipts.jpg", "image/jpeg", 7L)
                } else {
                    null
                }
            }
        }

        override suspend fun produce(item: DragItem): DragFile? {
            produced += item
            return when (item) {
                is DragItem.Document -> if (item.documentId in
                    documents
                )
                    DragFile(File("doc.pdf"), "application/pdf", "Receipts.pdf")
                else
                    null

                is DragItem.Page -> if (item.documentId to item.pageId in pages) {
                    DragFile(File("page.jpg"), "image/jpeg", "Receipts.jpg")
                } else {
                    null
                }
            }
        }
    }

    private class Clock(var now: Long = 0L)

    private fun setup(clock: Clock = Clock()): Triple<DragGrants, FakeExports, DragOutRouter> {
        val grants = DragGrants(clock = { clock.now }, lifetimeMillis = 1_000L, newToken = { "tok-${clock.now}" })
        val exports = FakeExports()
        return Triple(grants, exports, DragOutRouter(grants, exports))
    }

    @Test
    fun `a granted document address produces its file exactly once`() = runTest {
        val (grants, exports, router) = setup()
        val token = grants.issue(DragItem.Document("doc-1"))

        val file = router.produce(listOf("doc", "doc-1", token))

        assertThat(file?.displayName).isEqualTo("Receipts.pdf")
        assertThat(exports.produced).containsExactly(DragItem.Document("doc-1"))
    }

    @Test
    fun `a granted page address produces that page's picture`() = runTest {
        val (grants, exports, router) = setup()
        val token = grants.issue(DragItem.Page("doc-1", "page-1"))

        val file = router.produce(listOf("page", "doc-1", "page-1", token))

        assertThat(file?.mimeType).isEqualTo("image/jpeg")
        assertThat(exports.produced).containsExactly(DragItem.Page("doc-1", "page-1"))
    }

    @Test
    fun `a token for one document does not make another document, so no export happens`() = runTest {
        val (grants, exports, router) = setup()
        val token = grants.issue(DragItem.Document("doc-2"))

        val file = router.produce(listOf("doc", "doc-1", token))

        assertThat(file).isNull()
        assertThat(exports.produced).isEmpty()
    }

    @Test
    fun `an expired token makes nothing, even for the right item`() = runTest {
        val clock = Clock(now = 0L)
        val (grants, exports, router) = setup(clock)
        val token = grants.issue(DragItem.Document("doc-1"))

        clock.now = 1_000L
        val file = router.produce(listOf("doc", "doc-1", token))

        assertThat(file).isNull()
        assertThat(exports.produced).isEmpty()
    }

    @Test
    fun `an address with no token, or a malformed one, makes nothing`() = runTest {
        val (_, exports, router) = setup()

        assertThat(router.produce(listOf("doc", "doc-1"))).isNull()
        assertThat(router.produce(listOf("other", "doc-1", "tok"))).isNull()
        assertThat(router.produce(listOf("doc", "", "tok"))).isNull()
        assertThat(router.produce(emptyList())).isNull()
        assertThat(exports.produced).isEmpty()
    }

    @Test
    fun `describing reads the library but never makes a file`() = runTest {
        val (grants, exports, router) = setup()
        val token = grants.issue(DragItem.Document("doc-1"))

        val description = router.describe(listOf("doc", "doc-1", token))

        assertThat(description?.sizeBytes).isEqualTo(42L)
        assertThat(exports.produced).isEmpty()
        assertThat(exports.described).containsExactly(DragItem.Document("doc-1"))
    }

    @Test
    fun `a token is good for every read within its lifetime`() = runTest {
        val (grants, exports, router) = setup()
        val token = grants.issue(DragItem.Document("doc-1"))
        val path = listOf("doc", "doc-1", token)

        router.describe(path)
        router.produce(path)

        assertThat(exports.produced).hasSize(1)
    }

    @Test
    fun `a page address is refused when the page is not in the document`() = runTest {
        val (grants, exports, router) = setup()
        val token = grants.issue(DragItem.Page("doc-1", "page-9"))

        val file = router.produce(listOf("page", "doc-1", "page-9", token))

        assertThat(file).isNull()
        assertThat(exports.produced).containsExactly(DragItem.Page("doc-1", "page-9"))
    }
}
