// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A DataStore that keeps its value in memory: the version-retention setting, without a file. A test's stand-in for the file the app
 * writes, so the ViewModel reads and writes through the real `TypedSettingsStore` code.
 */
internal class MemoryDataStore<T>(initial: T) : DataStore<T> {
    private val value = MutableStateFlow(initial)
    override val data: Flow<T> get() = value

    override suspend fun updateData(transform: suspend (t: T) -> T): T {
        value.value = transform(value.value)
        return value.value
    }
}
