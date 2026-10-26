// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.barcode

import app.openscanner.core.database.BarcodeScanEntity
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.testSealedText
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The log of what the barcode mode read: de-duplicated, capped, and the person can empty it (M1 1.7-09). */
class BarcodeHistoryTest {
    private var clock = 1_000L
    private val store = FakeDocumentStore()
    private val history = BarcodeHistory(store.barcodeScans, TestDispatchers(eager = true), sealer = testSealedText(), now = { clock })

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

    @Test
    fun the_text_in_the_table_is_sealed_and_never_the_plain_code() = runTest {
        history.record("WIFI:S:Cafe;T:WPA;P:hunter2-password;;", "QR_CODE")

        val stored = store.barcodeScans.latest()!!.text
        assertThat(stored).startsWith("v1:")
        assertThat(stored).doesNotContain("hunter2")
        assertThat(history.observe().first().single().text).isEqualTo("WIFI:S:Cafe;T:WPA;P:hunter2-password;;")
    }

    @Test
    fun a_row_moved_onto_another_id_is_left_out_of_the_list() = runTest {
        history.record("secret-code", "QR_CODE")
        val original = store.barcodeScans.latest()!!
        // Copy the sealed text of one row onto a row with another id: the id is the associated data, so it must not open.
        store.barcodeScans.upsert(BarcodeScanEntity("b_moved", original.text, "QR_CODE", clock))

        assertThat(history.observe().first().map { it.id }).containsExactly(original.id)
    }

    @Test
    fun rows_written_before_sealing_are_listed_then_sealed_once() = runTest {
        store.barcodeScans.upsert(BarcodeScanEntity("b_old", "WIFI:S:Old;P:plain-old;;", "QR_CODE", 500L))
        assertThat(history.observe().first().single().text).isEqualTo("WIFI:S:Old;P:plain-old;;")

        assertThat(history.sealPlainRows()).isEqualTo(1)
        assertThat(store.barcodeScans.latest()!!.text).startsWith("v1:")
        assertThat(store.barcodeScans.latest()!!.text).doesNotContain("plain-old")
        assertThat(history.observe().first().single().text).isEqualTo("WIFI:S:Old;P:plain-old;;")
        assertThat(history.sealPlainRows()).isEqualTo(0)
    }

    @Test
    fun a_repeat_of_a_plain_row_is_recognised_and_kept_as_one_entry() = runTest {
        store.barcodeScans.upsert(BarcodeScanEntity("b_old", "same", "QR_CODE", clock))
        clock += 1_000
        history.record("same", "QR_CODE")

        assertThat(history.count()).isEqualTo(1)
    }

    // --- Trash (Milestone R, Y1 + Y2) --------------------------------------------------------------

    @Test
    fun a_deleted_entry_goes_to_trash_still_sealed_and_comes_back_as_it_was() = runTest {
        history.record("WIFI:S:Home;T:WPA;P:secret-key;;", "QR_CODE")
        val entry = history.observe().first().single()

        val payload = history.trashPayload(listOf(entry.id))!!
        history.delete(entry.id)

        assertThat(payload).doesNotContain("secret-key")
        assertThat(history.trashCount(payload)).isEqualTo(1)
        assertThat(history.observe().first()).isEmpty()
        assertThat(history.putBack(payload)).isTrue()
        assertThat(history.observe().first().single().text).isEqualTo("WIFI:S:Home;T:WPA;P:secret-key;;")
    }

    @Test
    fun deleting_the_whole_history_keeps_every_entry_in_one_payload() = runTest {
        history.record("first", "QR_CODE")
        clock += 60_000
        history.record("second", "EAN_13")

        val payload = history.trashPayload(null)!!
        history.clear()

        assertThat(history.trashCount(payload)).isEqualTo(2)
        assertThat(history.putBack(payload)).isTrue()
        assertThat(history.observe().first().map { it.text }).containsExactly("second", "first").inOrder()
    }

    @Test
    fun nothing_to_delete_makes_no_payload_and_a_bad_payload_puts_nothing_back() = runTest {
        assertThat(history.trashPayload(listOf("missing"))).isNull()
        assertThat(history.putBack("not json")).isFalse()
    }

    @Test
    fun a_plain_barcode_that_begins_with_the_sealed_prefix_is_sealed_at_launch_and_kept() = runTest {
        // Written before sealing existed, and it happens to start with the prefix a sealed value starts with.
        store.barcodeScans.upsert(BarcodeScanEntity("b_legacy", "v1:12345670", "QR_CODE", clock))

        assertThat(history.sealPlainRows()).isEqualTo(1)
        assertThat(history.observe().first().map { it.text }).containsExactly("v1:12345670")
        assertThat(history.sealPlainRows()).isEqualTo(0)
    }
}
