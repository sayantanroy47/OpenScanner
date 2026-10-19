// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import androidx.datastore.core.DataStore
import app.openscanner.core.data.pdf.ExternalPdfRepository
import app.openscanner.core.database.ExternalPdfDao
import app.openscanner.core.database.ExternalPdfEntity
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/*
 * The library screen's collaborators, for the shell's list-detail screenshot: the view settings and the outside-PDF list are in
 * memory. These are the same stand-ins the library feature's own screenshot tests use, copied here for the same reason as
 * DocumentTestStages.kt.
 */

/** A DataStore that keeps its value in memory: the library's view settings, without a file. */
internal class MemoryDataStore<T>(initial: T) : DataStore<T> {
    private val value = MutableStateFlow(initial)
    override val data: Flow<T> get() = value

    override suspend fun updateData(transform: suspend (t: T) -> T): T {
        value.value = transform(value.value)
        return value.value
    }
}

/** An outside-PDF repository over memory: the recent list starts empty, as a fresh install's does. */
internal fun noOutsidePdfs(): ExternalPdfRepository =
    ExternalPdfRepository(MemoryExternalPdfDao(), TestDispatchers(eager = true))

private class MemoryExternalPdfDao : ExternalPdfDao {
    val rows = MutableStateFlow<Map<String, ExternalPdfEntity>>(emptyMap())

    override fun observeRecent(limit: Int): Flow<List<ExternalPdfEntity>> = rows.map { all ->
        all.values.sortedByDescending { it.lastOpened }.take(limit)
    }

    override suspend fun get(uri: String): ExternalPdfEntity? = rows.value[uri]

    override suspend fun upsert(row: ExternalPdfEntity) {
        rows.value = rows.value + (row.uri to row)
    }

    override suspend fun delete(uri: String) {
        rows.value = rows.value - uri
    }
}
