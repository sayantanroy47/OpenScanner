// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.barcode

import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The log of what the barcode mode read: de-duplicated, capped, and the person can empty it (M1 1.7-09). */
class BarcodeHistoryTest {
    private var clock = 1_000L
    private val store = FakeDocumentStore()
    private val history = BarcodeHistory(store.barcodeScans, TestDispatchers(eager = true), now = { clock })

    @Test
    fun a_read_code_is_listed_newest_first() = runTest {
        history.record("first", "QR_CODE")
        clock += 60_000
        history.record("second", "EAN_13")

        assertThat(history.observe().first().map { it.text }).containsExactly("second", "first").inOrder()
        assertThat(history.observe().first().first().symbology).isEqualTo("EAN_13")
    }

    @Test
    fun the_same_code_read_again_at_once_is_one_entry_with_a_newer_time() = runTest {
        history.record("same", "QR_CODE")
        clock += 5_000
        history.record("same", "QR_CODE")

        val entries = history.observe().first()
        assertThat(entries).hasSize(1)
        assertThat(entries.single().scannedAtEpochMillis).isEqualTo(6_000L)
    }

    @Test
    fun the_same_code_read_much_later_is_a_second_entry() = runTest {
        history.record("same", "QR_CODE")
        clock += BarcodeHistory.REPEAT_MILLIS + 1
        history.record("same", "QR_CODE")

        assertThat(history.count()).isEqualTo(2)
    }

    @Test
    fun a_different_code_straight_after_is_its_own_entry() = runTest {
        history.record("a", "QR_CODE")
        clock += 10
        history.record("b", "QR_CODE")

        assertThat(history.count()).isEqualTo(2)
    }

    @Test
    fun an_empty_read_is_not_recorded() = runTest {
        history.record("", "QR_CODE")

        assertThat(history.count()).isEqualTo(0)
    }

    @Test
    fun the_log_keeps_only_the_newest_entries() = runTest {
        repeat(BarcodeHistory.MAX_ENTRIES + 25) { index ->
            clock += BarcodeHistory.REPEAT_MILLIS + 1
            history.record("code-$index", "QR_CODE")
        }

        assertThat(history.count()).isEqualTo(BarcodeHistory.MAX_ENTRIES)
        assertThat(history.observe().first().first().text).isEqualTo("code-${BarcodeHistory.MAX_ENTRIES + 24}")
        assertThat(history.observe().first().map { it.text }).doesNotContain("code-0")
    }

    @Test
    fun one_entry_can_be_deleted_and_the_whole_log_cleared() = runTest {
        history.record("a", "QR_CODE")
        clock += 100_000
        history.record("b", "QR_CODE")

        history.delete(history.observe().first().first().id)
        assertThat(history.observe().first().map { it.text }).containsExactly("a")

        history.clear()
        assertThat(history.count()).isEqualTo(0)
    }
}
