// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.cache

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BudgetCacheTest {
    private val evicted = mutableListOf<String>()

    private fun cache(budget: Long) = BudgetCache<String, Int>(
        budget = budget,
        sizeOf = { it.toLong() },
        onEvict = { key, _ -> evicted += key },
    )

    @Test
    fun keeps_values_within_the_budget() {
        val cache = cache(10)
        cache.put("a", 4)
        cache.put("b", 4)
        assertThat(cache.bytes).isEqualTo(8)
        assertThat(cache["a"]).isEqualTo(4)
        assertThat(evicted).isEmpty()
    }

    @Test
    fun evicts_the_least_recently_used_first() {
        val cache = cache(10)
        cache.put("a", 4)
        cache.put("b", 4)
        cache["a"] // a is now the most recent
        cache.put("c", 4)
        assertThat(evicted).containsExactly("b")
        assertThat(cache.contains("a")).isTrue()
        assertThat(cache.contains("c")).isTrue()
    }

    @Test
    fun touched_entries_are_kept_over_ones_not_touched() {
        val cache = cache(10)
        cache.put("a", 4)
        cache.put("b", 4)
        cache.touch(listOf("a", "missing"))
        cache.put("c", 4)
        assertThat(evicted).containsExactly("b")
        assertThat(cache.contains("missing")).isFalse()
    }

    @Test
    fun a_value_bigger_than_the_whole_budget_is_not_kept_and_evicts_nothing_else() {
        val cache = cache(10)
        cache.put("a", 4)
        cache.put("huge", 11)
        assertThat(cache.contains("huge")).isFalse()
        assertThat(cache.contains("a")).isTrue()
        assertThat(evicted).containsExactly("huge")
    }

    @Test
    fun replacing_a_key_evicts_its_old_value_and_keeps_the_size_right() {
        val cache = cache(10)
        cache.put("a", 4)
        cache.put("a", 6)
        assertThat(cache.size).isEqualTo(1)
        assertThat(cache.bytes).isEqualTo(6)
        assertThat(evicted).containsExactly("a")
    }

    @Test
    fun remove_takes_a_value_out_without_calling_evict() {
        val cache = cache(10)
        cache.put("a", 4)
        assertThat(cache.remove("a")).isEqualTo(4)
        assertThat(cache.bytes).isEqualTo(0)
        assertThat(evicted).isEmpty()
        assertThat(cache.remove("a")).isNull()
    }

    @Test
    fun trim_to_evicts_down_to_a_limit() {
        val cache = cache(100)
        listOf("a", "b", "c", "d").forEach { cache.put(it, 10) }
        cache.trimTo(20)
        assertThat(cache.bytes).isAtMost(20L)
        assertThat(evicted).containsExactly("a", "b").inOrder()
    }

    @Test
    fun clear_evicts_everything_and_empties_the_cache() {
        val cache = cache(100)
        cache.put("a", 1)
        cache.put("b", 1)
        cache.clear()
        assertThat(cache.size).isEqualTo(0)
        assertThat(cache.bytes).isEqualTo(0)
        assertThat(evicted).containsExactly("a", "b").inOrder()
    }

    @Test
    fun a_count_budget_works_with_weight_one() {
        val cache = BudgetCache<Int, String>(budget = 2, sizeOf = { 1L }, onEvict = { _, _ -> })
        cache.put(1, "x")
        cache.put(2, "y")
        cache.put(3, "z")
        assertThat(cache.size).isEqualTo(2)
        assertThat(cache[1]).isNull()
    }

    @Test
    fun a_zero_budget_keeps_nothing() {
        val cache = BudgetCache<String, Int>(budget = 0, sizeOf = { 1L }, onEvict = { k, _ -> evicted += k })
        cache.put("a", 1)
        assertThat(cache.size).isEqualTo(0)
        assertThat(evicted).containsExactly("a")
    }

    @Test
    fun a_negative_budget_is_refused() {
        val refused = runCatching { BudgetCache<String, Int>(budget = -1, sizeOf = { 0L }) }
        assertThat(refused.isFailure).isTrue()
    }

    @Test
    fun a_negative_size_is_refused() {
        val cache = BudgetCache<String, Int>(budget = 10, sizeOf = { -1L })
        assertThat(runCatching { cache.put("a", 1) }.isFailure).isTrue()
    }
}

class ReusePoolTest {
    @Test
    fun hands_back_a_released_object_for_the_same_key() {
        val pool = ReusePool<String, Any>(perKey = 2)
        val bitmap = Any()
        pool.release("256x256", bitmap)
        assertThat(pool.acquire("256x256")).isSameInstanceAs(bitmap)
        assertThat(pool.acquire("256x256")).isNull()
    }

    @Test
    fun keys_are_kept_apart() {
        val pool = ReusePool<String, Any>(perKey = 2)
        pool.release("a", Any())
        assertThat(pool.acquire("b")).isNull()
        assertThat(pool.size).isEqualTo(1)
    }

    @Test
    fun a_full_key_drops_what_it_cannot_keep() {
        val dropped = mutableListOf<Int>()
        val pool = ReusePool<String, Int>(perKey = 1, onDrop = { dropped += it })
        pool.release("k", 1)
        pool.release("k", 2)
        assertThat(dropped).containsExactly(2)
        assertThat(pool.acquire("k")).isEqualTo(1)
    }

    @Test
    fun clear_drops_everything_kept() {
        val dropped = mutableListOf<Int>()
        val pool = ReusePool<String, Int>(perKey = 4, onDrop = { dropped += it })
        pool.release("a", 1)
        pool.release("b", 2)
        pool.clear()
        assertThat(pool.size).isEqualTo(0)
        assertThat(dropped).containsExactly(1, 2)
    }
}
