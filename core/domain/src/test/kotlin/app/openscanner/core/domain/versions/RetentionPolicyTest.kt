// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.versions

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.concurrent.TimeUnit

/** The retention policy: which versions a document keeps, by count and by age (FR-LIB-012, phase 5.5). */
class RetentionPolicyTest {
    private val day = TimeUnit.DAYS.toMillis(1)
    private val now = 100 * day

    private fun version(id: String, ageDays: Int, bytes: Long = 10) = VersionRecord(
        id = id,
        documentId = "doc",
        tool = "edit",
        createdAt = now - ageDays * day,
        sizeBytes = bytes,
    )

    @Test
    fun `keeping the last N removes the older versions and keeps the newest N`() {
        val versions = listOf(version("a", 1), version("b", 2), version("c", 3), version("d", 4))

        val victims = RetentionPolicy(keepLast = 2).victims(versions, now)

        assertThat(victims.map { it.id }).containsExactly("d", "c").inOrder()
    }

    @Test
    fun `a document with no more versions than it keeps loses none`() {
        val versions = listOf(version("a", 1), version("b", 2))

        assertThat(RetentionPolicy(keepLast = 5).victims(versions, now)).isEmpty()
    }

    @Test
    fun `an empty history has nothing to remove`() {
        assertThat(RetentionPolicy.DEFAULT.victims(emptyList(), now)).isEmpty()
    }

    @Test
    fun `an age limit removes versions older than it, even within the count`() {
        val versions = listOf(version("new", 1), version("mid", 10), version("old", 40))

        val victims = RetentionPolicy(keepLast = 10, maxAgeDays = 30).victims(versions, now)

        assertThat(victims.map { it.id }).containsExactly("old")
    }

    @Test
    fun `the newest version is kept even when it is older than the age limit`() {
        val versions = listOf(version("only", 90))

        assertThat(RetentionPolicy(keepLast = 1, maxAgeDays = 30).victims(versions, now)).isEmpty()
    }

    @Test
    fun `the order of the history does not change which versions are removed`() {
        val ordered = listOf(version("a", 1), version("b", 2), version("c", 3))

        val shuffled = RetentionPolicy(keepLast = 1).victims(ordered.reversed(), now)

        assertThat(shuffled.map { it.id }).containsExactly("c", "b").inOrder()
    }

    @Test
    fun `the victims are returned oldest first, which is the order they are deleted in`() {
        val versions = listOf(version("a", 1), version("b", 2), version("c", 3), version("d", 4), version("e", 5))

        val victims = RetentionPolicy(keepLast = 1).victims(versions, now)

        assertThat(victims.map { it.createdAt }).isInOrder()
        assertThat(victims.first().id).isEqualTo("e")
    }

    @Test
    fun `the storage cost is the sum of the versions' sizes`() {
        val versions = listOf(version("a", 1, bytes = 100), version("b", 2, bytes = 250))

        assertThat(RetentionPolicy.storageCost(versions)).isEqualTo(350L)
        assertThat(RetentionPolicy.storageCost(emptyList())).isEqualTo(0L)
    }

    @Test
    fun `a count below one is refused, because a document must keep its newest version`() {
        var refused = false
        try {
            RetentionPolicy(keepLast = 0)
        } catch (expected: IllegalArgumentException) {
            refused = true
        }
        assertThat(refused).isTrue()
    }

    @Test
    fun `an age limit of zero or below is refused`() {
        var refused = false
        try {
            RetentionPolicy(keepLast = 3, maxAgeDays = 0)
        } catch (expected: IllegalArgumentException) {
            refused = true
        }
        assertThat(refused).isTrue()
    }

    @Test
    fun `the default keeps the last ten versions with no age limit`() {
        assertThat(RetentionPolicy.DEFAULT.keepLast).isEqualTo(10)
        assertThat(RetentionPolicy.DEFAULT.maxAgeDays).isNull()
    }
}
