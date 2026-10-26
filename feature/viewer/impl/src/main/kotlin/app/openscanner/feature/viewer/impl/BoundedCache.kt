// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

/**
 * A map that keeps at most [limit] entries, dropping the least recently used first; reading an entry counts as using it.
 *
 * The viewer's per-page caches use it, so a long session over many pages holds a bounded number of pages' data. Each cache is only
 * ever used from the thread of its owner, so the map is not synchronised.
 */
internal fun <K, V> boundedCache(limit: Int): LinkedHashMap<K, V> = object : LinkedHashMap<K, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > limit
}
