// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.data.pdf.ExternalPdfRepository
import app.openscanner.core.database.ExternalPdfDao
import app.openscanner.core.database.ExternalPdfEntity
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** An outside-PDF repository over memory, for the library's tests: the recent list starts empty, as a fresh install's does. */
internal object OutsidePdfFixtures {
    fun repository(): ExternalPdfRepository = ExternalPdfRepository(MemoryExternalPdfDao(), TestDispatchers(eager = true))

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
}
