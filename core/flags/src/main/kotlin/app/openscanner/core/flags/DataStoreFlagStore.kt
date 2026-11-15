// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.flags

import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.TypedSettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

/** The persisted flag values; one file per feature area would be overkill for a flat key→value map. */
@Serializable
data class FlagSettings(
    val values: Map<String, Boolean> = emptyMap(),
) {
    companion object {
        val Default = FlagSettings()
    }
}

/**
 * The DataStore-backed [FlagStore] (ADR-0014).
 *
 * Values are read once at construction and kept in memory, because flags are read on hot paths
 * (camera analysis, filter switching) where a suspending DataStore read is not an option. Writes go
 * through the store and update the cache, so the debug drawer's toggle is visible immediately.
 */
class DataStoreFlagStore(
    private val store: TypedSettingsStore<FlagSettings>,
    private val available: List<FeatureFlag> = Flags.available,
) : FlagStore {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private val defaults: Map<String, Boolean> = available.associate { it.key to it.default }

    @Volatile
    private var loaded = false

    /**
     * Loads persisted values; safe to call more than once. A value set while the read was on its way is newer than what the read
     * returned, so it is kept: only flags the cache does not hold yet take the stored value.
     */
    suspend fun prime() {
        if (loaded) return
        val stored = store.get().values
        available.forEach { flag ->
            cache.putIfAbsent(flag.key, stored[flag.key] ?: flag.default)
        }
        loaded = true
    }

    override fun isEnabled(key: String): Boolean =
        cache[key] ?: defaults[key] ?: false

    override fun observe(key: String): Flow<Boolean> =
        store.flow.map { settings -> settings.values[key] ?: defaults[key] ?: false }

    override fun snapshot(): Map<FeatureFlag, Boolean> =
        available.associateWith { isEnabled(it.key) }

    /**
     * The write is saved first and the cache changed only if it was: a refused write (R12a-007) leaves the value the person sees the
     * one that is stored, rather than a value that vanishes at the next launch.
     */
    override suspend fun set(key: String, enabled: Boolean) {
        val previous = cache.put(key, enabled)
        val saved = store.tryUpdate { current -> current.copy(values = current.values + (key to enabled)) }
        if (!saved) restore(key, previous)
    }

    override suspend fun reset(key: String) {
        val value = defaults[key] ?: false
        val previous = cache.put(key, value)
        val saved = store.tryUpdate { current -> current.copy(values = current.values - key) }
        if (!saved) restore(key, previous)
    }

    private fun restore(key: String, previous: Boolean?) {
        if (previous == null) cache.remove(key) else cache[key] = previous
    }
}

/** Creates the flag store from the settings factory. */
fun createFlagStore(factory: SettingsStoreFactory): DataStoreFlagStore = DataStoreFlagStore(
    store = factory.create(
        name = "flags",
        serializer = FlagSettings.serializer(),
        default = FlagSettings.Default,
    ),
)
