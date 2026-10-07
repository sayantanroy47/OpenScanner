// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.flags

import kotlinx.coroutines.flow.Flow

/**
 * Reads flag values. Flags are stored, never compiled into behaviour beyond their stage, so a
 * finished feature can drop its flag without touching its call sites' semantics.
 */
interface FlagStore {
    fun isEnabled(key: String): Boolean

    fun observe(key: String): Flow<Boolean>

    /** All flags of this build, with their current values; the debug drawer renders this. */
    fun snapshot(): Map<FeatureFlag, Boolean>

    suspend fun set(key: String, enabled: Boolean)

    suspend fun reset(key: String)
}

/** Convenience for reading a declared flag with its default as the fallback. */
fun FlagStore.isEnabled(flag: FeatureFlag): Boolean = isEnabled(flag.key)
