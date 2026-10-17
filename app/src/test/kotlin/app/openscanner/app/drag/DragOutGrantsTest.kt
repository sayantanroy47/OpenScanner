// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.drag

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Tokens for drag-out (FR-UX-014): one item per token, expiry, and no guessing. */
class DragOutGrantsTest {
    private class Clock(var now: Long = 1_000L)

    private val doc = DragItem.Document("doc-1")
    private val otherDoc = DragItem.Document("doc-2")
    private val page = DragItem.Page("doc-1", "page-1")

    private fun grants(clock: Clock, lifetime: Long = 1_000L, tokens: MutableList<String> = mutableListOf("t1", "t2", "t3", "t4", "t5")) =
        DragGrants(clock = { clock.now }, lifetimeMillis = lifetime, newToken = { tokens.removeAt(0) })

    @Test
    fun `a token redeems for the item it was issued for`() {
        val clock = Clock()
        val grants = grants(clock)
        val token = grants.issue(doc)

        assertThat(grants.redeem(token, doc)).isTrue()
    }

    @Test
    fun `a token does not open a different document, or a page of one`() {
        val clock = Clock()
        val grants = grants(clock)
        val token = grants.issue(doc)

        assertThat(grants.redeem(token, otherDoc)).isFalse()
        assertThat(grants.redeem(token, page)).isFalse()
    }

    @Test
    fun `an unknown token is refused`() {
        val grants = grants(Clock())

        assertThat(grants.redeem("never-issued", doc)).isFalse()
    }

    @Test
    fun `a token is good until its lifetime ends and no longer after`() {
        val clock = Clock(now = 1_000L)
        val grants = grants(clock, lifetime = 500L)
        val token = grants.issue(doc)

        clock.now = 1_499L
        assertThat(grants.redeem(token, doc)).isTrue()

        clock.now = 1_500L
        assertThat(grants.redeem(token, doc)).isFalse()
    }

    @Test
    fun `an expired token is forgotten when it is refused`() {
        val clock = Clock(now = 1_000L)
        val grants = grants(clock, lifetime = 100L)
        grants.issue(doc)
        assertThat(grants.held()).isEqualTo(1)

        clock.now = 2_000L

        assertThat(grants.held()).isEqualTo(0)
    }

    @Test
    fun `each drag gets its own token, so two drags of one document do not share one`() {
        val clock = Clock()
        val grants = grants(clock)

        val first = grants.issue(doc)
        val second = grants.issue(doc)

        assertThat(first).isNotEqualTo(second)
        assertThat(grants.redeem(first, doc)).isTrue()
        assertThat(grants.redeem(second, doc)).isTrue()
    }

    @Test
    fun `the default token generator makes distinct, path-safe tokens`() {
        val grants = DragGrants()

        val tokens = (1..50).map { grants.issue(doc) }

        assertThat(tokens.toSet()).hasSize(50)
        tokens.forEach { token ->
            assertThat(token).matches("[A-Za-z0-9_-]{24}")
        }
    }

    @Test
    fun `a grant must last a positive time`() {
        val failure = runCatching { DragGrants(lifetimeMillis = 0L) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `issuing prunes the tokens that have already expired`() {
        val clock = Clock(now = 0L)
        val grants = grants(clock, lifetime = 10L)
        grants.issue(doc)
        clock.now = 50L

        grants.issue(page)

        assertThat(grants.held()).isEqualTo(1)
    }
}
