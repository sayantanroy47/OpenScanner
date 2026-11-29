// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import android.annotation.SuppressLint
import app.openscanner.core.database.ExternalPdfDao
import app.openscanner.core.database.ExternalPdfEntity
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ExternalPdfRepositoryTest {
    /** The recent list in memory: most recent first, cut to the limit, as the query orders and cuts it. */
    private class FakeExternalDao : ExternalPdfDao {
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

    private val dao = FakeExternalDao()
    private var clock = 1_000L
    private val repository = ExternalPdfRepository(dao, TestDispatchers(eager = true), now = { clock })

    @Test
    fun an_opened_file_is_remembered_with_its_name_and_the_time() = runTest {
        val opened = repository.opened("content://mail/attachment/1", "Lease.pdf", readPersisted = true)

        assertThat(opened.displayName).isEqualTo("Lease.pdf")
        assertThat(opened.lastOpened).isEqualTo(1_000L)
        assertThat(opened.readPersisted).isTrue()
        assertThat(repository.find("content://mail/attachment/1")).isEqualTo(opened)
    }

    // The /sdcard/ path is a made-up address for the name rule; nothing reads the storage it names.
    @SuppressLint("SdCardPath")
    @Test
    fun a_blank_name_is_kept_as_the_address() = runTest {
        val opened = repository.opened("file:///sdcard/Download/x.pdf", "   ", readPersisted = false)
        assertThat(opened.displayName).isEqualTo("file:///sdcard/Download/x.pdf")
    }

    @Test
    fun the_name_is_trimmed() = runTest {
        val opened = repository.opened("content://a/1", "  Invoice.pdf  ", readPersisted = false)
        assertThat(opened.displayName).isEqualTo("Invoice.pdf")
    }

    @Test
    fun the_most_recent_file_is_first_and_opening_again_moves_it_up() = runTest {
        clock = 1L
        repository.opened("content://a/1", "A.pdf", readPersisted = false)
        clock = 2L
        repository.opened("content://a/2", "B.pdf", readPersisted = false)
        clock = 3L
        repository.opened("content://a/1", "A.pdf", readPersisted = false)

        val names = repository.observeRecent().first().map { it.displayName }
        assertThat(names).containsExactly("A.pdf", "B.pdf").inOrder()
    }

    @Test
    fun the_recent_list_is_cut_to_its_limit() = runTest {
        for (index in 1..12) {
            clock = index.toLong()
            repository.opened("content://a/$index", "$index.pdf", readPersisted = false)
        }
        assertThat(repository.observeRecent().first()).hasSize(ExternalPdfRepository.RECENT_LIMIT)
        assertThat(repository.observeRecent(limit = 3).first().first().displayName).isEqualTo("12.pdf")
        assertThat(repository.observeRecent(limit = 3).first()).hasSize(3)
    }

    @Test
    fun forgetting_a_file_takes_only_its_row_off_the_list() = runTest {
        repository.opened("content://a/1", "A.pdf", readPersisted = false)
        repository.opened("content://a/2", "B.pdf", readPersisted = false)

        repository.forget("content://a/1")

        assertThat(repository.find("content://a/1")).isNull()
        assertThat(repository.observeRecent().first().map { it.uri }).containsExactly("content://a/2")
    }

    @Test
    fun forgetting_an_unknown_file_does_nothing() = runTest {
        repository.forget("content://never")
        assertThat(dao.rows.value).isEmpty()
    }

    @Test
    fun a_file_whose_grant_was_not_kept_says_so() = runTest {
        repository.opened("content://a/1", "A.pdf", readPersisted = true)
        repository.opened("content://a/1", "A.pdf", readPersisted = false)
        assertThat(repository.find("content://a/1")?.readPersisted).isFalse()
    }
}
