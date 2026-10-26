// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.cache

/**
 * A least-recently-used cache that keeps the total of its entries' sizes within a budget (M3 3.1, the tile cache and the
 * display-list cache).
 *
 * A size is whatever the caller counts: bytes for bitmaps, one for each display list. An entry bigger than the whole budget
 * is not kept at all, because keeping it would evict everything else for one tile. Not thread-safe: each cache belongs to one
 * owner (a document's actor, or the viewer's main thread).
 *
 * [onEvict] runs for every entry that leaves the cache other than by [remove] or [clear], so an owner can release what the
 * value holds (a native display list, a bitmap that goes back to a pool).
 */
class BudgetCache<K : Any, V : Any>(
    val budget: Long,
    private val sizeOf: (V) -> Long,
    private val onEvict: (K, V) -> Unit = { _, _ -> },
) {
    init {
        require(budget >= 0) { "A cache budget is not negative" }
    }

    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)
    private var total = 0L

    /** The number of entries held. */
    val size: Int get() = entries.size

    /** The total size of the entries held. */
    val bytes: Long get() = total

    operator fun contains(key: K): Boolean = entries.containsKey(key)

    /** The value under [key], marking it as the most recently used; null when absent. */
    operator fun get(key: K): V? = entries[key]?.value

    /**
     * Stores [value] under [key], evicting the least recently used entries until the budget holds. The value is kept only when
     * it fits the budget on its own; otherwise it is handed straight to [onEvict] and the cache is unchanged.
     */
    fun put(key: K, value: V) {
        val weight = sizeOf(value)
        require(weight >= 0) { "A cached value has no negative size" }
        entries.remove(key)?.let { old ->
            total -= old.weight
            onEvict(key, old.value)
        }
        if (weight > budget) {
            onEvict(key, value)
            return
        }
        entries[key] = Entry(value, weight)
        total += weight
        trimTo(budget)
    }

    /**
     * Marks each of [keys] that is held as the most recently used, in the order given, so an owner that draws from [snapshot]
     * (which marks nothing) can still say which entries are on screen and keep them over the ones it no longer shows.
     */
    fun touch(keys: Iterable<K>) {
        keys.forEach { key -> entries[key] }
    }

    /** The keys held, without marking any of them as used. */
    fun keys(): Set<K> = entries.keys.toSet()

    /** A copy of the entries held, without marking any of them as used. */
    fun snapshot(): Map<K, V> = entries.mapValues { it.value.value }

    /** Takes [key] out without calling [onEvict]: the owner has the value and disposes of it. Null when absent. */
    fun remove(key: K): V? {
        val entry = entries.remove(key) ?: return null
        total -= entry.weight
        return entry.value
    }

    /** Evicts least recently used entries until the total is at most [limit]. */
    fun trimTo(limit: Long) {
        val iterator = entries.entries.iterator()
        while (total > limit && iterator.hasNext()) {
            val eldest = iterator.next()
            iterator.remove()
            total -= eldest.value.weight
            onEvict(eldest.key, eldest.value.value)
        }
    }

    /** Evicts everything, calling [onEvict] for each entry. */
    fun clear() {
        val snapshot = entries.entries.map { it.key to it.value }
        entries.clear()
        total = 0
        snapshot.forEach { (key, entry) -> onEvict(key, entry.value) }
    }

    private class Entry<V>(val value: V, val weight: Long)
}

/**
 * A pool of reusable objects, kept per key so a bitmap of one size is handed back out for the next tile of that size instead
 * of being allocated again. Holds at most [perKey] free objects for each key; the rest are dropped with [onDrop].
 */
class ReusePool<K : Any, V : Any>(
    private val perKey: Int,
    private val onDrop: (V) -> Unit = {},
) {
    init {
        require(perKey >= 0) { "A pool keeps no negative number of objects" }
    }

    private val free = HashMap<K, ArrayDeque<V>>()

    /** A free object for [key], or null when none is kept. */
    fun acquire(key: K): V? = free[key]?.removeLastOrNull()

    /** Returns [value] for [key]; dropped when the key already holds [perKey] objects. */
    fun release(key: K, value: V) {
        val list = free.getOrPut(key) { ArrayDeque() }
        if (list.size < perKey) {
            list.addLast(value)
        } else {
            onDrop(value)
        }
    }

    /** Drops every kept object, for example when memory is trimmed. */
    fun clear() {
        free.values.forEach { list -> list.forEach(onDrop) }
        free.clear()
    }

    /** The number of objects kept, across keys. */
    val size: Int get() = free.values.sumOf { it.size }
}
