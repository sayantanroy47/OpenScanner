// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore

import androidx.datastore.core.DataStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** A settings write the disk refuses (Milestone R, audit A9-X06): it is dropped, and the stored value is the one before it. */
class TypedSettingsStoreTest {
    /** A store whose file cannot be written: every write fails the way a full disk does. */
    private class RefusingStore<T>(value: T) : DataStore<T> {
        override val data: Flow<T> = flowOf(value)

        override suspend fun updateData(transform: suspend (t: T) -> T): T = throw IOException("No space left on device")
    }

    @Test
    fun a_refused_set_does_not_throw_and_the_value_stays_the_one_before() {
        val store = TypedSettingsStore(RefusingStore(false), default = false)

        runBlocking { store.set(true) }

        assertThat(runBlocking { store.get() }).isFalse()
    }

    @Test
    fun a_refused_update_does_not_throw_and_the_value_stays_the_one_before() {
        val store = TypedSettingsStore(RefusingStore(listOf("kept")), default = emptyList<String>())

        runBlocking { store.update { it + "added" } }

        assertThat(runBlocking { store.get() }).containsExactly("kept")
    }

    /** A store whose first [failures] reads fail the way a passing I/O error does, and then read [value] (R12a-001). */
    private class FlakyStore<T>(private val value: T, private val failures: Int) : DataStore<T> {
        private var reads = 0

        override val data: Flow<T> = flow {
            if (reads++ < failures) throw IOException("A passing read error")
            emit(value)
        }

        override suspend fun updateData(transform: suspend (t: T) -> T): T = throw IOException("Not used by these tests")
    }

    @Test
    fun get_retries_a_passing_read_error_before_it_falls_back_to_the_default() {
        // A single I/O hiccup must not read as "setting off" for the caller.
        assertThat(runBlocking { TypedSettingsStore(FlakyStore(value = true, failures = 1), default = false).get() }).isTrue()
    }

    @Test
    fun get_falls_back_to_the_default_when_every_retry_fails() {
        assertThat(runBlocking { TypedSettingsStore(FlakyStore(value = true, failures = 100), default = false).get() }).isFalse()
    }

    /** A store that saves what it is given. */
    private class WritingStore<T>(var value: T) : DataStore<T> {
        override val data: Flow<T> get() = flowOf(value)

        override suspend fun updateData(transform: suspend (t: T) -> T): T = transform(value).also { value = it }
    }

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun trySet_says_whether_the_value_was_saved() {
        // The PIN counter and the consent switch must know when a write was lost (A14b-007).
        assertThat(runBlocking { TypedSettingsStore(RefusingStore(0), default = 0).trySet(3) }).isFalse()
        val writing = WritingStore(0)
        assertThat(runBlocking { TypedSettingsStore(writing, default = 0).trySet(3) }).isTrue()
        assertThat(writing.value).isEqualTo(3)
    }

    @Test
    fun tryUpdate_says_whether_the_value_was_saved() {
        assertThat(runBlocking { TypedSettingsStore(RefusingStore(1), default = 0).tryUpdate { it + 1 } }).isFalse()
        val writing = WritingStore(1)
        assertThat(runBlocking { TypedSettingsStore(writing, default = 0).tryUpdate { it + 1 } }).isTrue()
        assertThat(writing.value).isEqualTo(2)
    }

    @Test
    fun an_unreadable_settings_file_is_copied_aside_before_it_is_replaced() {
        // A14b-008: a file a newer build wrote is kept, so a downgrade can recover it.
        val file = File(folder.root, "security.json").apply { writeText("{\"lockEnabled\": \"maybe\"}") }

        keepCorruptCopy(file)

        val kept = File(folder.root, "security.json$CORRUPT_SUFFIX")
        assertThat(kept.readText()).isEqualTo("{\"lockEnabled\": \"maybe\"}")
        assertThat(file.exists()).isTrue()
    }

    @Test
    fun a_missing_file_leaves_no_copy() {
        keepCorruptCopy(File(folder.root, "absent.json"))

        assertThat(File(folder.root, "absent.json$CORRUPT_SUFFIX").exists()).isFalse()
    }
}
